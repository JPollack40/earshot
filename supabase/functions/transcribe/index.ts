// Earshot: transcribe an episode with Deepgram Nova-3 (Supabase Edge Function "transcribe").
//
// Deepgram fetches the episode itself from its URL (any length or format up to 2 GB) and returns
// every word with its time and speaker, usually in well under a minute for an hour of audio. This
// function groups the words into short segments with times from the start of the episode. The app
// saves the transcript (table public.transcripts), so this runs once per episode, only when asked.
//
// Only a signed-in user of this project may call it (same check as feed-proxy).
// Secret: DEEPGRAM_API_KEY (Edge Functions > Secrets), a key from console.deepgram.com.
//
// Call: POST https://<project-ref>.supabase.co/functions/v1/transcribe
//   body: { "audioUrl": "...", "mimeType": "audio/mpeg", "durationMs": 3600000, "part": 0,
//           "keyterms": ["Kevin Roose", "Casey Newton"] }
//   keyterms (row 33, optional): the show's Names and terms. Each goes to Deepgram as its own
//   keyterm= parameter (Nova-3 Keyterm Prompting; a comma-separated list would silently do nothing).
//   At most 50 terms of up to 60 characters, 1000 characters in all (Deepgram allows 500 tokens).
//   Keyterm Prompting is a paid add-on (on Deepgram's price list, per minute of audio), so a request
//   without keyterms costs what it did before.
// Every request also sends mip_opt_out=true: the audio isn't kept for Deepgram's Model Improvement
// Program (no price difference is listed for opting out).
// Returns: { "part": 0, "parts": 1, "startMs": 0, "endMs": 3600000, "done": true,
//            "segments": [ { "s": 1200, "e": 5400, "t": "Hello and welcome", "sp": "spk_1" }, ... ] }
//   Always one part (the reply shape is kept from the earlier part-by-part version, so older app
//   builds still work). A request for part 1 or later answers done with no segments.
//
// Audiobook bookmarks: a book is a file on the phone, so there is no address for Deepgram to fetch.
//   body: { "clipBase64": "<a WAV file, base64>" }   the seconds around one bookmark
//   Returns: { "text": "what was said" } ("" when there's no speech). The clip is passed straight on to
//   Deepgram; neither it nor its text is stored here.
//
// Audiobook chapters: the phone sends the sound itself, a piece of up to about 10 minutes at a time.
//   POST .../transcribe?piece=1&keyterm=Citra&keyterm=Rowan   Content-Type: audio/aac, audio/mpeg or audio/wav
//   body: the audio bytes
//   Returns: { "endMs": 600000, "segments": [ ... ] }, times from the start of the piece, no speaker labels.
//   The audio goes straight through to Deepgram; neither it nor the text is stored here (the text is kept
//   only on the phone that asked).
// Errors: { "error": "message" } with HTTP 4xx/5xx (429 and 5xx from Deepgram are passed on, so
//   the app retries).

const CORS = {
  "Access-Control-Allow-Origin": "*",
  "Access-Control-Allow-Headers": "apikey, authorization, content-type, x-client-info",
  "Access-Control-Allow-Methods": "POST, OPTIONS",
};

const LISTEN =
  "https://api.deepgram.com/v1/listen?model=nova-3&language=en&smart_format=true&diarize_model=latest&mip_opt_out=true";

export const MAX_KEYTERMS = 50;
export const MAX_KEYTERM_LENGTH = 60;
export const MAX_KEYTERM_CHARS = 1000;

/** A clip needs one speaker's words only, so it leaves out the speaker labels (a paid add-on). */
export const CLIP_LISTEN = LISTEN.replace("&diarize_model=latest", "");
/** Three minutes of 16 kHz mono WAV is 5.8 MB, 7.7 MB as base64. The app never sends more. */
export const MAX_CLIP_BASE64 = 8_000_000;

