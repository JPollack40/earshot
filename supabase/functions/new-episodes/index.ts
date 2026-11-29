// Earshot: server-side new-episode check (Supabase Edge Function "new-episodes"), phase 10.
//
// Every 15 minutes (pg_cron, see supabase/migrations/005_schedule_new_episodes.sql) this asks Podcast
// Index for new episodes of every subscribed feed at once (/episodes/byfeedid takes up to 200 feed ids
// and a "since" time), adds them to each subscriber's library with their new-episode rule applied
// (SQL function new_episodes_insert in 004), so the web player stays current without the phone, and
// sends a "New episode" notification with a Play button to phones that registered for them.
//
// Secrets (Dashboard > Edge Functions > Secrets):
//   PODCASTINDEX_KEY, PODCASTINDEX_SECRET   (already there for podcast-search)
//   NEW_EPISODES_SECRET                     random text; the schedule sends it in x-earshot-cron
//   FCM_SERVICE_ACCOUNT                     optional: the Firebase service account JSON (whole file).
//                                           Without it, episodes are still added; no notifications.
//   GEMINI_API_KEY, GEMINI_FALLBACK_MODEL   (already there for "ai") phase 14: bookmark titles.
// Provided by Supabase: SUPABASE_URL, SUPABASE_SERVICE_ROLE_KEY (or SUPABASE_SECRET_KEYS).
// Settings: turn "Verify JWT" OFF for this function (the schedule sends its own secret, not a JWT).
//
// Phase 14: afterwards, while time allows, it also titles bookmarks that still have no title (Gemini was
// busy or the app was closed when their transcript arrived). Needs supabase/migrations/008_bookmark_titles.sql;
// without it this step is skipped quietly.
//
// Phase 21 (D2): every 6 hours it also reads the Deepgram credit left (needs 014_owner_console.sql; skipped
// quietly without it) into usage_watch, and below its warning level sends the owners' phones a warning
// (at most every 3 days). Optional secret DEEPGRAM_ADMIN_KEY if the DEEPGRAM_API_KEY can't read billing.
//
// Phase 21 (D4): auto-prepare (needs 015_auto_prepare.sql, OFF until switched on in the owner console).
// A new episode of a show switched on for auto-prepare (podcasts.auto_prepare, 016; the owners' only, unless switched to everyone) without a feed transcript
// is transcribed with Deepgram within the monthly hours budget, then the ai function (called with
// NEW_EPISODES_SECRET) finds its ads and, without feed chapters, its chapters, so it arrives with Skip ad
// ready. Feed transcripts are left to the phone, which reads them for free, unless the show is also set to
// ignore the feed's transcript (podcasts.own_transcript, 017: Behind the Bastards' leaves out the ads); then
// Deepgram transcribes it anyway and replaces the feed copy. Uses DEEPGRAM_API_KEY.
//
// Row 33b (needs 023 and 024; each part is skipped quietly without them): pushes for Send to a friend when the
// friend-push call didn't happen, for topic alerts (saved transcript searches matched by a trigger when a new
// transcript is saved) and for new episodes of followed people, which it also looks up in Podcast Index
// (/search/byperson, each name at most every 6 hours, 5 names a run).
//
// Returns { feeds, lookedUp, checked, found, added, notified, credit, prepared, people, pushed33b, titled, errors }.

const API = "https://api.podcastindex.org/api/1.0";
const BATCH = 200; // Podcast Index's limit of feed ids per byfeedid call
const OVERLAP_S = 30 * 60; // ask for a little more than the last 15 minutes; duplicates are ignored
const FIRST_LOOK_S = 24 * 60 * 60; // a feed seen for the first time: only the last day counts as new

function json(body: unknown, status = 200): Response {
  return new Response(JSON.stringify(body), { status, headers: { "Content-Type": "application/json; charset=utf-8" } });
}

/** Phase 16: the new secret key first; the legacy service_role key only while no secret key exists. */
function serviceKey(): string {
  try {
    const keys = Object.values(JSON.parse(Deno.env.get("SUPABASE_SECRET_KEYS") ?? "{}") as Record<string, string>);
    if (keys.length) return keys[0];
  } catch (_) {
    // not set
  }
  const legacy = Deno.env.get("SUPABASE_SERVICE_ROLE_KEY");
  if (legacy) return legacy;
  throw new Error("No service role / secret key in the function's environment");
}

/** PostgREST call as the service role (bypasses row-level security; only used for the RPCs and feed_checks). */
async function db(path: string, init: RequestInit = {}): Promise<unknown> {
  const key = serviceKey();
  const headers: Record<string, string> = {
    apikey: key,
    "Content-Type": "application/json",
    ...(init.headers as Record<string, string> ?? {}),
  };
  if (key.startsWith("eyJ")) headers.Authorization = `Bearer ${key}`; // legacy JWT keys
  const res = await fetch(`${Deno.env.get("SUPABASE_URL")}/rest/v1/${path}`, { ...init, headers });
  const text = await res.text();
  if (!res.ok) throw new Error(`Database ${path.split("?")[0]}: HTTP ${res.status} ${text.slice(0, 300)}`);
  return text ? JSON.parse(text) : null;
}

async function sha1Hex(text: string): Promise<string> {
  const digest = await crypto.subtle.digest("SHA-1", new TextEncoder().encode(text));
  return Array.from(new Uint8Array(digest)).map((b) => b.toString(16).padStart(2, "0")).join("");
}

/** The app's episode id: first 10 bytes of SHA-1(feed url + "\n" + guid), as hex. */
async function episodeId(feedUrl: string, guid: string): Promise<string> {
  return (await sha1Hex(feedUrl + "\n" + guid)).slice(0, 20);
}

