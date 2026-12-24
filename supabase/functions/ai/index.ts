// Earshot: AI from transcripts (Supabase Edge Function "ai"), phase 11.
//
// POST { episodeId, kind, title?, podcast? } from a signed-in user (phone or web), where kind is
//   "chapters": chapters for an episode that has none (shown as generated)
//   "summary":  a short summary plus key moments with timestamps
//   "ads":      ad reads and sponsor segments, so players can skip them
//   "mentions": books, films, people, places and podcasts talked about, with times (030_ai_mentions.sql)
//   "topics":   (phase 19) { topics: [text] }: where the listener's muted topics come up (032_topics_highlights.sql)
//   "highlights": (phase 19) the key passages, about 5 minutes in all, for a preview (032_topics_highlights.sql)
//   "ask":      (phase 13) { question }: an answer from the transcript with quotes and their times; not saved.
//               Row 27: each quote also carries found (true when its words are in the transcript near its time)
//   "title":    (phase 13) { startMs, endMs }: a short title for a bookmark's passage; not saved.
//               With { passage } (audiobook bookmarks) it titles that text and reads no transcript
// Audiobook chapters: { segments: [{s, e, t}] } sent along with "summary", "mentions", "ask" or "recap". A book's
// transcript is kept only on the phone, so the text comes with the request, and nothing is saved here.
// Reads the user's saved transcript (it must have timings), asks Gemini, checks the answer, saves it in
// public.episode_ai (006_ai.sql) as the user, and returns { kind, data, model }.
//
// Secrets: GEMINI_API_KEY (already set). Optional GEMINI_MODEL (default below) and
// GEMINI_FALLBACK_MODEL (used when the main model is overloaded or not offered; default gemini-3.5-flash-lite).
// Phase 16: app_config.gemini_model / gemini_fallback_model, when filled in, win over both secrets.
// Verify JWT: OFF (phase 16; the built-in check only understands the legacy keys). The function checks the
// sign-in itself (auth/v1/user) before doing anything.
// Errors: 503 { paused: true } switched off in app_config (phase 16), 400 no usable transcript, 401 not signed in, 429 Gemini's limit reached (try later), 502 Gemini failed.

const GEMINI = "https://generativelanguage.googleapis.com/v1beta/models";
const DEFAULT_MODEL = "gemini-3.8-flash";
/** Phase 16: used when no fallback is set anywhere (gemini-3.1-flash-lite shuts down from 2027-05-07). */
const DEFAULT_FALLBACK_MODEL = "gemini-3.5-flash-lite";
/** Very long transcripts are cut to keep within free-tier token limits (about 4 hours of speech). */
const MAX_CHARS = 240_000;

const CORS = {
  "Access-Control-Allow-Origin": "*",
  "Access-Control-Allow-Headers": "apikey, authorization, content-type, x-client-info",
  "Access-Control-Allow-Methods": "POST, OPTIONS",
};

function json(body: unknown, status = 200): Response {
  return new Response(JSON.stringify(body), { status, headers: { ...CORS, "Content-Type": "application/json; charset=utf-8" } });
}

type Segment = { s: number; e: number; t: string; sp?: string | null };
type Kind = "chapters" | "summary" | "ads" | "mentions" | "topics" | "highlights";
const MENTION_TYPES = ["book", "film", "person", "place", "podcast", "other"];

function clock(ms: number): string {
  const s = Math.floor(ms / 1000);
  const h = Math.floor(s / 3600);
  const m = Math.floor((s % 3600) / 60);
  const sec = s % 60;
  return h > 0 ? `${h}:${String(m).padStart(2, "0")}:${String(sec).padStart(2, "0")}` : `${m}:${String(sec).padStart(2, "0")}`;
}

/** "h:mm:ss" / "mm:ss" / seconds -> ms. */
function parseClock(v: unknown): number | null {
  if (typeof v === "number" && isFinite(v)) return Math.max(0, Math.round(v * 1000));
  if (typeof v !== "string") return null;
  const parts = v.trim().split(":").map(Number);
  if (!parts.length || parts.some((n) => !isFinite(n))) return null;
  return Math.round(parts.reduce((a, n) => a * 60 + n, 0) * 1000);
}

function transcriptText(segments: Segment[]): string {
  let out = "";
  for (const seg of segments) {
    const line = `[${clock(seg.s)}] ${seg.sp ? seg.sp + ": " : ""}${seg.t.replace(/\s+/g, " ").trim()}\n`;
    if (out.length + line.length > MAX_CHARS) break;
    out += line;
  }
  return out;
}

// ------------------------------------------------------------ quote check (row 27, A12)
// Every quote in an AI answer is looked for in the transcript near its stated time, so a made-up quote
// can't look exactly like a real one. Plain text matching, no AI call. Cases (shared with any later copy,
// e.g. Ask my library): shared/test-vectors/quoteMatch.json, run by supabase/tests/quote_match.test.mjs.

/** How far either side of the quote's stated time the transcript is searched. */
export const QUOTE_WINDOW_MS = 90_000;
/** Share of the quote's words that must appear together in the transcript (quotes of 3 words or fewer need all). */
export const QUOTE_MIN_SHARE = 0.75;
const FILLERS = new Set(["um", "umm", "uh", "uhh", "er", "erm", "ah", "hmm", "mm", "mhm"]);