/** The kinds of audio a book's piece may come in. */
export const PIECE_TYPES = ["audio/aac", "audio/mpeg", "audio/wav"];
/** The app stops a piece at 8 MB. */
export const MAX_PIECE_BYTES = 10_000_000;

/** The WAV bytes of a clip, or the reason it can't be used. */
export function decodeClip(raw: unknown): { bytes: Uint8Array<ArrayBuffer> } | { error: string; status: number } {
  if (typeof raw !== "string" || !raw) return { error: "Missing clip", status: 400 };
  if (raw.length > MAX_CLIP_BASE64) return { error: "That clip is too long", status: 413 };
  let bin: string;
  try {
    bin = atob(raw);
  } catch (_) {
    return { error: "The clip isn't readable", status: 400 };
  }
  if (bin.slice(0, 4) !== "RIFF" || bin.slice(8, 12) !== "WAVE") return { error: "The clip isn't a WAV file", status: 400 };
  const bytes = new Uint8Array(bin.length);
  for (let i = 0; i < bin.length; i++) bytes[i] = bin.charCodeAt(i);
  return { bytes };
}

/** The caller's key terms, cleaned: strings only, spaces collapsed, no repeats (any case), within the limits. */
export function cleanKeyterms(raw: unknown): string[] {
  if (!Array.isArray(raw)) return [];
  const out: string[] = [];
  const seen = new Set<string>();
  let chars = 0;
  for (const v of raw) {
    if (out.length >= MAX_KEYTERMS) break;
    if (typeof v !== "string") continue;
    // deno-lint-ignore no-control-regex
    const t = v.replace(/[\u0000-\u001f]/g, " ").trim().split(/\s+/).filter(Boolean).join(" ");
    if (t.length < 2 || t.length > MAX_KEYTERM_LENGTH || seen.has(t.toLowerCase())) continue;
    if (chars + t.length > MAX_KEYTERM_CHARS) continue;
    seen.add(t.toLowerCase());
    out.push(t);
    chars += t.length;
  }
  return out;
}

/** The Deepgram address for these key terms: one keyterm= parameter each (spaces encoded). */
export function listenUrl(keyterms: string[], listen = LISTEN): string {
  return listen + keyterms.map((t) => `&keyterm=${encodeURIComponent(t)}`).join("");
}

export interface Segment {
  s: number;
  e: number;
  t: string;
  sp: string | null;
}

export interface Word {
  t: string;
  s: number;
  e: number;
  sp: string | null;
}

function json(body: unknown, status = 200): Response {
  return new Response(JSON.stringify(body), { status, headers: { ...CORS, "Content-Type": "application/json" } });
}

/** True when the bearer token belongs to a signed-in user of this project. */
async function signedIn(req: Request): Promise<boolean> {
  const auth = req.headers.get("authorization") ?? "";
  const apikey = req.headers.get("apikey") ?? "";
  const base = Deno.env.get("SUPABASE_URL");
  if (!auth.toLowerCase().startsWith("bearer ") || !apikey || !base) return false;
  const res = await fetch(`${base}/auth/v1/user`, { headers: { Authorization: auth, apikey } });
  await res.body?.cancel();
  return res.ok;
}

/** Reads the words out of a Deepgram response. Speakers 0, 1, … become "spk_1", "spk_2", … */
// deno-lint-ignore no-explicit-any
export function wordsOf(res: any): { words: Word[]; text: string } {
  const alt = res?.results?.channels?.[0]?.alternatives?.[0];
  const words: Word[] = [];
  for (const w of alt?.words ?? []) {
    const t = typeof w?.punctuated_word === "string" ? w.punctuated_word : typeof w?.word === "string" ? w.word : "";
    if (!t) continue;
    words.push({
      t,
      s: Math.round((Number(w.start) || 0) * 1000),
      e: Math.round((Number(w.end) || 0) * 1000),
      sp: Number.isInteger(w.speaker) ? `spk_${w.speaker + 1}` : null,
    });
  }
  return { words, text: typeof alt?.transcript === "string" ? alt.transcript : "" };
}

