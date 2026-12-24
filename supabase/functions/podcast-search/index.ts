// Earshot: Podcast Index search proxy (Supabase Edge Function "podcast-search").
//
// The phone calls this function; the function signs the request to Podcast Index with the API key and
// secret, so the secret never sits in the app or the repo.
//
// Secrets (Dashboard > Edge Functions > Secrets): PODCASTINDEX_KEY, PODCASTINDEX_SECRET
// Call: GET https://<project-ref>.supabase.co/functions/v1/podcast-search?q=<terms>
//       with header  apikey: <the project's publishable key>
// Returns: { results: [{ title, author, feedUrl, artworkUrl, episodeCount, itunesId }] }
//
// Row 32 (D4): ...&type=episodes finds single episodes instead, through Podcast Index's
// /search/byperson, which (API spec 1.12.1) searches person tags, episode titles, episode descriptions
// and the feed's owner and author. (/search/byterm and /search/bytitle only return feeds.)
// Returns: { episodes: [{ title, feedTitle, feedUrl, feedAuthor, guid, audioUrl, datePublished (unix s),
//            durationSec, artworkUrl, description }] }
// Older apps never send type, so they get exactly what they got before.
// Row 38 (Add by link): GET ...?feedid=<Podcast Index feed id>[&episodeid=<episode id>]
// Returns: { results: [that one feed], episode: { guid, title, enclosureUrl } | null }
// (podcastindex.org/podcast/<feed id> links; API docs: /podcasts/byfeedid and /episodes/byid)
//
// Podcast Index auth (docs: podcastindex-org.github.io/docs-api, "Authentication"):
//   X-Auth-Key, X-Auth-Date (unix seconds), User-Agent, Authorization = sha1(key + secret + date) as lowercase hex.

const API = "https://api.podcastindex.org/api/1.0";

// The web player calls this from the browser, so it needs CORS headers (and an answer to the preflight).
const CORS = {
  "Access-Control-Allow-Origin": "*",
  "Access-Control-Allow-Headers": "apikey, authorization, content-type, x-client-info",
  "Access-Control-Allow-Methods": "GET, OPTIONS",
};

function json(body: unknown, status = 200): Response {
  return new Response(JSON.stringify(body), {
    status,
    headers: { ...CORS, "Content-Type": "application/json; charset=utf-8" },
  });
}

/** True when the request carries one of this project's publishable (or secret) keys. */
function hasProjectKey(req: Request): boolean {
  const sent = req.headers.get("apikey") ?? "";
  if (!sent) return false;
  const known: string[] = [];
  for (const name of ["SUPABASE_PUBLISHABLE_KEYS", "SUPABASE_SECRET_KEYS"]) {
    try {
      known.push(...Object.values(JSON.parse(Deno.env.get(name) ?? "{}") as Record<string, string>));
    } catch (_) {
      // not set or not JSON: ignore
    }
  }
  // Phase 16: the legacy anon / service_role keys are no longer accepted (Supabase retires them in 2027;
  // every Earshot build since 0.9 sends the publishable key).
  return known.includes(sent);
}

async function sha1Hex(text: string): Promise<string> {
  const digest = await crypto.subtle.digest("SHA-1", new TextEncoder().encode(text));
  return Array.from(new Uint8Array(digest)).map((b) => b.toString(16).padStart(2, "0")).join("");
}

