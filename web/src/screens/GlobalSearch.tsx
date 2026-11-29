// Row 32 (D3/D4): one search field for everything: her podcasts, episodes (titles and show notes),
// transcripts, bookmarks, settings, and the directory (shows, and single episodes of shows she doesn't
// follow). Each section shows a few results and "Show all N". Before typing: the last 8 searches, with
// Clear. The separate searches (Search transcripts, Add podcast) stay where they were.
import { useEffect, useMemo, useRef, useState, useSyncExternalStore } from "react";
import { SUPABASE_KEY, SUPABASE_URL } from "../config";
import { fetchFeed, type ParsedFeed } from "../feed";
import * as store from "../store";
import * as notes from "../notes";
import { normalize } from "../transcript";
import type { EpisodeRow } from "../types";
import { formatClock, formatDate, formatDuration, plainText, snippet } from "../util";
import { addRecent, directoryEpisodes, fold, loadRecent, ranked, saveRecent, showAllLabel, shown, terms as termsOf, PREVIEW, OPEN_APPEARANCE, OPEN_SHORTCUTS } from "../globalSearch";
import { Art, EpisodeItem, EpisodeSheet, type Nav } from "./common";
import { openWhatsNew } from "./WhatsNew";
import { Glyph, Icon } from "./Icons";

// ------------------------------------------------------------------ shared query (header field ↔ page)

let query = "";
let recent: string[] = loadRecent();
const listeners = new Set<() => void>();
const emit = () => listeners.forEach((l) => l());
const subscribe = (l: () => void) => {
  listeners.add(l);
  return () => listeners.delete(l);
};
// useSyncExternalStore needs the same object until something changes.
let current = { query, recent };
function snapshot() {
  if (current.query !== query || current.recent !== recent) current = { query, recent };
  return current;
}

export function setQuery(q: string) {
  query = q;
  emit();
}

/** Keeps the current query among the recent searches (on Enter or opening a result). */
export function keepRecent() {
  const next = addRecent(recent, query);
  if (next !== recent) {
    recent = next;
    saveRecent(next);
    emit();
  }
}

function clearRecent() {
  recent = [];
  saveRecent([]);
  emit();
}

const useSearch = () => useSyncExternalStore(subscribe, snapshot);

// ------------------------------------------------------------------ header field

/** The search field in the header. Typing or focusing it opens the search page. */
export function GlobalSearchField({ nav, onPage }: { nav: Nav; onPage: boolean }) {
  const { query: q } = useSearch();
  const go = () => {
    if (!onPage) nav.open({ name: "find" });
  };
  return (
    <input
      className="search global-search"
      type="search"
      placeholder="Search everything"
      aria-label="Search everything"
      value={q}
      onFocus={go}
      onChange={(ev) => {
        setQuery(ev.target.value);
        go();
      }}
    />
  );
}

// ------------------------------------------------------------------ settings (a static list)

interface SettingEntry {
  label: string;
  keywords: string;
  where: string;
  go: (nav: Nav) => void;
}

const openAppearance = (nav: Nav) => {
  nav.home();
  window.setTimeout(() => window.dispatchEvent(new CustomEvent(OPEN_APPEARANCE, { detail: { handled: false } })), 0);
};