/**
 * Groups words into readable segments: a new one when the speaker changes, after a pause of 2 s,
 * at the end of a sentence once the segment is 6 s long, and always by 25 s.
 */
export function wordsToSegments(words: Word[]): Segment[] {
  const out: Segment[] = [];
  let cur: { s: number; e: number; parts: string[]; sp: string | null } | null = null;
  for (const w of words) {
    const text = w.t.trim();
    if (!text) continue;
    if (cur) {
      const len = cur.e - cur.s;
      const lastWord = cur.parts[cur.parts.length - 1];
      const sentenceEnd = /[.?!]["')\]]?$/.test(lastWord);
      if (w.sp !== cur.sp || w.s - cur.e >= 2000 || (sentenceEnd && len >= 6000) || len >= 25000) {
        out.push({ s: cur.s, e: cur.e, t: cur.parts.join(" "), sp: cur.sp });
        cur = null;
      }
    }
    if (!cur) cur = { s: w.s, e: w.e, parts: [], sp: w.sp };
    cur.parts.push(text);
    cur.e = Math.max(cur.e, w.e);
  }
  if (cur) out.push({ s: cur.s, e: cur.e, t: cur.parts.join(" "), sp: cur.sp });
  return out;
}

/** A Deepgram error as an Error carrying an HTTP status the app understands. */
async function deepgramError(res: Response): Promise<Error> {
  let msg = `HTTP ${res.status}`;
  try {
    const b = await res.json();
    msg = b?.err_msg ?? b?.message ?? b?.error ?? msg;
  } catch (_) {
    // Keep the status.
  }
  const status =
    res.status === 401 || res.status === 403 ? 500 // our key's problem, not the caller's
    : res.status === 402 ? 402
    : res.status === 400 || res.status === 422 ? 422
    : res.status === 429 ? 429
    : 502;
  const hint = res.status === 401 ? " (check DEEPGRAM_API_KEY)" : res.status === 402 ? " (Deepgram credit used up)" : "";
  return Object.assign(new Error(`Deepgram: ${msg}${hint}`), { status });
}

/** A piece of an audiobook, passed on as it arrives. */
async function handlePiece(req: Request, key: string, keyterms: string[]): Promise<Response> {
  const type = (req.headers.get("content-type") ?? "").split(";")[0].trim().toLowerCase();
  if (!PIECE_TYPES.includes(type)) return json({ error: "Send the audio as AAC, MP3 or WAV" }, 415);
  const size = Number(req.headers.get("content-length") ?? 0);
  if (size > MAX_PIECE_BYTES) return json({ error: "That piece of audio is too long" }, 413);
  const audio = await req.arrayBuffer(); // Deepgram wants the length, so the piece is read whole
  if (!audio.byteLength) return json({ error: "No audio was sent" }, 400);
  if (audio.byteLength > MAX_PIECE_BYTES) return json({ error: "That piece of audio is too long" }, 413);
  const res = await fetch(listenUrl(keyterms, CLIP_LISTEN), {
    method: "POST",
    headers: { Authorization: `Token ${key}`, "Content-Type": type },
    body: audio,
  });
  if (!res.ok) throw await deepgramError(res);
  const out = await res.json();
  const endMs = Math.round((Number(out?.metadata?.duration) || 0) * 1000);
  return json({ endMs, segments: wordsToSegments(wordsOf(out).words) });
}

async function handle(req: Request): Promise<Response> {
  const key = Deno.env.get("DEEPGRAM_API_KEY");
  if (!key) return json({ error: "DEEPGRAM_API_KEY isn't set in Supabase (Edge Functions > Secrets)" }, 500);

  const params = new URL(req.url).searchParams;
  if (params.has("piece")) return await handlePiece(req, key, cleanKeyterms(params.getAll("keyterm")));

  // deno-lint-ignore no-explicit-any
  let body: any;
  try {
    body = await req.json();
  } catch (_) {
    return json({ error: "Send JSON" }, 400);
  }
  if (body?.clipBase64 !== undefined) {
    const clip = decodeClip(body.clipBase64);
    if ("error" in clip) return json({ error: clip.error }, clip.status);
    const res = await fetch(CLIP_LISTEN, {
      method: "POST",
      headers: { Authorization: `Token ${key}`, "Content-Type": "audio/wav" },
      body: clip.bytes,
    });
    if (!res.ok) throw await deepgramError(res);
    return json({ text: wordsOf(await res.json()).text.replace(/\s+/g, " ").trim() });
  }
  const part = Number.isInteger(body?.part) && body.part >= 0 ? body.part : 0;
  const durationMs = typeof body?.durationMs === "number" && body.durationMs > 0 ? body.durationMs : 0;
  let url: URL;
  try {
    url = new URL(String(body?.audioUrl ?? ""));
  } catch (_) {
    return json({ error: "Missing or invalid audioUrl" }, 400);
  }
  if (url.protocol !== "https:" && url.protocol !== "http:") return json({ error: "Only http and https audio" }, 400);
  if (part > 0) return json({ part, parts: 1, startMs: durationMs, endMs: durationMs, done: true, segments: [] });

  const keyterms = cleanKeyterms(body?.keyterms);
  const res = await fetch(listenUrl(keyterms), {
    method: "POST",
    headers: { Authorization: `Token ${key}`, "Content-Type": "application/json" },
    body: JSON.stringify({ url: url.toString() }),
  });
  if (!res.ok) throw await deepgramError(res);
  const out = await res.json();
  const { words, text } = wordsOf(out);
  const endMs = Math.round((Number(out?.metadata?.duration) || 0) * 1000) || durationMs;
  let segments = wordsToSegments(words);
  if (segments.length === 0 && text.trim()) segments = [{ s: 0, e: endMs, t: text.trim(), sp: null }];
  return json({ part: 0, parts: 1, startMs: 0, endMs, done: true, segments, keyterms: keyterms.length });
}

/**
 * Phase 16: Serena's switches (public.app_config, 010_safe_updates.sql), read once per request.
 * Null when it can't be read: then nothing is paused and the secrets' models are used.
 */
async function readAppConfig(base: string, apikey: string): Promise<Record<string, unknown> | null> {
  try {
    const res = await fetch(`${base}/rest/v1/app_config?id=eq.1&select=*`, { headers: { apikey }, signal: AbortSignal.timeout(5_000) });
    if (!res.ok) {
      await res.body?.cancel();
      return null;
    }
    const rows = await res.json() as Record<string, unknown>[];
    return rows?.[0] ?? null;
  } catch (_) {
    return null; // offline or table missing: carry on
  }
}

/** The paused message when [flag] is switched off in [cfg], else null. */
function pausedBy(cfg: Record<string, unknown> | null, flag: string): string | null {
  return cfg && cfg[flag] === false ? String(cfg.paused_message || "Paused for now.") : null;
}


if (typeof Deno !== "undefined") {
  Deno.serve(async (req: Request) => {
    if (req.method === "OPTIONS") return new Response("ok", { headers: CORS });
    if (req.method !== "POST") return json({ error: "Use POST" }, 405);
    if (!(await signedIn(req))) return json({ error: "Sign in first" }, 401);
    const paused = pausedBy(await readAppConfig(Deno.env.get("SUPABASE_URL") ?? "", req.headers.get("apikey") ?? ""), "transcribe_on");
    if (paused) return json({ error: paused, paused: true }, 503);
    try {
      return await handle(req);
    } catch (e) {
      const status = (e as { status?: number }).status ?? 502;
      return json({ error: e instanceof Error ? e.message : String(e) }, status);
    }
  });
}