Deno.serve(async (req: Request) => {
  if (req.method === "OPTIONS") return new Response("ok", { headers: CORS });
  if (req.method !== "GET") return json({ error: "Use GET" }, 405);
  if (!hasProjectKey(req)) return json({ error: "Missing or unknown apikey" }, 401);

  const params = new URL(req.url).searchParams;
  const q = params.get("q")?.trim() ?? "";
  const feedId = params.get("feedid")?.trim() ?? "";
  const episodeId = params.get("episodeid")?.trim() ?? "";
  if (!q && !feedId) return json({ results: [] });
  if (feedId && !/^\d+$/.test(feedId)) return json({ error: "feedid must be a number" }, 400);
  if (episodeId && !/^\d+$/.test(episodeId)) return json({ error: "episodeid must be a number" }, 400);

  const key = Deno.env.get("PODCASTINDEX_KEY");
  const secret = Deno.env.get("PODCASTINDEX_SECRET");
  if (!key || !secret) return json({ error: "PODCASTINDEX_KEY / PODCASTINDEX_SECRET secrets are not set" }, 500);

  const type = params.get("type") === "episodes" ? "episodes" : "podcasts";

  // deno-lint-ignore no-explicit-any
  async function pi(path: string): Promise<any> {
    const date = Math.floor(Date.now() / 1000).toString();
    const res = await fetch(`${API}${path}`, {
      headers: {
        "User-Agent": "Earshot/0.1",
        "X-Auth-Key": key!,
        "X-Auth-Date": date,
        "Authorization": await sha1Hex(key! + secret! + date),
      },
    });
    if (!res.ok) throw new Error(`Podcast Index returned HTTP ${res.status}`);
    return await res.json();
  }

  if (feedId) {
    // Row 38: one feed by its Podcast Index id (and optionally one episode), for podcastindex.org links.
    try {
      const d = await pi(`/podcasts/byfeedid?id=${feedId}`);
      const f = d?.feed;
      if (!f || typeof f.url !== "string" || !f.url) return json({ results: [], episode: null });
      let episode = null;
      if (episodeId) {
        try {
          const e = (await pi(`/episodes/byid?id=${episodeId}`))?.episode;
          if (e && (e.feedId === undefined || String(e.feedId) === feedId)) {
            episode = { guid: e.guid ?? null, title: e.title ?? null, enclosureUrl: e.enclosureUrl ?? null };
          }
        } catch (_) {
          // the show still opens without the episode
        }
      }
      return json({
        results: [{
          title: f.title ?? "",
          author: f.author || f.ownerName || "",
          feedUrl: f.url,
          artworkUrl: f.artwork || f.image || null,
          episodeCount: typeof f.episodeCount === "number" ? f.episodeCount : null,
          itunesId: typeof f.itunesId === "number" ? f.itunesId : null,
        }],
        episode,
      });
    } catch (e) {
      return json({ error: String((e as Error).message ?? e) }, 502);
    }
  }

  // Row 32 (D4): single episodes, through /search/byperson (see the top of the file).
  if (type === "episodes") {
    // deno-lint-ignore no-explicit-any
    let data: any;
    try {
      data = await pi(`/search/byperson?q=${encodeURIComponent(q)}&max=40`);
    } catch (e) {
      return json({ error: String((e as Error).message ?? e) }, 502);
    }
    // deno-lint-ignore no-explicit-any
    const items: any[] = Array.isArray(data?.items) ? data.items : [];
    const seen = new Set<string>();
    const episodes = [];
    for (const it of items) {
      const feedUrl = typeof it.feedUrl === "string" ? it.feedUrl : "";
      const audioUrl = typeof it.enclosureUrl === "string" ? it.enclosureUrl : "";
      const guid = typeof it.guid === "string" && it.guid ? it.guid : audioUrl;
      if (!feedUrl || !audioUrl) continue;
      const k = `${feedUrl}\n${guid}`;
      if (seen.has(k)) continue;
      seen.add(k);
      episodes.push({
        title: it.title ?? "",
        feedTitle: it.feedTitle ?? "",
        feedUrl,
        feedAuthor: it.feedAuthor ?? "",
        guid,
        audioUrl,
        datePublished: typeof it.datePublished === "number" ? it.datePublished : 0,
        durationSec: typeof it.duration === "number" ? it.duration : null,
        artworkUrl: it.image || it.feedImage || null,
        // Podcast Index cuts descriptions to 100 words unless asked (fulltext); plenty for a snippet.
        description: typeof it.description === "string" ? it.description : "",
      });
    }
    return json({ episodes });
  }

  // deno-lint-ignore no-explicit-any
  let data: any;
  try {
    data = await pi(`/search/byterm?q=${encodeURIComponent(q)}&max=40`);
  } catch (e) {
    return json({ error: String((e as Error).message ?? e) }, 502);
  }
  // deno-lint-ignore no-explicit-any
  const feeds: any[] = Array.isArray(data?.feeds) ? data.feeds : [];
  const seen = new Set<string>();
  const results = [];
  for (const f of feeds) {
    const feedUrl = typeof f.url === "string" ? f.url : "";
    if (!feedUrl || f.dead === 1 || seen.has(feedUrl)) continue;
    seen.add(feedUrl);
    results.push({
      title: f.title ?? "",
      author: f.author || f.ownerName || "",
      feedUrl,
      artworkUrl: f.artwork || f.image || null,
      episodeCount: typeof f.episodeCount === "number" ? f.episodeCount : null,
      itunesId: typeof f.itunesId === "number" ? f.itunesId : null,
    });
  }
  return json({ results });
});