export const WEB_SETTINGS: SettingEntry[] = [
  { label: "Theme", keywords: "glow classic look dark appearance", where: "Theme menu", go: openAppearance },
  { label: "Row size", keywords: "compact comfortable density", where: "Theme menu", go: openAppearance },
  { label: "Speed", keywords: "playback rate faster slower", where: "Player bar", go: (n) => n.home() },
  { label: "Smart Speed", keywords: "silence shorten", where: "Player bar", go: (n) => n.home() },
  { label: "Voice Boost", keywords: "loudness volume quiet voices", where: "Player bar", go: (n) => n.home() },
  { label: "Skip back and forward", keywords: "rewind seconds skip lengths", where: "Player bar", go: (n) => n.home() },
  { label: "Found ads", keywords: "skip ad button ai", where: "Player bar › AI", go: (n) => n.home() },
  { label: "Tidy up New Episodes", keywords: "archive keep latest days automation", where: "New Episodes", go: (n) => n.showTab("new") },
  { label: "Smart playlists", keywords: "playlist filters", where: "Playlists", go: (n) => n.showTab("playlists") },
  { label: "Browse settings", keywords: "hidden shows not interested categories", where: "Browse › Settings", go: (n) => n.open({ name: "browseSettings" }) },
  { label: "Add podcast or import OPML", keywords: "subscribe feed url opml", where: "Add podcast", go: (n) => n.open({ name: "add" }) },
  { label: "Search transcripts", keywords: "transcript", where: "Search transcripts", go: (n) => n.open({ name: "search" }) },
  { label: "Bookmarks", keywords: "export markdown", where: "Bookmarks", go: (n) => n.open({ name: "bookmarks" }) },
  { label: "Listening stats", keywords: "stats year review history", where: "Stats", go: (n) => n.open({ name: "stats" }) },
  { label: "Recently played", keywords: "history where was i", where: "Recently played", go: (n) => n.open({ name: "history" }) },
  { label: "Friends and alerts", keywords: "send friend share topic alerts follow person", where: "Friends and alerts", go: (n) => n.open({ name: "forYou" }) },
  { label: "Account", keywords: "password export opml csv delete account", where: "Account", go: (n) => n.open({ name: "account" }) },
  { label: "What Earshot stores about you", keywords: "privacy data", where: "Privacy", go: (n) => n.open({ name: "privacy" }) },
  { label: "Counts as finished", keywords: "finished credits outro played", where: "Player bar", go: (n) => n.home() },
  { label: "Keyboard shortcuts", keywords: "keys hotkeys", where: "Press ?", go: () => window.dispatchEvent(new Event(OPEN_SHORTCUTS)) },
  { label: "What's new", keywords: "release notes version", where: "Theme menu", go: () => openWhatsNew() },
];

// ------------------------------------------------------------------ episode index (plain show notes)

const notesCache = new Map<string, { raw: string; text: string }>();
function notesText(e: EpisodeRow): string {
  const hit = notesCache.get(e.id);
  if (hit && hit.raw === e.description) return hit.text;
  const text = e.description ? plainText(e.description) : "";
  notesCache.set(e.id, { raw: e.description, text });
  return text;
}

// ------------------------------------------------------------------ directory (D4)

interface DirShow {
  title: string;
  author: string;
  feedUrl: string;
  artworkUrl: string | null;
  episodeCount: number | null;
}

interface DirEpisode {
  title: string;
  feedTitle: string;
  feedUrl: string;
  guid: string;
  audioUrl: string;
  datePublished: number;
  durationSec: number | null;
  artworkUrl: string | null;
}

interface DirResults {
  query: string;
  loading: boolean;
  shows: DirShow[];
  episodes: DirEpisode[];
  note: string | null;
  error: string | null;
}

async function callSearch(q: string, type?: "episodes"): Promise<Record<string, unknown>> {
  const res = await fetch(`${SUPABASE_URL}/functions/v1/podcast-search?q=${encodeURIComponent(q)}${type ? `&type=${type}` : ""}`, { headers: { apikey: SUPABASE_KEY } });
  if (!res.ok) throw new Error(`HTTP ${res.status}`);
  return (await res.json()) as Record<string, unknown>;
}

// Coming back from a result keeps the directory results.
let lastDir: DirResults | null = null;

// ------------------------------------------------------------------ page

