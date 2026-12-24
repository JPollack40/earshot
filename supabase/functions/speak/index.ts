// Earshot: read a piece of a web article aloud with Deepgram Aura-2 (Supabase Edge Function "speak").
//
// The phone splits an article you shared into pieces (a paragraph, at most 2,000 characters: Deepgram's
// limit) and asks for one at a time. The sound comes back as it is made and is stored only on the phone.
// Deepgram charges by the character, so only voices listed here and pieces within the limit are passed on.
//
// Only a signed-in user of this project may call it (same check as transcribe).
// Secret: DEEPGRAM_API_KEY (already set for transcribe). Paused together with transcribe (app_config.transcribe_on):
// both spend the same Deepgram credit.
//
// Call: POST https://<project-ref>.supabase.co/functions/v1/speak
//   body: { "text": "One paragraph.", "voice": "athena" }
// Returns: the sound as raw 16-bit little-endian mono samples, 24,000 a second (audio/l16;rate=24000), no header.
//   Every request sends mip_opt_out=true: the text isn't kept for Deepgram's Model Improvement Program.
// Errors: { "error": "message" } with HTTP 4xx/5xx (402 = the credit is used up, 429 = too busy).

const CORS = {
  "Access-Control-Allow-Origin": "*",
  "Access-Control-Allow-Headers": "apikey, authorization, content-type, x-client-info",
  "Access-Control-Allow-Methods": "POST, OPTIONS",
};

/** Aura-2's English voices Earshot offers (CloudVoice.kt has the same list, with descriptions). */
export const VOICES = ["athena", "hera", "pandora", "draco", "orion", "jupiter"];
export const MAX_CHARS = 2000;

export function speakUrl(voice: string): string {
  return `https://api.deepgram.com/v1/speak?model=aura-2-${voice}-en&encoding=linear16&container=none&sample_rate=24000&mip_opt_out=true`;
}

/** The text and voice of a request, or the reason it can't be used. */
export function readBody(body: unknown): { text: string; voice: string } | { error: string } {
  const b = (body ?? {}) as Record<string, unknown>;
  // "\{" starts one of Deepgram's own voice commands, so an article can't be allowed to contain it.
  const text = typeof b.text === "string" ? b.text.replace(/\\+(?=[{}])/g, "").trim() : "";
  if (!text) return { error: "Missing text" };
  if (text.length > MAX_CHARS) return { error: `At most ${MAX_CHARS} characters at a time` };
  if (typeof b.voice !== "string" || !VOICES.includes(b.voice)) return { error: "Unknown voice" };
  return { text, voice: b.voice };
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

/** Serena's message when Deepgram is switched off (public.app_config), else null. Carries on when it can't be read. */
async function paused(apikey: string): Promise<string | null> {
  try {
    const base = Deno.env.get("SUPABASE_URL") ?? "";
    const res = await fetch(`${base}/rest/v1/app_config?id=eq.1&select=*`, { headers: { apikey }, signal: AbortSignal.timeout(5_000) });
    if (!res.ok) {
      await res.body?.cancel();
      return null;
    }
    const cfg = (await res.json() as Record<string, unknown>[])?.[0];
    return cfg && cfg.transcribe_on === false ? String(cfg.paused_message || "Paused for now.") : null;
  } catch (_) {
    return null;
  }
}

/** Deepgram's refusal, with a status the app understands. */
async function deepgramError(res: Response): Promise<Response> {
  let msg = `HTTP ${res.status}`;
  try {
    const b = await res.json();
    msg = b?.err_msg ?? b?.message ?? b?.error ?? msg;
  } catch (_) {
    // Keep the status.
  }
  const status =
    res.status === 401 || res.status === 403 ? 500 // our key's problem, not the caller's
    : res.status === 402 || res.status === 429 ? res.status
    : res.status >= 400 && res.status < 500 ? 422
    : 502;
  const hint = res.status === 401 ? " (check DEEPGRAM_API_KEY)" : res.status === 402 ? " (Deepgram credit used up)" : "";
  return json({ error: `Deepgram: ${msg}${hint}` }, status);
}

if (typeof Deno !== "undefined") {
  Deno.serve(async (req: Request) => {
    if (req.method === "OPTIONS") return new Response("ok", { headers: CORS });
    if (req.method !== "POST") return json({ error: "Use POST" }, 405);
    if (!(await signedIn(req))) return json({ error: "Sign in first" }, 401);
    const key = Deno.env.get("DEEPGRAM_API_KEY");
    if (!key) return json({ error: "DEEPGRAM_API_KEY isn't set in Supabase (Edge Functions > Secrets)" }, 500);
    let body: unknown;
    try {
      body = await req.json();
    } catch (_) {
      return json({ error: "Send JSON" }, 400);
    }
    const ask = readBody(body);
    if ("error" in ask) return json({ error: ask.error }, 400);
    const pause = await paused(req.headers.get("apikey") ?? "");
    if (pause) return json({ error: pause, paused: true }, 503);
    try {
      const res = await fetch(speakUrl(ask.voice), {
        method: "POST",
        headers: { Authorization: `Token ${key}`, "Content-Type": "application/json" },
        body: JSON.stringify({ text: ask.text }),
      });
      if (!res.ok) return await deepgramError(res);
      return new Response(res.body, { headers: { ...CORS, "Content-Type": "audio/l16;rate=24000" } });
    } catch (e) {
      return json({ error: e instanceof Error ? e.message : String(e) }, 502);
    }
  });
}