// deno-lint-ignore no-explicit-any
async function podcastIndex(path: string): Promise<any> {
  const key = Deno.env.get("PODCASTINDEX_KEY");
  const secret = Deno.env.get("PODCASTINDEX_SECRET");
  if (!key || !secret) throw new Error("PODCASTINDEX_KEY / PODCASTINDEX_SECRET secrets are not set");
  const date = Math.floor(Date.now() / 1000).toString();
  const res = await fetch(`${API}${path}`, {
    headers: {
      "User-Agent": "Earshot/0.1",
      "X-Auth-Key": key,
      "X-Auth-Date": date,
      "Authorization": await sha1Hex(key + secret + date),
    },
  });
  if (!res.ok) throw new Error(`Podcast Index ${path.split("?")[0]}: HTTP ${res.status}`);
  return await res.json();
}

type FeedRow = { feed_url: string; pi_feed_id: number | null; looked_up_at: string | null; checked_since: number };

// ---------------------------------------------------------------- Firebase Cloud Messaging (HTTP v1)

type ServiceAccount = { project_id: string; client_email: string; private_key: string; token_uri?: string };

function b64url(data: Uint8Array | string): string {
  const bytes = typeof data === "string" ? new TextEncoder().encode(data) : data;
  let s = "";
  for (const b of bytes) s += String.fromCharCode(b);
  return btoa(s).replace(/\+/g, "-").replace(/\//g, "_").replace(/=+$/, "");
}

async function fcmAccessToken(sa: ServiceAccount): Promise<string> {
  const now = Math.floor(Date.now() / 1000);
  const aud = sa.token_uri ?? "https://oauth2.googleapis.com/token";
  const unsigned = b64url(JSON.stringify({ alg: "RS256", typ: "JWT" })) + "." + b64url(JSON.stringify({
    iss: sa.client_email,
    scope: "https://www.googleapis.com/auth/firebase.messaging",
    aud,
    iat: now,
    exp: now + 3600,
  }));
  const pem = sa.private_key.replace(/-----[^-]+-----/g, "").replace(/\s+/g, "");
  const der = Uint8Array.from(atob(pem), (c) => c.charCodeAt(0));
  const key = await crypto.subtle.importKey("pkcs8", der, { name: "RSASSA-PKCS1-v1_5", hash: "SHA-256" }, false, ["sign"]);
  const sig = new Uint8Array(await crypto.subtle.sign("RSASSA-PKCS1-v1_5", key, new TextEncoder().encode(unsigned)));
  const res = await fetch(aud, {
    method: "POST",
    headers: { "Content-Type": "application/x-www-form-urlencoded" },
    body: new URLSearchParams({ grant_type: "urn:ietf:params:oauth:grant-type:jwt-bearer", assertion: unsigned + "." + b64url(sig) }),
  });
  if (!res.ok) throw new Error(`Google token: HTTP ${res.status} ${(await res.text()).slice(0, 200)}`);
  return (await res.json()).access_token;
}

type Added = { user_id: string; episode_id: string; title: string; podcast_title: string; image_url: string | null; action: string; pinned: boolean };
type Device = { user_id: string; token: string; notify: string };

/** Sends one data message per new episode to each of the user's phones that wants it. Returns how many were sent. */
async function notify(added: Added[], errors: string[]): Promise<number> {
  const raw = Deno.env.get("FCM_SERVICE_ACCOUNT");
  const wanted = added.filter((a) => a.action !== "skip");
  if (!raw || wanted.length === 0) return 0;
  const sa = JSON.parse(raw) as ServiceAccount;
  const users = [...new Set(wanted.map((a) => a.user_id))];
  const devices = await db(
    `push_devices?select=user_id,token,notify&notify=neq.off&user_id=in.(${users.join(",")})`,
  ) as Device[];
  if (devices.length === 0) return 0;
  const token = await fcmAccessToken(sa);
  let sent = 0;
  for (const a of wanted) {
    for (const d of devices.filter((d) => d.user_id === a.user_id)) {
      if (d.notify === "pinned" && !a.pinned) continue;
      const res = await fetch(`https://fcm.googleapis.com/v1/projects/${sa.project_id}/messages:send`, {
        method: "POST",
        headers: { Authorization: `Bearer ${token}`, "Content-Type": "application/json" },
        body: JSON.stringify({
          message: {
            token: d.token,
            // Data only: the app builds the notification itself (with its Play button).
            data: {
              type: "new_episode",
              episode_id: a.episode_id,
              title: a.title ?? "",
              podcast: a.podcast_title ?? "",
              image: a.image_url ?? "",
              queued: a.action.startsWith("queue") ? "1" : "0",
            },
            android: { priority: "high", ttl: "86400s" },
          },
        }),
      });
      if (res.ok) {
        sent++;
      } else {
        const body = await res.text();
        // The app was uninstalled or the token replaced: forget this phone.
        if (res.status === 404 || body.includes("UNREGISTERED")) {
          await db(`push_devices?token=eq.${encodeURIComponent(d.token)}`, { method: "DELETE" });
        } else {
          errors.push(`FCM: HTTP ${res.status} ${body.slice(0, 200)}`);
        }
      }
    }
  }
  return sent;
}

// ---------------------------------------------------------------- the check

// ------------------------------------------------------------------ bookmark titles (phase 14)

const GEMINI = "https://generativelanguage.googleapis.com/v1beta/models";
const DEFAULT_MODEL = "gemini-3.8-flash"; // same default as the "ai" function
const DEFAULT_FALLBACK_MODEL = "gemini-3.5-flash-lite"; // phase 16
// Phase 16: app_config.gemini_model / gemini_fallback_model win over the secrets (read in titleBookmarks).
let cfgMain = "";
let cfgFallback = "";
const TITLES_PER_RUN = 10;

interface TitleTodo { user_id: string; id: string; episode_id: string; episode_title: string; podcast_title: string; passage: string }

/** One short title from Gemini, light model first (same prompt as the "ai" function's "title"). */
async function geminiTitle(todo: TitleTodo): Promise<string> {
  const key = Deno.env.get("GEMINI_API_KEY");
  if (!key) throw new Error("GEMINI_API_KEY secret is not set");
  const main = cfgMain || Deno.env.get("GEMINI_MODEL") || DEFAULT_MODEL;
  const light = cfgFallback || Deno.env.get("GEMINI_FALLBACK_MODEL") || DEFAULT_FALLBACK_MODEL;
  const models = light && light !== main ? [light, main] : [main];
  const context = [todo.podcast_title ? `Podcast: ${todo.podcast_title}` : "", todo.episode_title ? `Episode: ${todo.episode_title}` : ""].filter(Boolean).join("\n");
  const prompt =
    "Write a short, specific title (3 to 8 words) for this moment of a podcast, as a note to find it again later. " +
    "Name the topic or claim, not the speaker's manner. No quotation marks, no final full stop.\n\n" +
    `${context}\n\nPassage:\n${todo.passage}`;
  const body = JSON.stringify({
    contents: [{ role: "user", parts: [{ text: prompt }] }],
    generationConfig: { responseMimeType: "application/json", responseSchema: { type: "OBJECT", properties: { title: { type: "STRING" } }, required: ["title"] }, temperature: 0.3 },
  });
  let last = "";
  for (const m of models) {
    const res = await fetch(`${GEMINI}/${m}:generateContent`, { method: "POST", headers: { "Content-Type": "application/json", "x-goog-api-key": key }, body });
    if (!res.ok) {
      last = `Gemini ${m} HTTP ${res.status}: ${(await res.text()).slice(0, 200)}`;
      continue;
    }
    // deno-lint-ignore no-explicit-any
    const out: any = await res.json();
    const text = out?.candidates?.[0]?.content?.parts?.map((p: { text?: string }) => p.text ?? "").join("") ?? "";
    try {
      const title = String(JSON.parse(text)?.title ?? "").replace(/^["'“”]+|["'“”.]+$/g, "").trim().slice(0, 80);
      if (title) return title;
    } catch (_) {
      // unreadable: try the next model
    }
    last = `Gemini ${m}: no title in the answer`;
  }
  throw new Error(last || "No title");
}

// ---------------------------------------------------------------- phase 21 (D2): Deepgram credit watch

const CREDIT_EVERY_MS = 6 * 3600 * 1000;
const WARN_AGAIN_MS = 3 * 24 * 3600 * 1000;

/** Deepgram credit left in USD, summed over the key's first project's balances. */
async function deepgramBalance(): Promise<number> {
  const key = Deno.env.get("DEEPGRAM_ADMIN_KEY") || Deno.env.get("DEEPGRAM_API_KEY");
  if (!key) throw new Error("No DEEPGRAM_API_KEY secret");
  const headers = { Authorization: `Token ${key}` };
  const pr = await fetch("https://api.deepgram.com/v1/projects", { headers });
  if (!pr.ok) throw new Error(`Deepgram projects: HTTP ${pr.status}${pr.status === 403 ? " (this key can't list projects: add a DEEPGRAM_ADMIN_KEY)" : ""}`);
  const projects = ((await pr.json()) as { projects?: { project_id?: string }[] }).projects ?? [];
  const id = projects[0]?.project_id;
  if (!id) throw new Error("Deepgram: no project for this key");
  const br = await fetch(`https://api.deepgram.com/v1/projects/${id}/balances`, { headers });
  const text = await br.text();
  if (!br.ok) throw new Error(`Deepgram balances: HTTP ${br.status}${br.status === 403 ? " (this key can't read billing: add a DEEPGRAM_ADMIN_KEY)" : ""}`);
  const balances = (JSON.parse(text) as { balances?: { amount?: number | string; units?: string }[] }).balances;
  if (!Array.isArray(balances)) throw new Error(`Deepgram balances: unexpected answer ${text.slice(0, 200)}`);
  return balances
    .filter((b) => !b.units || b.units.toLowerCase() === "usd")
    .reduce((sum, b) => sum + (Number(b.amount) || 0), 0);
}

type UsageRow = { deepgram_balance_usd: number | null; deepgram_checked_at: string | null; warn_below_usd: number; warned_at: string | null };

/** Every 6 hours: reads the credit, saves it, and warns the owners when it's low. Returns the credit, or null. */
async function creditWatch(errors: string[]): Promise<number | null> {
  let rows: UsageRow[];
  try {
    rows = await db("usage_watch?id=eq.1&select=deepgram_balance_usd,deepgram_checked_at,warn_below_usd,warned_at") as UsageRow[];
  } catch (_) {
    return null; // 014 not run yet
  }
  const row = rows[0];
  if (!row) return null;
  if (row.deepgram_checked_at && Date.now() - Date.parse(row.deepgram_checked_at) < CREDIT_EVERY_MS) return row.deepgram_balance_usd;
  const now = new Date().toISOString();
  let usd: number;
  try {
    usd = Math.round((await deepgramBalance()) * 100) / 100;
  } catch (e) {
    const msg = String((e as Error).message ?? e).slice(0, 300);
    await db("usage_watch?id=eq.1", { method: "PATCH", body: JSON.stringify({ deepgram_checked_at: now, deepgram_error: msg, updated_at: now }) });
    errors.push(msg);
    return null;
  }
  const patch: Record<string, unknown> = { deepgram_balance_usd: usd, deepgram_checked_at: now, deepgram_error: null, updated_at: now };
  const low = usd < Number(row.warn_below_usd);
  if (low && (!row.warned_at || Date.now() - Date.parse(row.warned_at) > WARN_AGAIN_MS)) {
    const level = Number(row.warn_below_usd).toFixed(0);
    const sent = await warnOwners("Deepgram credit is low: $" + usd.toFixed(2), "Below your warning level of $" + level + ". Transcripts stop when it runs out.", errors);
    if (sent > 0) patch.warned_at = now;
  }
  if (!low) patch.warned_at = null; // topped up: warn again next time it gets low
  await db("usage_watch?id=eq.1", { method: "PATCH", body: JSON.stringify(patch) });
  return usd;
}

/** A plain notification on every owner's phone. Returns how many were sent. */
async function warnOwners(title: string, body: string, errors: string[]): Promise<number> {
  const raw = Deno.env.get("FCM_SERVICE_ACCOUNT");
  if (!raw) return 0;
  const owners = await db("app_owners?select=user_id") as { user_id: string }[];
  if (!owners.length) return 0;
  const devices = await db(`push_devices?select=token&user_id=in.(${owners.map((o) => o.user_id).join(",")})`) as { token: string }[];
  if (!devices.length) return 0;
  const sa = JSON.parse(raw) as ServiceAccount;
  const token = await fcmAccessToken(sa);
  let sent = 0;
  for (const d of devices) {
    const res = await fetch(`https://fcm.googleapis.com/v1/projects/${sa.project_id}/messages:send`, {
      method: "POST",
      headers: { Authorization: `Bearer ${token}`, "Content-Type": "application/json" },
      body: JSON.stringify({ message: { token: d.token, data: { type: "owner_alert", title, body }, android: { priority: "high", ttl: "86400s" } } }),
    });
    if (res.ok) sent++;
    else errors.push(`FCM owner alert: HTTP ${res.status} ${(await res.text()).slice(0, 200)}`);
  }
  return sent;
}

// ---------------------------------------------------------------- phase 21 (D4): auto-prepare chosen shows

const LISTEN = "https://api.deepgram.com/v1/listen?model=nova-3&language=en&smart_format=true&diarize_model=latest";

type Segment = { s: number; e: number; t: string; sp: string | null };
type Word = { t: string; s: number; e: number; sp: string | null };

/** Same as the transcribe function's wordsOf: the words of a Deepgram answer, speakers as spk_1, spk_2, ... */
// deno-lint-ignore no-explicit-any
function wordsOf(res: any): { words: Word[]; text: string } {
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

/** Same as the transcribe function's wordsToSegments. */
function wordsToSegments(words: Word[]): Segment[] {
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

type PrepConfig = { auto_prepare_on?: boolean; auto_prepare_hours?: number | string; auto_prepare_owners_only?: boolean; transcribe_on?: boolean; ad_finding_on?: boolean; ai_on?: boolean };
type PrepUsage = { prepared_month: string | null; prepared_ms: number; prepared_count: number };
type EpisodeInfo = { id: string; user_id: string; feed_url: string; audio_url: string; duration_ms: number; chapters_url: string | null; transcript_url: string | null; title: string };

/** This month's first day, "2026-11-01". */
const monthStart = (d = new Date()) => `${d.getUTCFullYear()}-${String(d.getUTCMonth() + 1).padStart(2, "0")}-01`;

/**
 * Prepares as many of this run's new episodes of chosen shows as time and the budget allow (usually one or two:
 * Deepgram takes up to a minute an episode). Returns how many were prepared.
 */
async function autoPrepare(added: Added[], deadline: number, errors: string[]): Promise<number> {
  // Phase 21: only shows switched on for auto-prepare (podcasts.auto_prepare, 016), not every pinned one.
  const wanted = added.filter((a) => a.action !== "skip");
  if (wanted.length === 0) return 0;
  let cfg: PrepConfig | undefined;
  let usage: PrepUsage | undefined;
  try {
    cfg = (await db("app_config?id=eq.1&select=auto_prepare_on,auto_prepare_hours,auto_prepare_owners_only,transcribe_on,ad_finding_on,ai_on") as PrepConfig[])[0];
    usage = (await db("usage_watch?id=eq.1&select=prepared_month,prepared_ms,prepared_count") as PrepUsage[])[0];
  } catch (_) {
    return 0; // 015 not run yet
  }
  if (!cfg?.auto_prepare_on || cfg.transcribe_on === false || !usage) return 0;
  const key = Deno.env.get("DEEPGRAM_API_KEY");
  if (!key) return 0;

  const month = monthStart();
  let usedMs = usage.prepared_month === month ? Number(usage.prepared_ms) || 0 : 0;
  let count = usage.prepared_month === month ? Number(usage.prepared_count) || 0 : 0;
  const budgetMs = Math.max(0, Number(cfg.auto_prepare_hours) || 0) * 3600_000;

  // Shows switched on (016). Before 016 is run nothing is prepared.
  let chosen: Set<string>;
  let chosenTitles: Set<string>; // a quick first filter, so only likely episodes are looked up
  let ownFeeds: Set<string>; // 017: shows whose feed transcript is ignored (Deepgram instead)
  try {
    let rows: { user_id: string; feed_url: string; title: string; own_transcript?: boolean }[];
    try {
      rows = await db("podcasts?select=user_id,feed_url,title,own_transcript&auto_prepare=is.true") as typeof rows;
    } catch (_) {
      rows = await db("podcasts?select=user_id,feed_url,title&auto_prepare=is.true") as typeof rows; // 017 not run yet
    }
    chosen = new Set(rows.map((p) => `${p.user_id}|${p.feed_url}`));
    chosenTitles = new Set(rows.map((p) => `${p.user_id}|${p.title}`));
    ownFeeds = new Set(rows.filter((p) => p.own_transcript).map((p) => `${p.user_id}|${p.feed_url}`));
  } catch (_) {
    return 0;
  }
  if (chosen.size === 0) return 0;

  let people = wanted.filter((a) => chosenTitles.has(`${a.user_id}|${a.podcast_title}`));
  if (cfg.auto_prepare_owners_only !== false) {
    const owners = new Set((await db("app_owners?select=user_id") as { user_id: string }[]).map((o) => o.user_id));
    people = wanted.filter((a) => owners.has(a.user_id));
  }
  // One transcript per episode, shared; each person who chose the show gets the ads (and chapters).
  const byEpisode = new Map<string, Added[]>();
  for (const a of people) byEpisode.set(a.episode_id, [...(byEpisode.get(a.episode_id) ?? []), a]);

  let prepared = 0;
  for (let [episodeId, who] of byEpisode) {
    if (Date.now() > deadline - 60_000) break; // not enough time left for Deepgram
    const ep = (await db(`episodes?select=id,user_id,feed_url,audio_url,duration_ms,chapters_url,transcript_url,title&id=eq.${encodeURIComponent(episodeId)}&user_id=eq.${who[0].user_id}`) as EpisodeInfo[])[0];
    if (!ep) continue;
    // The episode id comes from the feed, so it's the same show for everyone here.
    who = who.filter((a) => chosen.has(`${a.user_id}|${ep.feed_url}`));
    // 017: someone who chose "ignore the feed's transcript" for this show wants Deepgram even with a feed one.
    const own = who.some((a) => ownFeeds.has(`${a.user_id}|${ep.feed_url}`));
    if (ep.transcript_url && !own) continue; // the phone reads feed transcripts itself, for free
    if (who.length === 0) continue;
    const shared = await db(`episode_transcripts?select=source&episode_id=eq.${encodeURIComponent(episodeId)}`) as { source: string }[];
    let segments: Segment[] | null = null;
    if (shared.length === 0 || (own && shared[0].source !== "deepgram")) {
      const lengthMs = Number(ep.duration_ms) || 3600_000; // unknown length: count an hour
      if (usedMs + lengthMs > budgetMs) {
        console.log(`Auto-prepare: monthly budget reached (${Math.round(usedMs / 60_000)} min used), skipping "${ep.title}"`);
        break;
      }
      const res = await fetch(LISTEN, {
        method: "POST",
        headers: { Authorization: `Token ${key}`, "Content-Type": "application/json" },
        body: JSON.stringify({ url: ep.audio_url }),
        signal: AbortSignal.timeout(Math.max(10_000, deadline - Date.now())),
      });
      if (!res.ok) {
        errors.push(`Auto-prepare Deepgram: HTTP ${res.status} ${(await res.text()).slice(0, 200)}`);
        break; // credit or key trouble: try again next run
      }
      const out = await res.json();
      const { words, text } = wordsOf(out);
      const realMs = Math.round((Number(out?.metadata?.duration) || 0) * 1000) || lengthMs;
      segments = wordsToSegments(words);
      if (segments.length === 0 && text.trim()) segments = [{ s: 0, e: realMs, t: text.trim(), sp: null }];
      usedMs += realMs;
      count++;
      await db("usage_watch?id=eq.1", { method: "PATCH", body: JSON.stringify({ prepared_month: month, prepared_ms: usedMs, prepared_count: count, updated_at: new Date().toISOString() }) });
      if (segments.length === 0) continue;
    } else if (own) {
      // Already transcribed with Deepgram (someone pressed Make my own transcript): give each person that copy,
      // so the ads below are found from it and not from a feed copy they may have.
      const rows = await db(`episode_transcripts?select=segments&episode_id=eq.${encodeURIComponent(episodeId)}`) as { segments: Segment[] }[];
      if (Array.isArray(rows[0]?.segments) && rows[0].segments.length) segments = rows[0].segments;
    }
    // Each person gets their own transcript row (their phone syncs it); an existing one is kept, except that
    // with "ignore the feed's transcript" (017) a feed copy someone already has is replaced.
    const now = Date.now();
    if (segments) {
      await db("transcripts?on_conflict=user_id,episode_id", {
        method: "POST",
        headers: { Prefer: `resolution=${own ? "merge" : "ignore"}-duplicates,return=minimal` },
        body: JSON.stringify(who.map((a) => ({ user_id: a.user_id, episode_id: episodeId, source: "deepgram", timed: true, segments, changed_at: now }))),
      });
    }
    // Ads, and chapters when the feed has none, for each person.
    for (const a of who) {
      const kinds: string[] = [];
      if (cfg.ad_finding_on !== false) kinds.push("ads");
      if (cfg.ai_on !== false && !ep.chapters_url) kinds.push("chapters");
      for (const kind of kinds) {
        if (Date.now() > deadline) break;
        const r = await fetch(`${Deno.env.get("SUPABASE_URL")}/functions/v1/ai`, {
          method: "POST",
          headers: { "Content-Type": "application/json", "x-earshot-cron": Deno.env.get("NEW_EPISODES_SECRET") ?? "" },
          body: JSON.stringify({ userId: a.user_id, episodeId, kind, title: a.title, podcast: a.podcast_title }),
        });
        if (!r.ok) errors.push(`Auto-prepare ${kind}: HTTP ${r.status} ${(await r.text()).slice(0, 200)}`);
        else await r.body?.cancel();
      }
    }
    prepared++;
    console.log(`Auto-prepare: "${ep.title}" ready for ${who.length} ${who.length === 1 ? "person" : "people"}`);
  }
  return prepared;
}

/** Titles untitled bookmarks until [deadline] (ms since epoch). Returns how many got a title. */
async function titleBookmarks(deadline: number, errors: string[]): Promise<number> {
  // Phase 16: Serena's kill switch (app_config.ai_on, 010_safe_updates.sql). A failed read changes nothing.
  try {
    const cfg = await db("app_config?id=eq.1&select=ai_on,gemini_model,gemini_fallback_model") as { ai_on?: boolean; gemini_model?: string | null; gemini_fallback_model?: string | null }[];
    if (cfg?.[0]?.ai_on === false) return 0;
    cfgMain = cfg?.[0]?.gemini_model?.trim() ?? "";
    cfgFallback = cfg?.[0]?.gemini_fallback_model?.trim() ?? "";
  } catch (_) {
    // 010 not run yet: carry on
  }
  let todo: TitleTodo[];
  try {
    todo = await db("rpc/bookmark_titles_todo", { method: "POST", body: JSON.stringify({ max_rows: TITLES_PER_RUN }) }) as TitleTodo[];
  } catch (e) {
    // 008_bookmark_titles.sql not run yet: nothing to do.
    if (/bookmark_titles_todo|PGRST202|404/.test((e as Error).message)) return 0;
    throw e;
  }
  let titled = 0;
  for (const t of todo) {
    if (Date.now() > deadline) break;
    const who = { p_user: t.user_id, p_id: t.id };
    if (!t.passage.trim()) {
      await db("rpc/bookmark_title_failed", { method: "POST", body: JSON.stringify(who) });
      continue;
    }
    try {
      const title = await geminiTitle(t);
      const saved = await db("rpc/bookmark_title_set", { method: "POST", body: JSON.stringify({ ...who, p_title: title }) });
      if (saved === true) titled++;
    } catch (e) {
      errors.push(`Bookmark title ${t.id}: ${(e as Error).message}`);
      await db("rpc/bookmark_title_failed", { method: "POST", body: JSON.stringify(who) }).catch(() => null);
    }
  }
  return titled;
}

// ---------------------------------------------------------------- row 33b: friends, topic alerts, people

/** Same as normalizeUrl's feed key on the apps: no scheme, no "www.", no trailing slash, lower case. */
function feedKey(url: string): string {
  return url.trim().toLowerCase().replace(/^[a-z]+:\/\//, "").replace(/^www\./, "").replace(/\/+$/, "");
}

type PushJob = { user_id: string; data: Record<string, string> };

/** Sends each job's data message to every phone of its person. Returns how many were sent. */
async function pushJobs(jobs: PushJob[], errors: string[]): Promise<number> {
  const raw = Deno.env.get("FCM_SERVICE_ACCOUNT");
  if (!raw || jobs.length === 0) return 0;
  const users = [...new Set(jobs.map((j) => j.user_id))];
  const devices = await db(`push_devices?select=user_id,token&user_id=in.(${users.join(",")})`) as { user_id: string; token: string }[];
  if (devices.length === 0) return 0;
  const sa = JSON.parse(raw) as ServiceAccount;
  const token = await fcmAccessToken(sa);
  let sent = 0;
  for (const j of jobs) {
    for (const d of devices.filter((d) => d.user_id === j.user_id)) {
      const res = await fetch(`https://fcm.googleapis.com/v1/projects/${sa.project_id}/messages:send`, {
        method: "POST",
        headers: { Authorization: `Bearer ${token}`, "Content-Type": "application/json" },
        body: JSON.stringify({ message: { token: d.token, data: j.data, android: { priority: "high", ttl: "86400s" } } }),
      });
      if (res.ok) sent++;
      else {
        const body = await res.text();
        if (res.status === 404 || body.includes("UNREGISTERED")) {
          await db(`push_devices?token=eq.${encodeURIComponent(d.token)}`, { method: "DELETE" });
        } else {
          errors.push(`FCM (row 33b): HTTP ${res.status} ${body.slice(0, 200)}`);
        }
      }
    }
  }
  return sent;
}

/** Marks rows pushed and returns only the ones this run claimed (so nothing is pushed twice). */
// deno-lint-ignore no-explicit-any
async function claim(table: string, filter: string): Promise<any[]> {
  return await db(`${table}?${filter}&pushed_at=is.null&select=*`, {
    method: "PATCH",
    headers: { Prefer: "return=representation" },
    body: JSON.stringify({ pushed_at: new Date().toISOString() }),
  }) as any[]; // deno-lint-ignore no-explicit-any
}

/**
 * Pushes what's waiting: sends whose friend-push call didn't happen (older than 2 minutes, newer than a day),
 * new topic alert hits (024; the trigger already left out old episodes and alerts with push off) and new episodes
 * of followed people whose follow has push on. Each part is skipped quietly until its SQL file has been run.
 */
async function pushPending(errors: string[]): Promise<number> {
  const now = Date.now();
  const jobs: PushJob[] = [];
  // Sends (023).
  try {
    const waiting = await db(
      `sends?select=id&recipient_id=not.is.null&pushed_at=is.null&created_at=lt.${new Date(now - 120_000).toISOString()}&created_at=gt.${new Date(now - 86400_000).toISOString()}&limit=50`,
    ) as { id: string }[];
    for (const w of waiting) {
      for (const s of await claim("sends", `id=eq.${w.id}`)) {
        jobs.push({
          user_id: s.recipient_id,
          data: {
            type: "friend_send", send_id: s.id, from: s.sender_name ?? "", episode_id: s.episode_id ?? "", title: s.episode_title ?? "",
            podcast: s.podcast_title ?? "", image: s.image_url ?? "", start_ms: String(s.start_ms ?? 0), note: String(s.note ?? "").slice(0, 300),
          },
        });
      }
    }
  } catch (e) {
    if (!/404|PGRST205|does not exist/.test((e as Error).message)) errors.push(`Sends: ${(e as Error).message}`);
  }
  // Topic alert hits (024).
  try {
    const hits = await claim("topic_hits", `created_at=gt.${new Date(now - 2 * 86400_000).toISOString()}`);
    if (hits.length) {
      const ids = [...new Set(hits.map((h) => `"${h.episode_id}"`))].join(",");
      const eps = await db(`episodes?select=user_id,id,title,feed_url&id=in.(${ids})`) as { user_id: string; id: string; title: string; feed_url: string }[];
      for (const h of hits) {
        const ep = eps.find((e) => e.user_id === h.user_id && e.id === h.episode_id);
        jobs.push({
          user_id: h.user_id,
          data: { type: "topic_alert", hit_id: h.id, query: h.query ?? "", episode_id: h.episode_id, start_ms: String(h.start_ms ?? 0), snippet: String(h.snippet ?? "").slice(0, 300), title: ep?.title ?? "" },
        });
      }
    }
  } catch (e) {
    if (!/404|PGRST205|does not exist/.test((e as Error).message)) errors.push(`Topic alerts: ${(e as Error).message}`);
  }
  // Followed people (024): claim every new one; push only where the follow has push on.
  try {
    const found = await claim("person_episodes", `found_at=gt.${new Date(now - 86400_000).toISOString()}`);
    if (found.length) {
      const follows = await db(`followed_people?select=user_id,name_key&push=is.true&user_id=in.(${[...new Set(found.map((f) => f.user_id))].join(",")})`) as { user_id: string; name_key: string }[];
      const on = new Set(follows.map((f) => `${f.user_id}|${f.name_key}`));
      for (const f of found) {
        if (!on.has(`${f.user_id}|${f.name_key}`)) continue;
        jobs.push({ user_id: f.user_id, data: { type: "person_episode", person: f.person ?? "", episode_id: f.episode_id, title: f.title ?? "", podcast: f.podcast_title ?? "", image: f.image_url ?? "" } });
      }
    }
  } catch (e) {
    if (!/404|PGRST205|does not exist/.test((e as Error).message)) errors.push(`People: ${(e as Error).message}`);
  }
  return await pushJobs(jobs, errors);
}

const PERSON_EVERY_MS = 6 * 3600_000; // each followed name is looked up at most every 6 hours
const PERSON_WINDOW_S = 14 * 86400; // episodes from the last 14 days count as new
const PEOPLE_PER_RUN = 5;

/**
 * Follow a person (024): asks Podcast Index for recent episodes with each followed name (person tags, titles and
 * descriptions), and lists those on shows the follower doesn't follow in their person_episodes. Returns how many
 * rows were added.
 */
async function checkPeople(deadline: number, errors: string[]): Promise<number> {
  let follows: { user_id: string; name_key: string; name: string }[];
  try {
    follows = await db("followed_people?select=user_id,name_key,name") as typeof follows;
  } catch (_) {
    return 0; // 024 not run yet
  }
  if (follows.length === 0) return 0;
  const checks = await db("person_checks?select=name_key,checked_at") as { name_key: string; checked_at: string | null }[];
  const last = new Map(checks.map((c) => [c.name_key, Date.parse(c.checked_at ?? "") || 0]));
  const names = new Map<string, string>();
  for (const f of follows) if (!names.has(f.name_key)) names.set(f.name_key, f.name);
  const due = [...names.entries()]
    .filter(([k]) => Date.now() - (last.get(k) ?? 0) > PERSON_EVERY_MS)
    .sort((a, b) => (last.get(a[0]) ?? 0) - (last.get(b[0]) ?? 0))
    .slice(0, PEOPLE_PER_RUN);
  if (due.length === 0) return 0;
  // Shows each follower already follows: those episodes are in their New Episodes anyway.
  const users = [...new Set(follows.map((f) => f.user_id))];
  const subs = await db(`podcasts?select=user_id,feed_url&subscribed=is.true&user_id=in.(${users.join(",")})`) as { user_id: string; feed_url: string }[];
  const followed = new Set(subs.map((p) => `${p.user_id}|${feedKey(p.feed_url)}`));
  const feedUrls = new Map<number, string>();
  let added = 0;
  for (const [key, name] of due) {
    if (Date.now() > deadline) break;
    try {
      const r = await podcastIndex(`/search/byperson?q=${encodeURIComponent(name)}&max=60&fulltext`);
      // deno-lint-ignore no-explicit-any
      const items: any[] = Array.isArray(r?.items) ? r.items : [];
      const since = Math.floor(Date.now() / 1000) - PERSON_WINDOW_S;
      const people = follows.filter((f) => f.name_key === key);
      const rows = [];
      for (const it of items) {
        const audio = typeof it.enclosureUrl === "string" ? it.enclosureUrl : "";
        if (!audio || (it.datePublished ?? 0) < since) continue;
        let feedUrl = typeof it.feedUrl === "string" ? it.feedUrl : "";
        if (!feedUrl && typeof it.feedId === "number") {
          if (!feedUrls.has(it.feedId)) {
            const f = await podcastIndex(`/podcasts/byfeedid?id=${it.feedId}`).catch(() => null);
            feedUrls.set(it.feedId, typeof f?.feed?.url === "string" ? f.feed.url : "");
          }
          feedUrl = feedUrls.get(it.feedId) ?? "";
        }
        if (!feedUrl) continue;
        const guid = (typeof it.guid === "string" && it.guid.trim()) ? it.guid.trim() : audio;
        const id = await episodeId(feedUrl, guid);
        for (const p of people) {
          if (followed.has(`${p.user_id}|${feedKey(feedUrl)}`)) continue;
          rows.push({
            user_id: p.user_id,
            episode_id: id,
            name_key: key,
            person: name,
            feed_url: feedUrl,
            guid,
            title: it.title ?? "",
            podcast_title: it.feedTitle ?? "",
            description: String(it.description ?? "").replace(/<[^>]*>/g, " ").replace(/\s+/g, " ").trim().slice(0, 600),
            image_url: it.image || it.feedImage || null,
            audio_url: audio,
            mime_type: it.enclosureType || null,
            duration_ms: typeof it.duration === "number" ? it.duration * 1000 : 0,
            pub_date: (it.datePublished ?? 0) * 1000,
          });
        }
      }
      if (rows.length) {
        const inserted = await db("person_episodes?on_conflict=user_id,episode_id&select=episode_id", {
          method: "POST",
          headers: { Prefer: "resolution=ignore-duplicates,return=representation" },
          body: JSON.stringify(rows),
        }) as unknown[];
        added += inserted.length;
      }
      await db("person_checks?on_conflict=name_key", {
        method: "POST",
        headers: { Prefer: "resolution=merge-duplicates,return=minimal" },
        body: JSON.stringify({ name_key: key, checked_at: new Date().toISOString(), last_error: null }),
      });
    } catch (e) {
      errors.push(`Follow "${name}": ${(e as Error).message}`);
      await db("person_checks?on_conflict=name_key", {
        method: "POST",
        headers: { Prefer: "resolution=merge-duplicates,return=minimal" },
        body: JSON.stringify({ name_key: key, checked_at: new Date().toISOString(), last_error: (e as Error).message.slice(0, 300) }),
      }).catch(() => {});
    }
  }
  return added;
}

Deno.serve(async (req: Request) => {
  const expected = Deno.env.get("NEW_EPISODES_SECRET");
  if (!expected || req.headers.get("x-earshot-cron") !== expected) return json({ error: "Not allowed" }, 401);

  const errors: string[] = [];
  const started = Date.now();
  const now = Math.floor(started / 1000);
  let lookedUp = 0;
  let checked = 0;
  let found = 0;
  let added: Added[] = [];
  let feedCount = 0;
  try {
    const feeds = await db("rpc/new_episodes_feeds", { method: "POST", body: "{}" }) as FeedRow[];
    feedCount = feeds.length;

    // 1. Podcast Index ids for feeds we haven't looked up (or that weren't found, once a day).
    for (const f of feeds) {
      const stale = !f.looked_up_at || Date.now() - Date.parse(f.looked_up_at) > 24 * 3600 * 1000;
      if (f.pi_feed_id || !stale) continue;
      if (lookedUp >= 50) break; // spread a big first run over a few checks
      lookedUp++;
      try {
        // Podcast Index answers 400 or 404 for a feed it doesn't have: record it as not found
        // (looked up again after a day) instead of retrying every 15 minutes.
        const r = await podcastIndex(`/podcasts/byfeedurl?url=${encodeURIComponent(f.feed_url)}`)
          .catch((e: Error) => {
            if (/HTTP 40[04]$/.test(e.message)) return null;
            throw e;
          });
        const id = typeof r?.feed?.id === "number" && r.feed.id > 0 ? r.feed.id : null;
        f.pi_feed_id = id;
        await db("feed_checks?on_conflict=feed_url", {
          method: "POST",
          headers: { Prefer: "resolution=merge-duplicates" },
          body: JSON.stringify({ feed_url: f.feed_url, pi_feed_id: id, looked_up_at: new Date().toISOString(), checked_since: f.checked_since || now - FIRST_LOOK_S, last_error: id ? null : "not in Podcast Index" }),
        });
        if (!f.checked_since) f.checked_since = now - FIRST_LOOK_S;
      } catch (e) {
        errors.push(`${f.feed_url}: ${(e as Error).message}`);
      }
    }

    // 2. New episodes, 200 feeds per call, since the oldest "checked since" in the batch.
    const known = feeds.filter((f) => f.pi_feed_id);
    const byPiId = new Map<number, FeedRow[]>();
    for (const f of known) byPiId.set(f.pi_feed_id!, [...(byPiId.get(f.pi_feed_id!) ?? []), f]);
    const ids = [...byPiId.keys()];
    for (let i = 0; i < ids.length; i += BATCH) {
      const batch = ids.slice(i, i + BATCH);
      const since = Math.min(...batch.flatMap((id) => byPiId.get(id)!.map((f) => f.checked_since || now))) - OVERLAP_S;
      const r = await podcastIndex(`/episodes/byfeedid?id=${batch.join(",")}&since=${since}&max=1000&fulltext`);
      // deno-lint-ignore no-explicit-any
      const items: any[] = Array.isArray(r?.items) ? r.items : [];
      checked += batch.length;
      const rows = [];
      // Oldest first, so "play next" rules leave the newest at the top, as on the phone.
      items.sort((a, b) => (a.datePublished ?? 0) - (b.datePublished ?? 0));
      for (const it of items) {
        const audio = typeof it.enclosureUrl === "string" ? it.enclosureUrl : "";
        if (!audio) continue;
        for (const f of byPiId.get(it.feedId) ?? []) {
          if ((it.datePublished ?? 0) < (f.checked_since || now) - OVERLAP_S) continue;
          const guid = (typeof it.guid === "string" && it.guid.trim()) ? it.guid.trim() : audio;
          found++;
          rows.push({
            feed_url: f.feed_url,
            id: await episodeId(f.feed_url, guid),
            guid,
            title: it.title ?? "",
            description: it.description ?? "",
            pub_date: (it.datePublished ?? 0) * 1000,
            audio_url: audio,
            mime_type: it.enclosureType || null,
            duration_ms: typeof it.duration === "number" ? it.duration * 1000 : 0,
            image_url: it.image || it.feedImage || null,
            chapters_url: it.chaptersUrl || null,
            transcript_url: it.transcriptUrl || null,
            transcript_type: null,
            season: typeof it.season === "number" && it.season > 0 ? it.season : null,
            episode_no: typeof it.episode === "number" ? it.episode : null,
          });
        }
      }
      if (rows.length) {
        added = added.concat(await db("rpc/new_episodes_insert", { method: "POST", body: JSON.stringify({ items: rows }) }) as Added[]);
      }
      // Done with these feeds up to now.
      const urls = batch.flatMap((id) => byPiId.get(id)!.map((f) => f.feed_url));
      await db("feed_checks?on_conflict=feed_url", {
        method: "POST",
        headers: { Prefer: "resolution=merge-duplicates" },
        body: JSON.stringify(urls.map((u) => ({ feed_url: u, checked_since: now, last_error: null }))),
      });
    }
  } catch (e) {
    errors.push((e as Error).message);
  }

  let notified = 0;
  try {
    notified = await notify(added, errors);
  } catch (e) {
    errors.push(`Notifications: ${(e as Error).message}`);
  }
  // Phase 21 (D2): the Deepgram credit watch.
  let credit: number | null = null;
  try {
    credit = await creditWatch(errors);
  } catch (e) {
    errors.push(`Credit watch: ${(e as Error).message}`);
  }
  // Phase 21 (D4): auto-prepare new episodes of chosen shows, with time to spare for bookmark titles.
  let prepared = 0;
  try {
    prepared = await autoPrepare(added, started + 95_000, errors);
  } catch (e) {
    errors.push(`Auto-prepare: ${(e as Error).message}`);
  }
  // Row 33b: new episodes of followed people, then every waiting push (sends, topic alerts, people). After
  // auto-prepare, so a transcript it just made can already have alerted.
  let people = 0;
  try {
    people = await checkPeople(started + 97_000, errors);
  } catch (e) {
    errors.push(`Follow a person: ${(e as Error).message}`);
  }
  let pushed33b = 0;
  try {
    pushed33b = await pushPending(errors);
  } catch (e) {
    errors.push(`Row 33b pushes: ${(e as Error).message}`);
  }
  // Phase 14: bookmark titles with the time left (edge functions stop at about 150 s).
  let titled = 0;
  try {
    titled = await titleBookmarks(started + 100_000, errors);
  } catch (e) {
    errors.push(`Bookmark titles: ${(e as Error).message}`);
  }
  const result = { feeds: feedCount, lookedUp, checked, found, added: added.length, notified, credit, prepared, people, pushed33b, titled, errors: errors.slice(0, 20) };
  console.log(JSON.stringify(result));
  return json(result, errors.length && !checked ? 500 : 200);
});
