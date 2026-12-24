import { useSyncExternalStore } from "react";
import type { ReviewKind } from "./stats";
import type { BrowseCard } from "./browse";

// Row 31 (G1): every screen has an address, so Back, Forward and refresh keep your place and a page
// can be bookmarked. Hash addresses (#/podcast/…) because GitHub Pages can't send every path to
// index.html. The browser's own history is the navigation stack.

export type Tab = "queue" | "new" | "latest" | "playlists" | "podcasts";
export const TABS: Tab[] = ["queue", "new", "latest", "playlists", "podcasts"];
export const DEFAULT_TAB: Tab = "podcasts";

export type Route =
  | { name: "library"; tab?: Tab }
  | { name: "podcast"; feedUrl: string }
  | { name: "add" }
  | { name: "transcript"; episodeId: string; focusMs?: number }
  | { name: "bookmarks" }
  | { name: "search" }
  | { name: "playlist"; id: string }
  | { name: "stats" }
  | { name: "statsReview"; kind: ReviewKind; from: number }
  | { name: "browse" }
  /** [items]: a ready-made list (not in the address; kept in the history entry so refresh keeps it). */
  | { name: "browseList"; title: string; category?: string; items?: BrowseCard[] }
  | { name: "browseCategories" }
  | { name: "browseSettings" }
  | { name: "owner" }
  // Rows 30 to 36: screens added the same night; each has an address too.
  | { name: "history" }
  /** [shareId]: an Earshot link being opened (#/friends?share=<id>). */
  | { name: "forYou"; shareId?: string }
  | { name: "account" }
  | { name: "privacy" }
  | { name: "find" };

const REVIEW_KINDS: ReviewKind[] = ["week", "month", "year"];
const enc = encodeURIComponent;

function dec(s: string): string | null {
  try {
    return decodeURIComponent(s);
  } catch {
    return null;
  }
}

/** The address of a screen, starting with "#/". */
export function formatHash(r: Route): string {
  switch (r.name) {
    case "library":
      return `#/${r.tab ?? DEFAULT_TAB}`;
    case "podcast":
      return `#/podcast/${enc(r.feedUrl)}`;
    case "transcript": {
      const base = `#/transcript/${enc(r.episodeId)}`;
      if (r.focusMs == null) return base;
      // Seconds, as in a shared moment link (#/transcript/<id>?t=754); decimals only when needed.
      const t = Math.round(r.focusMs) / 1000;
      return `${base}?t=${t}`;
    }
    case "playlist":
      return `#/playlist/${enc(r.id)}`;
    case "statsReview":
      return `#/stats/review/${r.kind}/${Math.round(r.from)}`;
    case "browseList": {
      const q = new URLSearchParams({ title: r.title });
      if (r.category) q.set("category", r.category);
      return `#/browse/list?${q.toString()}`;
    }
    case "browseCategories":
      return "#/browse/categories";
    case "browseSettings":
      return "#/browse/settings";
    case "forYou":
      return r.shareId ? `#/friends?share=${enc(r.shareId)}` : "#/friends";
    case "add":
    case "bookmarks":
    case "search":
    case "stats":
    case "browse":
    case "owner":
    case "history":
    case "account":
    case "privacy":
    case "find":
      return `#/${r.name}`;
  }
}