export function GlobalSearchPage({ nav }: { nav: Nav }) {
  const { query: q, recent: rec } = useSearch();
  const s = store.useStore();
  const n = notes.useNotes();
  const input = useRef<HTMLInputElement>(null);
  const [expanded, setExpanded] = useState<Record<string, boolean>>({});
  const [debounced, setDebounced] = useState(q);
  const [hits, setHits] = useState<{ q: string; list: notes.SearchHit[]; error: string | null }>({ q: "", list: [], error: null });
  const [dir, setDir] = useState<DirResults | null>(lastDir && lastDir.query === q.trim() ? lastDir : null);
  const [sheet, setSheet] = useState<{ e: EpisodeRow; feed: ParsedFeed } | null>(null);
  const [opening, setOpening] = useState<string | null>(null);

  // Typing continues in this field (the header field hands over here), with the caret at the end.
  useEffect(() => {
    const el = input.current;
    if (!el) return;
    el.focus();
    el.setSelectionRange(el.value.length, el.value.length);
  }, []);

  useEffect(() => {
    setExpanded({});
    const t = window.setTimeout(() => setDebounced(q), 200);
    return () => window.clearTimeout(t);
  }, [q]);

  const terms = termsOf(debounced);
  const termsKey = terms.join("\u0000");

  // Transcripts are searched on the server (as on the Search transcripts page).
  useEffect(() => {
    if (!terms.length) {
      setHits({ q: "", list: [], error: null });
      return;
    }
    let cancelled = false;
    notes
      .searchTranscripts(normalize(debounced))
      .then((list) => !cancelled && setHits({ q: debounced, list: list.slice(0, 30), error: null }))
      .catch((e) => !cancelled && setHits({ q: debounced, list: [], error: e instanceof Error ? e.message : String(e) }));
    return () => {
      cancelled = true;
    };
  }, [termsKey]);

  const local = useMemo(() => {
    if (!terms.length) return null;
    const podcasts = ranked(store.library(s), debounced, (p) => p.title, (p) => p.author);
    const followed = new Set(store.library(s).map((p) => p.feed_url));
    const candidates = [...s.episodes.values()]
      .filter((e) => followed.has(e.feed_url) || e.queue_position != null)
      .sort((a, b) => b.pub_date - a.pub_date);
    const episodes = ranked(candidates, debounced, (e) => e.title, notesText);
    const bookmarks = ranked(
      notes.bookmarks(n),
      debounced,
      (b) => b.title || b.episode_title,
      (b) => [b.note, b.episode_title, b.podcast_title].join(" \n "),
    );
    const settings = ranked(WEB_SETTINGS, debounced, (x) => x.label, (x) => `${x.keywords} ${x.where}`);
    return { podcasts, episodes, bookmarks, settings };
  }, [termsKey, s.version, n.version]);

  const open = (f: () => void) => () => {
    keepRecent();
    f();
  };

  const searchDirectory = async () => {
    const term = q.trim();
    if (!term) return;
    keepRecent();
    const base: DirResults = { query: term, loading: true, shows: [], episodes: [], note: null, error: null };
    setDir(base);
    const [shows, eps] = await Promise.allSettled([callSearch(term), callSearch(term, "episodes")]);
    const followed = store.library().map((p) => p.feed_url);
    const noteParts: string[] = [];
    let episodes: DirEpisode[] = [];
    if (eps.status === "fulfilled") {
      if (Array.isArray(eps.value.episodes)) episodes = directoryEpisodes(eps.value.episodes as DirEpisode[], followed, (x) => x.feedUrl, (x) => x.guid);
      else noteParts.push("Single episodes show once the updated podcast-search function is deployed.");
    } else noteParts.push(`Episode search failed: ${eps.reason instanceof Error ? eps.reason.message : eps.reason}`);
    const next: DirResults = {
      query: term,
      loading: false,
      shows: shows.status === "fulfilled" && Array.isArray(shows.value.results) ? (shows.value.results as DirShow[]) : [],
      episodes,
      note: noteParts.join(" ") || null,
      error: shows.status === "rejected" ? `Directory search failed: ${shows.reason instanceof Error ? shows.reason.message : shows.reason}` : null,
    };
    lastDir = next;
    setDir((d) => (d && d.query === term ? next : d));
  };

  // D4: an episode of a show she doesn't follow opens its sheet, read from the show's feed (nothing is subscribed).
  const openDirEpisode = async (x: DirEpisode) => {
    keepRecent();
    setOpening(x.audioUrl);
    try {
      const feed = await fetchFeed(x.feedUrl);
      const e = feed.episodes.find((f) => f.guid === x.guid) ?? feed.episodes.find((f) => f.audio_url === x.audioUrl) ?? feed.episodes.find((f) => fold(f.title) === fold(x.title));
      if (e) setSheet({ e: s.episodes.get(e.id) ?? e, feed });
      else nav.open({ name: "podcast", feedUrl: x.feedUrl });
    } catch {
      nav.open({ name: "podcast", feedUrl: x.feedUrl });
    } finally {
      setOpening(null);
    }
  };

  const section = <T,>(name: string, items: T[], row: (x: T, i: number) => React.ReactNode) => {
    if (!items.length) return null;
    const ex = !!expanded[name];
    const label = showAllLabel(items.length, ex);
    return (
      <div className="gs-section" key={name}>
        <div className="gs-head">
          {name} · {items.length}
        </div>
        {items.slice(0, shown(items.length, ex)).map(row)}
        {(label || (ex && items.length > PREVIEW)) && (
          <button className="text gs-more" onClick={() => setExpanded({ ...expanded, [name]: !ex })}>
            {label ?? "Show fewer"}
          </button>
        )}
      </div>
    );
  };

  const titleOf = (feedUrl: string) => s.podcasts.get(feedUrl)?.title;
  const busy = q !== debounced;
  const nothingLocal = local && !local.podcasts.length && !local.episodes.length && !local.bookmarks.length && !local.settings.length && hits.q === debounced && !hits.list.length;

  return (
    <>
      <header className="bar">
        <button className="icon" title="Back" onClick={nav.back}>
          <Glyph name="arrowLeft" text="←" />
        </button>
        <form
          className="grow gs-form"
          onSubmit={(ev) => {
            ev.preventDefault();
            keepRecent();
          }}
        >
          <input
            ref={input}
            className="search grow"
            type="search"
            placeholder="Search everything"
            aria-label="Search everything"
            value={q}
            onChange={(ev) => setQuery(ev.target.value)}
            onKeyDown={(ev) => ev.key === "Escape" && setQuery("")}
          />
        </form>
        {q && (
          <button className="icon" title="Clear" onClick={() => setQuery("")}>
            <Glyph name="close" text="✕" />
          </button>
        )}
      </header>

      {!q.trim() ? (
        <section className="gs">
          <div className="gs-head gs-recent-head">
            <span className="grow">Recent searches</span>
            {rec.length > 0 && (
              <button className="text" onClick={clearRecent}>
                Clear
              </button>
            )}
          </div>
          {!rec.length && <div className="pad muted small">Search your podcasts, episodes and show notes, transcripts, bookmarks and settings, or the podcast directory.</div>}
          {rec.map((r) => (
            <button key={r} className="gs-recent" onClick={() => setQuery(r)}>
              <span className="muted">↺</span> {r}
            </button>
          ))}
        </section>
      ) : (
        <section className="gs">
          {(busy || (terms.length > 0 && hits.q !== debounced)) && <div className="subbar small muted">Searching…</div>}
          {nothingLocal && !busy && <div className="subbar small muted">Nothing in your library matches "{q.trim()}". Try the directory below.</div>}
          {hits.error && <div className="subbar small error">Transcripts: {hits.error}</div>}
          {local && (
            <>
              {section("Podcasts", local.podcasts, (p) => (
                <div className="row" key={p.feed_url}>
                  <Art url={p.image_url} size={36} />
                  <button className="row-main" onClick={open(() => nav.open({ name: "podcast", feedUrl: p.feed_url }))}>
                    <div className="title">{p.title}</div>
                    <div className="meta">{[p.author, p.pinned ? "Pinned" : ""].filter(Boolean).join(" · ")}</div>
                  </button>
                </div>
              ))}
              {section("Episodes", local.episodes, (e) => {
                const inTitle = terms.every((t) => fold(e.title).includes(t));
                return (
                  <div key={e.id} onClickCapture={() => keepRecent()}>
                    <EpisodeItem e={e} podcastTitle={titleOf(e.feed_url)} art={s.podcasts.get(e.feed_url)?.image_url} snippet={inTitle ? null : snippet(notesText(e), terms)} />
                  </div>
                );
              })}
            </>
          )}
          {hits.q === debounced &&
            section("Transcripts", hits.list, (h) => {
              const e = s.episodes.get(h.episodeId);
              const b = e ? undefined : notes.bookmarks(n).find((x) => x.episode_id === h.episodeId);
              const title = e?.title ?? b?.episode_title ?? "Episode";
              const pod = e ? titleOf(e.feed_url) : b?.podcast_title;
              return (
                <div key={h.episodeId}>
                  <div className="row">
                    <Art url={e?.image_url ?? (e ? s.podcasts.get(e.feed_url)?.image_url : b?.image_url)} size={36} />
                    <button className="row-main" onClick={open(() => nav.open({ name: "transcript", episodeId: h.episodeId }))}>
                      <div className="title">{title}</div>
                      <div className="meta">{pod}</div>
                    </button>
                  </div>
                  {h.matches.slice(0, 2).map((m, i) => (
                    <button key={`${m.s}-${i}`} className="s-hit" onClick={open(() => nav.open({ name: "transcript", episodeId: h.episodeId, focusMs: m.s }))}>
                      <span className="time">{formatClock(m.s)}</span>
                      <span className="gs-clip">{m.t}</span>
                    </button>
                  ))}
                </div>
              );
            })}
          {local && (
            <>
              {section("Bookmarks", local.bookmarks, (b) => {
                const title = b.title || b.episode_title;
                return (
                  <div className="row" key={b.id}>
                    <Art url={b.image_url} size={36} />
                    <button className="row-main" onClick={open(() => nav.open({ name: "transcript", episodeId: b.episode_id, focusMs: b.position_ms }))}>
                      <div className="title">{title}</div>
                      <div className="meta">{[formatClock(b.position_ms), b.title ? b.episode_title : b.podcast_title].filter(Boolean).join(" · ")}</div>
                      {b.note && <div className="meta snippet">{b.note}</div>}
                    </button>
                  </div>
                );
              })}
              {section("Settings", local.settings, (x) => (
                <div className="row" key={x.label}>
                  <span className="gs-icon" aria-hidden="true">
                    <Icon name="theme" size={18} />
                  </span>
                  <button className="row-main" onClick={open(() => x.go(nav))}>
                    <div className="title">{x.label}</div>
                    <div className="meta">{x.where}</div>
                  </button>
                </div>
              ))}
            </>
          )}

          {terms.length > 0 && (
            <button className="gs-dir" disabled={dir?.loading} onClick={() => void searchDirectory()}>
              <Icon name="browse" size={18} />
              <span>{dir?.loading ? "Searching the directory…" : `Search the directory for "${q.trim()}"`}</span>
            </button>
          )}
          {dir && !dir.loading && dir.query === q.trim() && (
            <>
              {dir.error && <div className="subbar small error">{dir.error}</div>}
              {dir.note && <div className="subbar small muted">{dir.note}</div>}
              {!dir.error && !dir.shows.length && !dir.episodes.length && <div className="subbar small muted">Nothing found in the directory.</div>}
              {section("Shows in the directory", dir.shows, (x) => {
                const sub = store.findPodcast(x.feedUrl, s)?.subscribed;
                return (
                  <div className="row" key={x.feedUrl}>
                    <Art url={x.artworkUrl} size={36} />
                    <button className="row-main" onClick={() => nav.open({ name: "podcast", feedUrl: x.feedUrl })}>
                      <div className="title">{x.title}</div>
                      <div className="meta">{[x.author, x.episodeCount != null ? `${x.episodeCount} episodes` : ""].filter(Boolean).join(" · ")}</div>
                    </button>
                    {sub ? (
                      <span className="check" title="Subscribed">
                        ✓
                      </span>
                    ) : null}
                  </div>
                );
              })}
              {section("Episodes of other shows", dir.episodes, (x) => (
                <div className="row" key={`${x.feedUrl}\n${x.guid}`}>
                  <Art url={x.artworkUrl} size={36} />
                  <button className="row-main" disabled={opening === x.audioUrl} onClick={() => void openDirEpisode(x)}>
                    <div className="title">{x.title}</div>
                    <div className="meta">
                      {[x.feedTitle, x.datePublished ? formatDate(x.datePublished * 1000) : "", x.durationSec ? formatDuration(x.durationSec * 1000) : "", opening === x.audioUrl ? "Opening…" : ""]
                        .filter(Boolean)
                        .join(" · ")}
                    </div>
                  </button>
                </div>
              ))}
            </>
          )}
        </section>
      )}
      {sheet && <EpisodeSheet e={store.getState().episodes.get(sheet.e.id) ?? sheet.e} podcastTitle={sheet.feed.title} feed={sheet.feed} onClose={() => setSheet(null)} />}
    </>
  );
}