/** Lower case, accents and apostrophes dropped ("Don’t" -> "dont"), other punctuation as spaces, fillers out. */
export function quoteWords(text: string): string[] {
  return text
    .normalize("NFKD")
    .replace(/[̀-ͯ]/g, "")
    .toLowerCase()
    .replace(/['‘’ʼ`]/g, "")
    .replace(/[^\p{L}\p{N}]+/gu, " ")
    .split(" ")
    .filter((w) => w && !FILLERS.has(w));
}

/**
 * True when the quote's words are found together in the transcript within QUOTE_WINDOW_MS of [atMs]: some run
 * of transcript words (the quote's length plus a quarter, for dropped or added small words) holds at least
 * QUOTE_MIN_SHARE of the quote's words, counting repeats. Order isn't checked; a paraphrase of a few changed
 * words still passes, a made-up sentence doesn't.
 */
export function quoteFound(segments: Segment[], atMs: number, text: string): boolean {
  const q = quoteWords(text);
  if (!q.length) return false;
  const from = atMs - QUOTE_WINDOW_MS;
  const to = atMs + QUOTE_WINDOW_MS;
  const words: string[] = [];
  for (const seg of segments) {
    const end = Math.max(seg.e || 0, seg.s);
    if (end >= from && seg.s <= to) words.push(...quoteWords(seg.t ?? ""));
  }
  if (!words.length) return false;
  const need = q.length <= 3 ? q.length : Math.ceil(q.length * QUOTE_MIN_SHARE);
  const want = new Map<string, number>();
  for (const w of q) want.set(w, (want.get(w) ?? 0) + 1);
  const len = Math.min(words.length, q.length + Math.ceil(q.length / 4));
  // Sliding window over the transcript words: have = how many of the quote's words (with repeats) it holds.
  const got = new Map<string, number>();
  let have = 0;
  const add = (w: string, d: 1 | -1) => {
    const cap = want.get(w);
    if (cap == null) return;
    const before = got.get(w) ?? 0;
    const after = before + d;
    got.set(w, after);
    have += Math.min(after, cap) - Math.min(before, cap);
  };
  for (let i = 0; i < words.length; i++) {
    add(words[i], 1);
    if (i >= len) add(words[i - len], -1);
    if (have >= need) return true;
  }
  return false;
}

const PROMPTS: Record<Kind, string> = {
  chapters:
    "Split this podcast episode into chapters, as a listener would want to navigate it. Usually 5 to 15 chapters, " +
    "each at least 2 minutes long, the first starting at 0:00. Titles: short (under 60 characters), specific, no numbering, " +
    "no quotation marks. Mark ad breaks or sponsor reads as their own chapter titled \"Ad break\" (or \"Sponsor: <name>\"). " +
    "Use the timestamps from the transcript lines (the moment the topic starts).",
  summary:
    "Summarise this podcast episode for someone deciding what to listen to or remembering what they heard. " +
    "Write 2 to 4 short paragraphs in plain language (no headings, no bullet characters, no Markdown). Then list 3 to 8 " +
    "key moments, each with the transcript timestamp where it starts and one sentence describing it. Leave out ads.",
  ads:
    "Find every advertisement in this podcast episode: sponsor reads (including host-read ads), ad breaks, promos for other " +
    "podcasts or the network, and calls to support the show or buy merchandise that interrupt the content. For each give " +
    "the start timestamp (where the ad begins) and the end timestamp (where the episode's own content resumes), and a short " +
    "label such as the sponsor's name. Use the transcript timestamps. If there are none, return an empty list. " +
    "Don't include the show's normal introduction or credits.",
  mentions:
    "List what a listener might want to look up later: books, films and TV series, people, places and other podcasts " +
    "that are actually talked about in this episode, not just named in passing. Leave out the show itself, its hosts, " +
    "today's guests and everything in ads. At most 30, each once, at the timestamp where it is first talked about. " +
    "name: exactly as spoken in the transcript, for a book or film its title only. type: book, film, person, place, podcast or other. " +
    "note: up to 12 words on what was said about it. If there are none, return an empty list.",
  topics:
    "The listener has muted the topics listed below and wants a button to skip past them. Find every stretch of this " +
    "podcast episode that is about one of them. For each give the start timestamp (where the talk turns to the topic), the " +
    "end timestamp (where it moves on to something else) and label: the topic, exactly as written in the list. Only " +
    "stretches of at least 15 seconds that are really about the topic, not a passing mention, and never a different topic " +
    "that is merely related. If a topic doesn't come up, leave it out; if none do, return an empty list.",
  highlights:
    "Pick the passages of this podcast episode that together let a listener decide, in about 5 minutes, whether to play the " +
    "whole thing. 5 to 8 passages, each 20 to 75 seconds long, about 5 minutes in total, in the order they occur and spread " +
    "over the episode. Each must make sense heard on its own: start at the beginning of a sentence and end where a thought " +
    "ends. Prefer the most interesting claims, stories and exchanges. Leave out ads, the stock introduction, credits and " +
    "housekeeping, and don't give away the ending of a story. For each give the start timestamp, the end timestamp (the " +
    "timestamp of the first transcript line after the passage) and a label of up to 8 words saying what it is about.",
};

/** Audiobook chapters: the same kinds, worded for a book. */
const BOOK_PROMPTS: Partial<Record<Kind, string>> = {
  summary:
    "Summarise this chapter of an audiobook for someone who has listened to it and wants to remember what happened. " +
    "Write 2 to 4 short paragraphs in plain language (no headings, no bullet characters, no Markdown). Then list 3 to 8 " +
    "key moments, each with the transcript timestamp where it starts and one sentence describing it.",
  mentions:
    "List the people and places that matter in this chapter of an audiobook, so the listener can look up who is who. " +
    "At most 25, each once, at the timestamp where it first comes up in this chapter. name: exactly as spoken in the " +
    "transcript. type: person, place, or other for things, groups and titles that matter. note: up to 20 words on who " +
    "or what it is, going only by this chapter. Leave out the author, the narrator and the publisher. If there are none, return an empty list.",
};
/** The model may know a famous book by heart, and must not give anything away. */
const BOOK_RULE =
  "You may know this book. Use only the transcript below: never add, hint at or correct anything from outside it, and " +
  "never say what happens later in the book. Names may be misspelt, because the transcript was made from the audio.\n";
const BOOK_KINDS = ["summary", "mentions", "ask", "recap"];
const MAX_BOOK_SEGMENTS = 20_000;

/** The transcript lines the phone sent for an audiobook: only well-formed ones, in order. */
export function bookSegments(raw: unknown): Segment[] {
  if (!Array.isArray(raw)) return [];
  const out: Segment[] = [];
  for (const x of raw.slice(0, MAX_BOOK_SEGMENTS)) {
    const s = Number(x?.s);
    const e = Number(x?.e);
    if (typeof x?.t !== "string" || !x.t.trim() || !isFinite(s) || s < 0) continue;
    out.push({ s, e: isFinite(e) && e > s ? e : s, t: x.t.slice(0, 5_000) });
  }
  return out.sort((a, b) => a.s - b.s);
}

const SPANS = {
  type: "ARRAY",
  items: { type: "OBJECT", properties: { start: { type: "STRING" }, end: { type: "STRING" }, label: { type: "STRING" } }, required: ["start", "end", "label"] },
};

// Gemini structured output (OpenAPI-style schema).
const SCHEMAS: Record<Kind, unknown> = {
  chapters: {
    type: "OBJECT",
    properties: {
      chapters: { type: "ARRAY", items: { type: "OBJECT", properties: { start: { type: "STRING" }, title: { type: "STRING" } }, required: ["start", "title"] } },
    },
    required: ["chapters"],
  },
  summary: {
    type: "OBJECT",
    properties: {
      summary: { type: "STRING" },
      points: { type: "ARRAY", items: { type: "OBJECT", properties: { at: { type: "STRING" }, text: { type: "STRING" } }, required: ["at", "text"] } },
    },
    required: ["summary", "points"],
  },
  ads: {
    type: "OBJECT",
    properties: {
      ads: { type: "ARRAY", items: { type: "OBJECT", properties: { start: { type: "STRING" }, end: { type: "STRING" }, label: { type: "STRING" } }, required: ["start", "end", "label"] } },
    },
    required: ["ads"],
  },
  mentions: {
    type: "OBJECT",
    properties: {
      mentions: {
        type: "ARRAY",
        items: {
          type: "OBJECT",
          properties: { at: { type: "STRING" }, name: { type: "STRING" }, type: { type: "STRING", enum: MENTION_TYPES }, note: { type: "STRING" } },
          required: ["at", "name", "type", "note"],
        },
      },
    },
    required: ["mentions"],
  },
  topics: { type: "OBJECT", properties: { topics: SPANS }, required: ["topics"] },
  highlights: { type: "OBJECT", properties: { highlights: SPANS }, required: ["highlights"] },
};

type Span = { start: number; end: number; label: string };

/** The {start, end, label} rows of Gemini's answer with readable times inside the episode, in order. */
function spansOf(list: unknown, lastMs: number): Span[] {
  // deno-lint-ignore no-explicit-any
  return (Array.isArray(list) ? list : []).map((a: any) => ({
    start: parseClock(a?.start),
    end: parseClock(a?.end),
    label: String(a?.label ?? "").replace(/\s+/g, " ").trim().slice(0, 80),
  }))
    .filter((a): a is Span => a.start != null && a.end != null && a.start < lastMs && a.end > a.start)
    .map((a) => ({ ...a, end: Math.min(a.end, lastMs) }))
    .sort((a, b) => a.start - b.start);
}

export const MAX_TOPICS = 10;

/** The topics sent with a "topics" request: text only, trimmed, each once, at most MAX_TOPICS. */
export function cleanTopics(raw: unknown): string[] {
  const out: string[] = [];
  for (const t of Array.isArray(raw) ? raw : []) {
    const s = typeof t === "string" ? t.replace(/\s+/g, " ").trim().slice(0, 60).trim() : "";
    if (s && !out.some((o) => o.toLowerCase() === s.toLowerCase())) out.push(s);
  }
  return out.slice(0, MAX_TOPICS);
}

/** Stretches about one of the [asked] topics, 10 s or longer; stretches of one topic that touch are joined. */
// deno-lint-ignore no-explicit-any
export function checkTopics(o: any, asked: string[], lastMs: number): { asked: string[]; topics: Span[] } {
  const topics: Span[] = [];
  for (const s of spansOf(o?.topics, lastMs)) {
    const topic = asked.find((a) => a.toLowerCase() === s.label.toLowerCase());
    if (!topic) continue;
    const last = topics.findLast((t) => t.label === topic);
    if (last && s.start <= last.end + 5_000) last.end = Math.max(last.end, s.end);
    else topics.push({ ...s, label: topic });
  }
  return { asked, topics: topics.filter((t) => t.end - t.start >= 10_000) };
}

/** A preview shorter than this isn't worth making one for. */
export const HIGHLIGHTS_MIN_EPISODE_MS = 10 * 60_000;
const HIGHLIGHT_MIN_MS = 10_000;
const HIGHLIGHT_MAX_MS = 120_000;
const HIGHLIGHTS_TOTAL_MS = 7 * 60_000;

/** The passages moved to transcript line starts, without overlaps, 10 s to 2 min each and 7 minutes in all at most. */
// deno-lint-ignore no-explicit-any
export function checkHighlights(o: any, segments: Segment[], lastMs: number): { highlights: Span[] } {
  const starts = segments.map((s) => s.s);
  /** The line start nearest to [ms] when there is one within 5 s. */
  const snap = (ms: number) => {
    let best = ms;
    let gap = 5_001;
    for (const s of starts) if (Math.abs(s - ms) < gap) [best, gap] = [s, Math.abs(s - ms)];
    return best;
  };
  const out: Span[] = [];
  let total = 0;
  for (const p of spansOf(o?.highlights, lastMs)) {
    const start = Math.max(snap(p.start), out.at(-1)?.end ?? 0);
    const end = Math.min(p.end >= lastMs ? lastMs : snap(p.end), start + HIGHLIGHT_MAX_MS);
    if (end - start < HIGHLIGHT_MIN_MS) continue;
    if (total + end - start > HIGHLIGHTS_TOTAL_MS) break;
    total += end - start;
    out.push({ start, end, label: p.label });
  }
  return { highlights: out };
}

/** The mentions whose name is in the transcript near its time (so nothing made up is listed), each once, in order. */
// deno-lint-ignore no-explicit-any
export function checkMentions(o: any, segments: Segment[]): { at: number; name: string; type: string; note: string }[] {
  const seen = new Set<string>();
  // deno-lint-ignore no-explicit-any
  return (Array.isArray(o?.mentions) ? o.mentions : []).map((m: any) => ({
    at: parseClock(m?.at),
    name: String(m?.name ?? "").trim().slice(0, 120),
    type: MENTION_TYPES.includes(m?.type) ? m.type : "other",
    note: String(m?.note ?? "").trim().slice(0, 200),
  }))
    .filter((m: { at: number | null; name: string }) => m.at != null && m.name && quoteFound(segments, m.at, m.name))
    .sort((a: { at: number }, b: { at: number }) => a.at - b.at)
    .filter((m: { name: string }) => {
      const key = quoteWords(m.name).join(" ");
      return seen.has(key) ? false : (seen.add(key), true);
    })
    .slice(0, 40);
}

/** Checks and normalises Gemini's answer into the stored shape (times in ms, sorted, within the episode). */
// deno-lint-ignore no-explicit-any
function normalise(kind: Kind, o: any, lastMs: number): unknown {
  const inRange = (ms: number | null): ms is number => ms != null && ms >= 0 && ms <= lastMs + 60_000;
  if (kind === "chapters") {
    // deno-lint-ignore no-explicit-any
    const list = (Array.isArray(o?.chapters) ? o.chapters : []).map((c: any) => ({ start: parseClock(c?.start), title: String(c?.title ?? "").trim().slice(0, 100) }))
      .filter((c: { start: number | null; title: string }) => inRange(c.start) && c.title)
      .sort((a: { start: number }, b: { start: number }) => a.start - b.start);
    // drop chapters starting within 20 s of the previous one
    const chapters = list.filter((c: { start: number }, i: number) => i === 0 || c.start - list[i - 1].start >= 20_000);
    if (chapters.length) chapters[0].start = 0;
    return { chapters };
  }
  if (kind === "summary") {
    // deno-lint-ignore no-explicit-any
    const points = (Array.isArray(o?.points) ? o.points : []).map((p: any) => ({ at: parseClock(p?.at), text: String(p?.text ?? "").trim() }))
      .filter((p: { at: number | null; text: string }) => inRange(p.at) && p.text)
      .sort((a: { at: number }, b: { at: number }) => a.at - b.at);
    return { summary: String(o?.summary ?? "").trim(), points };
  }
  // deno-lint-ignore no-explicit-any
  const ads = (Array.isArray(o?.ads) ? o.ads : []).map((a: any) => ({ start: parseClock(a?.start), end: parseClock(a?.end), label: String(a?.label ?? "Ad").trim().slice(0, 80) || "Ad" }))
    .filter((a: { start: number | null; end: number | null }) => inRange(a.start) && inRange(a.end) && a.end! > a.start! && a.end! - a.start! <= 10 * 60_000)
    .sort((a: { start: number }, b: { start: number }) => a.start - b.start);
  return { ads };
}

/**
 * Asks Gemini for JSON matching [schema]. Gemini answers 503 ("high demand") or 500 at busy times, or
 * hangs: go to the fallback model (GEMINI_FALLBACK_MODEL secret) if one is set. The
 * fallback is also used when the main model's per-minute free limit is reached (429), since each model
 * has its own limit. Edge functions are stopped after about 150 s, so only try again while there's time.
 * Returns the OK response and the model that gave it, or a ready error response.
 */
async function gemini(key: string, prompt: string, schema: unknown, temperature: number, light = false): Promise<{ res: Response; model: string; error?: undefined } | { error: Response; res?: undefined; model?: undefined }> {
  let model = mainModel();
  // Small jobs (bookmark titles) go to the lighter fallback model first: it answers in seconds,
  // while the main model is often overloaded and its retry can take over a minute.
  const lightModel = fallbackModel();
  if (light && lightModel) model = lightModel;
  const request = JSON.stringify({
    contents: [{ role: "user", parts: [{ text: prompt }] }],
    generationConfig: { responseMimeType: "application/json", responseSchema: schema, temperature },
  });
  // Phase 14: each try has its own time limit, so a main model that hangs (it once took 95 s and then
  // answered 503, leaving no time for the fallback) can't use up the function's ~150 s. A hung try
  // counts as a 503.
  const ask = async (m: string, limitMs: number): Promise<Response> => {
    const ctl = new AbortController();
    const timer = setTimeout(() => ctl.abort(), Math.max(5_000, limitMs));
    try {
      return await fetch(`${GEMINI}/${m}:generateContent`, {
        method: "POST",
        headers: { "Content-Type": "application/json", "x-goog-api-key": key },
        body: request,
        signal: ctl.signal,
      });
    } catch (e) {
      console.error(`Gemini ${m}: no answer within ${Math.round(limitMs / 1000)} s (${(e as Error).message})`);
      return new Response(JSON.stringify({ error: { code: 503, message: "No answer in time" } }), { status: 503 });
    } finally {
      clearTimeout(timer);
    }
  };
  const started = Date.now();
  const elapsed = () => Date.now() - started;
  const fallback = light && lightModel ? mainModel() : fallbackModel();
  const busy = (r: Response) => r.status === 503 || r.status === 500;
  // With a fallback, the first model gets 70 s; without one, it may use most of the time.
  let res = await ask(model, fallback && fallback !== model ? 70_000 : 120_000);
  // Same model again only when it said "busy" quickly and there's no fallback to go to instead.
  if (busy(res) && (!fallback || fallback === model) && elapsed() < 60_000) {
    console.error(`Gemini ${model} HTTP ${res.status}, trying again: ${(await res.text()).slice(0, 300)}`);
    await new Promise((r) => setTimeout(r, 5_000));
    res = await ask(model, 130_000 - elapsed());
  }
  if ((busy(res) || res.status === 404 || res.status === 429) && fallback && fallback !== model && elapsed() < 125_000) {
    console.error(`Gemini ${model} HTTP ${res.status}, using ${fallback}: ${(await res.text()).slice(0, 300)}`);
    model = fallback;
    res = await ask(model, 140_000 - elapsed());
  }
  if (!res.ok) {
    const detail = (await res.text()).slice(0, 800);
    // Shows in Supabase > Edge Functions > ai > Logs.
    console.error(`Gemini ${model} HTTP ${res.status}: ${detail}`);
    if (res.status === 429) return { error: json({ error: "Gemini's free limit is used up for now. Try again later (limits reset over the day).", detail }, 429) };
    let reason = "";
    try {
      reason = String(JSON.parse(detail)?.error?.message ?? "").slice(0, 200);
    } catch (_) {
      // not JSON
    }
    if (res.status === 503 || res.status === 500) {
      return { error: json({ error: "Gemini is overloaded right now (Google's side). Try again in a few minutes.", detail }, 503) };
    }
    if (res.status === 404) {
      return { error: json({ error: `Gemini doesn't offer the model "${model}" to this key. Set the GEMINI_MODEL secret to one it does.`, detail }, 502) };
    }
    return { error: json({ error: `Gemini returned HTTP ${res.status}${reason ? `: ${reason}` : ""}`, detail }, 502) };
  }
  return { res, model };
}

/** Gemini's JSON answer, or null if it isn't readable. */
// deno-lint-ignore no-explicit-any
async function answerOf(res: Response, model: string): Promise<any | null> {
  // deno-lint-ignore no-explicit-any
  const out: any = await res.json();
  // deno-lint-ignore no-explicit-any
  const text = (out?.candidates?.[0]?.content?.parts ?? []).map((p: any) => p?.text ?? "").join("");
  try {
    return JSON.parse(text);
  } catch (_) {
    console.error(`Gemini ${model}: unreadable answer (finishReason ${out?.candidates?.[0]?.finishReason}): ${JSON.stringify(out).slice(0, 800)}`);
    return null;
  }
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

// Phase 16 (PR C): model IDs from app_config win over the GEMINI_MODEL / GEMINI_FALLBACK_MODEL secrets,
// so a model shutdown can be fixed from Table Editor without a deploy.
let cfgMain = "";
let cfgFallback = "";
function useConfigModels(cfg: Record<string, unknown> | null) {
  cfgMain = typeof cfg?.gemini_model === "string" ? cfg.gemini_model.trim() : "";
  cfgFallback = typeof cfg?.gemini_fallback_model === "string" ? cfg.gemini_fallback_model.trim() : "";
}
const mainModel = () => cfgMain || Deno.env.get("GEMINI_MODEL") || DEFAULT_MODEL;
const fallbackModel = () => cfgFallback || Deno.env.get("GEMINI_FALLBACK_MODEL") || DEFAULT_FALLBACK_MODEL;

/** Phase 21: the new secret key first; the legacy service_role key only while no secret key exists. */
function serviceHeaders(): Record<string, string> {
  let key = "";
  try {
    key = Object.values(JSON.parse(Deno.env.get("SUPABASE_SECRET_KEYS") ?? "{}") as Record<string, string>)[0] ?? "";
  } catch (_) {
    // not set
  }
  key = key || Deno.env.get("SUPABASE_SERVICE_ROLE_KEY") || "";
  const h: Record<string, string> = { apikey: key };
  if (key.startsWith("eyJ")) h.Authorization = `Bearer ${key}`;
  return h;
}

/** Phase 13: a short title for a bookmarked passage of [what] ("a podcast" or "an audiobook"). */
async function titleFor(key: string, what: string, context: string, passage: string, episodeId: string): Promise<Response> {
  const prompt =
    `Write a short, specific title (3 to 8 words) for this moment of ${what}, as a note to find it again later. ` +
    "Name the topic or claim, not the speaker's manner. No quotation marks, no final full stop.\n\n" +
    `${context}\n\nPassage:\n${passage}`;
  const g = await gemini(key, prompt, { type: "OBJECT", properties: { title: { type: "STRING" } }, required: ["title"] }, 0.3, true);
  if (g.error) return g.error;
  const o = await answerOf(g.res, g.model);
  const title = String(o?.title ?? "").replace(/^["'“”]+|["'“”.]+$/g, "").trim().slice(0, 80);
  if (!title) return json({ error: "Gemini didn't give a title. Try again." }, 502);
  console.log(`Gemini ${g.model}: title for ${episodeId} OK`);
  return json({ kind: "title", data: { title }, model: g.model });
}

/** The user's own transcript (row-level security keeps it to theirs), or an error answer. */
async function savedTranscript(
  base: string, asUser: Record<string, string>, episodeId: string, userFilter: string, serverCall: boolean,
): Promise<{ segments: Segment[]; timed: boolean } | undefined | Response> {
  const tr = await fetch(`${base}/rest/v1/transcripts?select=segments,timed&episode_id=eq.${encodeURIComponent(episodeId)}${userFilter}`, { headers: asUser });
  if (!tr.ok) return json({ error: `Couldn't read the transcript (HTTP ${tr.status})` }, 502);
  const rows = await tr.json() as { segments: Segment[]; timed: boolean }[];
  let t = rows[0];
  // Phase 18-pre: after 012 the text lives in the shared copy (episode_transcripts); the person's row is a pointer.
  // Server calls (phase 21) may also find only the shared copy; for people, the read rule needs their own row.
  if ((t && (!Array.isArray(t.segments) || t.segments.length === 0)) || (!t && serverCall)) {
    const sh = await fetch(`${base}/rest/v1/episode_transcripts?select=segments,timed&episode_id=eq.${encodeURIComponent(episodeId)}`, { headers: asUser });
    if (sh.ok) {
      const s0 = (await sh.json() as { segments: Segment[]; timed: boolean }[])[0];
      if (s0 && Array.isArray(s0.segments)) {
        if (t) {
          t.segments = s0.segments;
          t.timed = s0.timed;
        } else {
          rows.push({ segments: s0.segments, timed: s0.timed });
        }
      }
    } else {
      await sh.body?.cancel(); // 011 not run yet: nothing shared to read
    }
  }
  return t ?? rows[0];
}

Deno.serve(async (req: Request) => {
  if (req.method === "OPTIONS") return new Response("ok", { headers: CORS });
  if (req.method !== "POST") return json({ error: "Use POST" }, 405);

  const base = Deno.env.get("SUPABASE_URL");
  // Phase 21 (D4): the new-episodes check calls this for a person (auto-prepare), with its own secret.
  const cronSecret = Deno.env.get("NEW_EPISODES_SECRET") ?? "";
  const serverCall = cronSecret !== "" && req.headers.get("x-earshot-cron") === cronSecret;
  let apikey = req.headers.get("apikey") ?? "";
  let asUser: Record<string, string>;
  if (serverCall) {
    asUser = serviceHeaders();
    apikey = asUser.apikey;
  } else {
    const auth = req.headers.get("authorization") ?? "";
    if (!base || !auth.toLowerCase().startsWith("bearer ") || !apikey) return json({ error: "Sign in first" }, 401);
    asUser = { Authorization: auth, apikey };
    const who = await fetch(`${base}/auth/v1/user`, { headers: asUser });
    if (!who.ok) return json({ error: "Sign in first" }, 401);
    await who.body?.cancel();
  }
  if (!base) return json({ error: "Sign in first" }, 401);

  let body: {
    episodeId?: string; kind?: string; title?: string; podcast?: string; question?: string; startMs?: number; endMs?: number; passage?: string;
    upToMs?: number; lastMinutes?: number; topics?: unknown; segments?: unknown; description?: string; podcasts?: { feed?: string; title?: string }[];
  };
  try {
    body = await req.json();
  } catch (_) {
    return json({ error: "Expected JSON" }, 400);
  }
  const episodeId = String(body.episodeId ?? "");
  // Server calls name the person; they may only ask for what auto-prepare saves.
  const actAs = serverCall ? String((body as { userId?: string }).userId ?? "") : "";
  if (serverCall && (!/^[0-9a-f-]{36}$/i.test(actAs) || !["chapters", "summary", "ads"].includes(String(body.kind)))) {
    return json({ error: "userId and kind (chapters, summary or ads) are required" }, 400);
  }
  const userFilter = actAs ? `&user_id=eq.${actAs}` : "";
  const kind = body.kind as Kind | "ask" | "title" | "recap" | "playlist";
  if (!(kind in PROMPTS || kind === "ask" || kind === "title" || kind === "recap" || kind === "playlist") || (!episodeId && kind !== "playlist")) {
    return json({ error: "episodeId and kind (chapters, summary, ads, mentions, topics, highlights, ask, title, recap or playlist) are required" }, 400);
  }

  const cfg = await readAppConfig(base, apikey);
  useConfigModels(cfg);
  const paused = pausedBy(cfg, kind === "ads" ? "ad_finding_on" : "ai_on");
  if (paused) return json({ error: paused, paused: true }, 503);

  const key = Deno.env.get("GEMINI_API_KEY");
  if (!key) return json({ error: "GEMINI_API_KEY secret is not set" }, 500);

  // Phase 18: "Describe a playlist in words": turns a sentence into smart-playlist filters. Not saved here; the
  // app shows the filters in its editor for the person to check and save. Needs no transcript.
  if (kind === "playlist") {
    const description = String(body.description ?? "").trim().slice(0, 500);
    if (!description) return json({ error: "Describe the playlist first" }, 400);
    const shows = (Array.isArray(body.podcasts) ? body.podcasts : [])
      .map((p) => ({ feed: String(p?.feed ?? ""), title: String(p?.title ?? "").slice(0, 120) }))
      .filter((p) => p.feed && p.title)
      .slice(0, 400);
    const list = shows.map((p, i) => `${i + 1}. ${p.title}`).join("\n");
    const prompt =
      "Turn the listener's description into filters for a smart playlist in their podcast app. Only use what the " +
      "description asks for; leave everything else unset. Filters: podcasts (pick by number from the list below; " +
      "leave empty for all their podcasts), status (unplayed, not_started, in_progress, played or any; default unplayed), " +
      "downloaded (only downloaded episodes), minMinutes and maxMinutes (episode length), withinDays (released in the " +
      "last N days), keywords (comma-separated words; the episode title must contain one), sort (newest, oldest, " +
      "shortest or longest) and limit (at most this many episodes, default 100). Also give a short name for the playlist " +
      `(under 30 characters).\n\nDescription: ${description}\n\nTheir podcasts:\n${list || "(none)"}`;
    const schema = {
      type: "OBJECT",
      properties: {
        name: { type: "STRING" },
        podcasts: { type: "ARRAY", items: { type: "INTEGER" } },
        status: { type: "STRING", enum: ["unplayed", "not_started", "in_progress", "played", "any"] },
        downloaded: { type: "BOOLEAN" },
        minMinutes: { type: "INTEGER" },
        maxMinutes: { type: "INTEGER" },
        withinDays: { type: "INTEGER" },
        keywords: { type: "STRING" },
        sort: { type: "STRING", enum: ["newest", "oldest", "shortest", "longest"] },
        limit: { type: "INTEGER" },
      },
      required: ["name"],
    };
    const g = await gemini(key, prompt, schema, 0.1, true);
    if (g.error) return g.error;
    // deno-lint-ignore no-explicit-any
    const o = await answerOf(g.res, g.model) as any;
    if (!o) return json({ error: "Gemini's answer wasn't readable. Try again." }, 502);
    const pos = (v: unknown, max: number) => (typeof v === "number" && isFinite(v) && v > 0 ? Math.min(Math.round(v), max) : null);
    const feeds = (Array.isArray(o.podcasts) ? o.podcasts : [])
      .map((n: unknown) => (typeof n === "number" ? shows[Math.round(n) - 1]?.feed : undefined))
      .filter((f: string | undefined): f is string => !!f);
    const filters = {
      podcasts: [...new Set(feeds)],
      status: ["unplayed", "not_started", "in_progress", "played", "any"].includes(o.status) ? o.status : "unplayed",
      downloaded: o.downloaded === true,
      minMinutes: pos(o.minMinutes, 600),
      maxMinutes: pos(o.maxMinutes, 600),
      withinDays: pos(o.withinDays, 3650),
      keywords: String(o.keywords ?? "").trim().slice(0, 200),
      sort: ["newest", "oldest", "shortest", "longest"].includes(o.sort) ? o.sort : "newest",
      limit: pos(o.limit, 500) ?? 100,
    };
    console.log(`Gemini ${g.model}: playlist OK`);
    return json({ kind, data: { name: String(o.name ?? "").trim().slice(0, 40) || "Playlist", filters }, model: g.model });
  }

  // Audiobook bookmarks: the phone sends the words around the bookmark. A book has no transcript on the server.
  if (kind === "title" && body.passage !== undefined) {
    const passage = String(body.passage).replace(/\s+/g, " ").trim().slice(0, 4_000);
    if (!passage) return json({ error: "No transcript text at this bookmark" }, 400);
    const about = [body.podcast ? `Book: ${body.podcast}` : "", body.title ? `Part: ${body.title}` : ""].filter(Boolean).join("\n");
    return await titleFor(key, "an audiobook", about, passage, episodeId);
  }

  // Audiobook chapters: the text comes from the phone and isn't kept.
  const book = body.segments !== undefined;
  let t: { segments: Segment[]; timed: boolean } | undefined;
  if (book) {
    if (serverCall || !BOOK_KINDS.includes(kind)) return json({ error: "That isn't available for audiobooks" }, 400);
    t = { segments: bookSegments(body.segments), timed: true };
    if (!t.segments.length) return json({ error: "This chapter has no transcript yet" }, 400);
  } else {
    const saved = await savedTranscript(base, asUser, episodeId, userFilter, serverCall);
    if (saved instanceof Response) return saved;
    t = saved;
  }
  if (!t || !Array.isArray(t.segments) || t.segments.length === 0) return json({ error: "This episode has no transcript yet. Get one first (Transcript)." }, 400);
  if (!t.timed) return json({ error: "This episode's transcript has no timings, so moments can't be placed. Transcribe it instead." }, 400);
  const lastMs = Math.max(...t.segments.map((s) => s.e || s.s || 0));
  const context = [
    body.podcast ? `${book ? "Book" : "Podcast"}: ${body.podcast}` : "",
    body.title ? `${book ? "Chapter" : "Episode"}: ${body.title}` : "",
  ].filter(Boolean).join("\n");

  // Phase 13: a typed question, answered from the transcript with quotes and their times. Not saved.
  if (kind === "ask") {
    const question = String(body.question ?? "").trim().slice(0, 500);
    if (!question) return json({ error: "Type a question first" }, 400);
    const prompt =
      (book
        ? `${BOOK_RULE}Answer the listener's question about this audiobook. The transcript ends where they have got to; if the answer isn't in it, don't say whether it comes up later. `
        : "Answer the listener's question about this podcast episode using only what is said in the transcript below. ") +
      `Answer in plain language in 1 to 4 short paragraphs (no headings, no bullet characters, no Markdown). If the ${book ? "transcript" : "episode"} ` +
      "doesn't cover it, say so plainly in one sentence instead of guessing. Then give up to 4 short quotes from the " +
      "transcript that support the answer, each with the timestamp of the transcript line where it is said, copied exactly.\n" +
      `Timestamps are h:mm:ss or m:ss, exactly as written at the start of the transcript lines.\n\n${context}\n\nQuestion: ${question}\n\nTranscript:\n${transcriptText(t.segments)}`;
    const schema = {
      type: "OBJECT",
      properties: {
        answer: { type: "STRING" },
        quotes: { type: "ARRAY", items: { type: "OBJECT", properties: { at: { type: "STRING" }, text: { type: "STRING" } }, required: ["at", "text"] } },
      },
      required: ["answer", "quotes"],
    };
    const g = await gemini(key, prompt, schema, 0.2);
    if (g.error) return g.error;
    const o = await answerOf(g.res, g.model);
    if (!o) return json({ error: "Gemini's answer wasn't readable. Try again." }, 502);
    const segments = t.segments;
    // deno-lint-ignore no-explicit-any
    const quotes = (Array.isArray(o?.quotes) ? o.quotes : []).map((q: any) => ({ at: parseClock(q?.at), text: String(q?.text ?? "").trim().slice(0, 400) }))
      .filter((q: { at: number | null; text: string }) => q.at != null && q.at <= lastMs + 60_000 && q.text)
      // Row 27 (A12): found = the words are in the transcript near the stated time (apps tick it or grey it out).
      .map((q: { at: number; text: string }) => ({ ...q, found: quoteFound(segments, q.at, q.text) }));
    console.log(`Gemini ${g.model}: ask for ${episodeId} OK (${quotes.filter((q: { found: boolean }) => q.found).length}/${quotes.length} quotes found)`);
    return json({ kind, data: { answer: String(o?.answer ?? "").trim(), quotes }, model: g.model });
  }

  // Phase 13: a short title for a bookmark, from the transcript around it. Not saved here (the bookmark is).
  if (kind === "title") {
    const from = Math.max(0, Number(body.startMs ?? 0) - 5_000);
    const to = Number(body.endMs ?? 0) + 5_000;
    const passage = t.segments.filter((s) => (s.e || s.s) >= from && s.s <= to).map((s) => s.t.replace(/\s+/g, " ").trim()).join(" ").slice(0, 4_000);
    if (!passage) return json({ error: "No transcript text at this bookmark" }, 400);
    return await titleFor(key, "a podcast", context, passage, episodeId);
  }

  // Phase 19 (A2): "Catch me up": a recap of only the part already heard (no spoilers), or of the last few
  // minutes before [upToMs] (lastMinutes). Not saved: it depends on where the listener is.
  if (kind === "recap") {
    const upTo = Math.max(0, Number(body.upToMs ?? 0));
    if (upTo < 30_000) return json({ error: "Nothing to recap yet: listen a little first." }, 400);
    const lastMinutes = Math.min(30, Math.max(0, Number(body.lastMinutes ?? 0)));
    const from = lastMinutes > 0 ? Math.max(0, upTo - lastMinutes * 60_000) : 0;
    const heard = t.segments.filter((x) => x.s >= from && (book ? x.e : x.s) <= upTo);
    if (!heard.length) return json({ error: "No transcript for the part you've heard" }, 400);
    const what = book ? "audiobook" : "podcast episode";
    const prompt =
      (book ? BOOK_RULE : "") +
      (lastMinutes > 0
        ? `Recap the last ${lastMinutes} minutes of this ${what} for a listener who drifted off. `
        : `Recap this ${what} up to where the listener stopped, for someone coming back to it after a few days. `) +
      "Use only the transcript below, which ends where they are now: never mention or guess anything after it. " +
      "Write 1 to 3 short paragraphs in plain language (no headings, no bullet characters, no Markdown), ending with what was " +
      `${book ? "happening" : "being discussed"} just now. Then list up to 5 key moments, each with the transcript timestamp where it starts and one ` +
      "sentence describing it. Leave out ads.\n" +
      `Timestamps are h:mm:ss or m:ss, exactly as written at the start of the transcript lines.\n\n${context}\n\nTranscript so far:\n${transcriptText(heard)}`;
    const g = await gemini(key, prompt, SCHEMAS.summary, 0.2);
    if (g.error) return g.error;
    const o = await answerOf(g.res, g.model);
    if (!o) return json({ error: "Gemini's answer wasn't readable. Try again." }, 502);
    const data = normalise("summary", o, upTo) as { summary: string; points: { at: number }[] };
    data.points = data.points.filter((p) => p.at >= from && p.at <= upTo);
    console.log(`Gemini ${g.model}: recap for ${episodeId} OK`);
    return json({ kind, data, model: g.model });
  }

  const topics = kind === "topics" ? cleanTopics(body.topics) : [];
  if (kind === "topics" && !topics.length) return json({ error: "Name a topic to mute first (Settings, AI from transcripts)" }, 400);
  if (kind === "highlights" && lastMs < HIGHLIGHTS_MIN_EPISODE_MS) return json({ error: "This episode is under 10 minutes, so there's nothing to preview: just play it." }, 400);
  const muted = topics.length ? `\n\nMuted topics:\n${topics.map((x) => `- ${x}`).join("\n")}` : "";
  const ask = book ? BOOK_RULE + BOOK_PROMPTS[kind] : PROMPTS[kind];
  const prompt = `${ask}${muted}\nTimestamps are h:mm:ss or m:ss, exactly as written at the start of the transcript lines.\n\n${context}\n\nTranscript:\n${transcriptText(t.segments)}`;

  const g = await gemini(key, prompt, SCHEMAS[kind], 0.2);
  if (g.error) return g.error;
  const model = g.model;
  const parsed = await answerOf(g.res, model);
  if (parsed == null) return json({ error: "Gemini's answer wasn't readable. Try again." }, 502);
  const data = kind === "mentions" ? { mentions: checkMentions(parsed, t.segments) }
    : kind === "topics" ? checkTopics(parsed, topics, lastMs)
    : kind === "highlights" ? checkHighlights(parsed, t.segments, lastMs)
    : normalise(kind, parsed, lastMs);
  console.log(`Gemini ${model}: ${kind} for ${episodeId} OK`);
  if (kind === "chapters" && (data as { chapters: unknown[] }).chapters.length < 2) return json({ error: "Gemini couldn't find chapters in this episode." }, 502);

  if (kind === "highlights" && (data as { highlights: unknown[] }).highlights.length < 2) return json({ error: "Gemini couldn't pick highlights in this episode." }, 502);

  if (book) return json({ kind, data, model, saved: false });

  const now = Date.now();
  const save = await fetch(`${base}/rest/v1/episode_ai?on_conflict=user_id,episode_id,kind`, {
    method: "POST",
    headers: { ...asUser, "Content-Type": "application/json", Prefer: "resolution=merge-duplicates,return=minimal" },
    body: JSON.stringify({ ...(actAs ? { user_id: actAs } : {}), episode_id: episodeId, kind, data, model, created_at: now, changed_at: now }),
  });
  if (!save.ok) {
    const detail = (await save.text()).slice(0, 300);
    // Still hand back the result; it just won't sync until 006_ai.sql is run.
    return json({ kind, data, model, saved: false, detail });
  }
  return json({ kind, data, model, saved: true });
});