/** The screen for an address ("#/…", "/…" or ""); anything unknown opens the library. */
export function parseHash(hash: string): Route {
  let h = hash.startsWith("#") ? hash.slice(1) : hash;
  if (h.startsWith("/")) h = h.slice(1);
  const qAt = h.indexOf("?");
  const path = qAt >= 0 ? h.slice(0, qAt) : h;
  const query = new URLSearchParams(qAt >= 0 ? h.slice(qAt + 1) : "");
  const parts = path.split("/").filter((p) => p !== "");
  const home: Route = { name: "library", tab: DEFAULT_TAB };
  if (parts.length === 0) return home;
  const [first, ...rest] = parts;
  if ((TABS as string[]).includes(first) && rest.length === 0) return { name: "library", tab: first as Tab };
  switch (first) {
    case "podcast": {
      // A feed URL is one encoded segment; tolerate an unencoded one (with "/") pasted by hand.
      const feedUrl = rest.length ? dec(path.slice(path.indexOf("/") + 1)) : null;
      return feedUrl ? { name: "podcast", feedUrl } : home;
    }
    case "transcript": {
      const episodeId = rest.length === 1 ? dec(rest[0]) : null;
      if (!episodeId) return home;
      const t = Number(query.get("t"));
      return query.has("t") && Number.isFinite(t) && t >= 0 ? { name: "transcript", episodeId, focusMs: Math.round(t * 1000) } : { name: "transcript", episodeId };
    }
    case "playlist": {
      const id = rest.length === 1 ? dec(rest[0]) : null;
      return id ? { name: "playlist", id } : home;
    }
    case "stats": {
      if (rest.length === 0) return { name: "stats" };
      const [what, kind, from] = rest;
      const fromN = Number(from);
      if (what === "review" && (REVIEW_KINDS as string[]).includes(kind) && rest.length === 3 && Number.isFinite(fromN)) {
        return { name: "statsReview", kind: kind as ReviewKind, from: fromN };
      }
      return { name: "stats" };
    }
    case "browse": {
      if (rest.length === 0) return { name: "browse" };
      if (rest[0] === "categories") return { name: "browseCategories" };
      if (rest[0] === "settings") return { name: "browseSettings" };
      if (rest[0] === "list") {
        const title = query.get("title");
        const category = query.get("category");
        if (!title) return { name: "browse" };
        return category ? { name: "browseList", title, category } : { name: "browseList", title };
      }
      return { name: "browse" };
    }
    case "friends": {
      if (rest.length) return home;
      const share = query.get("share");
      return share ? { name: "forYou", shareId: share } : { name: "forYou" };
    }
    case "add":
    case "bookmarks":
    case "search":
    case "owner":
    case "history":
    case "account":
    case "privacy":
    case "find":
      return rest.length === 0 ? { name: first } : home;
    default:
      return home;
  }
}

/** Two routes are the same screen (same address). */
export const sameRoute = (a: Route, b: Route) => formatHash(a) === formatHash(b);

// ---------------------------------------------------------------- browser side

/** What each history entry carries: how many in-app steps lie behind it, and data not in the address. */
interface EntryState {
  earshot: true;
  depth: number;
  items?: BrowseCard[];
}

export interface Location {
  route: Route;
  /** In-app pages behind this one in this tab's history (0: Back would leave the app or there's nothing). */
  depth: number;
  /** The last library tab shown, so "home" returns to it. */
  tab: Tab;
}

function entry(): EntryState | null {
  const st = history.state as EntryState | null;
  return st && st.earshot ? st : null;
}

let lastTab: Tab = DEFAULT_TAB;
let loc: Location | null = null;
const listeners = new Set<() => void>();

function read(): Location {
  const route = parseHash(location.hash);
  const st = entry();
  if (route.name === "browseList" && !route.category && st?.items) route.items = st.items;
  if (route.name === "library" && route.tab) lastTab = route.tab;
  return { route, depth: st?.depth ?? 0, tab: lastTab };
}

function refresh() {
  loc = read();
  for (const l of listeners) l();
}

let started = false;
function start() {
  if (started || typeof window === "undefined") return;
  started = true;
  // Mark the entry we arrived on (keeps its depth across refreshes).
  if (!entry()) history.replaceState({ ...(history.state ?? {}), earshot: true, depth: 0 } satisfies EntryState, "");
  window.addEventListener("popstate", refresh);
  window.addEventListener("hashchange", refresh); // an address typed by hand
}

/** Where the app is now; re-renders on Back, Forward and typed addresses. */
export function useLocation(): Location {
  start();
  return useSyncExternalStore(
    (l) => {
      listeners.add(l);
      return () => listeners.delete(l);
    },
    () => (loc ??= read()),
  );
}

/** Opens a screen as a new history entry (or replaces the current one). */
export function navigate(r: Route, opts: { replace?: boolean } = {}) {
  start();
  const cur = loc ?? read();
  if (sameRoute(cur.route, r) && !opts.replace) return;
  const depth = opts.replace ? cur.depth : r.name === "library" ? 0 : cur.depth + 1;
  const st: EntryState = { earshot: true, depth };
  if (r.name === "browseList" && r.items && !r.category) st.items = r.items;
  if (opts.replace) history.replaceState(st, "", formatHash(r));
  else history.pushState(st, "", formatHash(r));
  // pushState fires no event: read the new place directly, keeping the items handed in.
  const next = read();
  if (r.name === "browseList" && r.items) next.route = { ...next.route, items: r.items } as Route;
  loc = next;
  for (const l of listeners) l();
}

/** The in-app Back button: back through history when there is an in-app page behind, else home. */
export function goBack() {
  const cur = loc ?? read();
  if (cur.depth > 0) history.back();
  else navigate({ name: "library", tab: lastTab }, { replace: true });
}

/** The library, on [tab] or the last tab shown. */
export function goHome(tab?: Tab) {
  navigate({ name: "library", tab: tab ?? lastTab });
}
