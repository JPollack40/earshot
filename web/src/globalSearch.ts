// Row 32 (D3): the matching and ranking rules of the one search field, for its local sections (podcasts,
// episodes, transcripts, bookmarks, settings). The phone has the same rules in
// android/.../data/GlobalSearch.kt; both are checked against shared/test-vectors/globalSearch.json.
//
// Words can be in any order and in any of an item's fields; "quoted phrases" must appear as written.
// Case is ignored, and curly quotes match straight ones. A match in the title ranks above a match only in
// the other fields; within the title, exact beats starts-with, which beats word starts, which beats anywhere.
import { feedKey, searchTerms } from "./util";

/** Window events: open the Theme menu, open the keyboard shortcuts list (Settings results use them). */
export const OPEN_APPEARANCE = "earshot:open-appearance";
export const OPEN_SHORTCUTS = "earshot:open-shortcuts";

/** Results shown in each section before "Show all N". */
export const PREVIEW = 3;
/** How many recent searches are kept. */
export const RECENT_MAX = 8;

export const EXACT = 100;
export const TITLE_PREFIX = 80;
export const TITLE_WORDS = 60;
export const TITLE_ALL = 40;
export const TITLE_SOME = 30;
export const OTHER_ONLY = 20;

/** Lower case, straight quotes, single spaces. */
export function fold(s: string): string {
  return s.toLowerCase().replace(/[‘’]/g, "'").replace(/[“”]/g, '"').replace(/\s+/g, " ").trim();
}

/** The words and "quoted phrases" of a query. */
export function terms(query: string): string[] {
  return searchTerms(fold(query));
}

const letterOrDigit = /[\p{L}\p{N}]/u;

/** True when `term` appears in `text` at the start of a word. */
export function startsWord(text: string, term: string): boolean {
  for (let i = text.indexOf(term); i >= 0; i = text.indexOf(term, i + 1)) {
    if (i === 0 || !letterOrDigit.test(text[i - 1])) return true;
  }
  return false;
}

/** How well an item matches: 0 when some word isn't in its title or other text, else a rank above. */
export function rank(title: string, other: string, query: string): number {
  const ts = terms(query);
  if (!ts.length) return 0;
  const t = fold(title);
  const o = fold(other);
  if (!ts.every((x) => t.includes(x) || o.includes(x))) return 0;
  const q = ts.join(" ");
  if (t === q) return EXACT;
  if (t.startsWith(q)) return TITLE_PREFIX;
  if (ts.every((x) => startsWord(t, x))) return TITLE_WORDS;
  if (ts.every((x) => t.includes(x))) return TITLE_ALL;
  if (ts.some((x) => t.includes(x))) return TITLE_SOME;
  return OTHER_ONLY;
}

/** The items that match, best first; equal ranks keep the order they came in. */
export function ranked<T>(items: T[], query: string, title: (x: T) => string, other: (x: T) => string): T[] {
  return items
    .map((x) => ({ x, r: rank(title(x), other(x), query) }))
    .filter((m) => m.r > 0)
    .sort((a, b) => b.r - a.r)
    .map((m) => m.x);
}

/** How many of a section's results show: PREVIEW until "Show all" is pressed. */
export function shown(count: number, expanded: boolean): number {
  return expanded ? count : Math.min(count, PREVIEW);
}

/** The "Show all N" link's text, or null when everything already shows. */
export function showAllLabel(count: number, expanded: boolean): string | null {
  return !expanded && count > PREVIEW ? `Show all ${count}` : null;
}

/** The recent-searches list after searching for `query`: newest first, no repeats (any case), at most RECENT_MAX. */
export function addRecent(recent: string[], query: string): string[] {
  const q = query.trim().replace(/\s+/g, " ");
  if (!q) return recent;
  return [q, ...recent.filter((r) => r.toLowerCase() !== q.toLowerCase())].slice(0, RECENT_MAX);
}

/** D4: directory episodes worth showing: not from shows she follows, and each episode once. */
export function directoryEpisodes<T>(results: T[], followedFeeds: string[], feedUrlOf: (x: T) => string, keyOf: (x: T) => string): T[] {
  const followed = new Set(followedFeeds.map(feedKey));
  const seen = new Set<string>();
  return results.filter((r) => {
    const feed = feedKey(feedUrlOf(r));
    const k = `${feed}\n${keyOf(r)}`;
    if (followed.has(feed) || seen.has(k)) return false;
    seen.add(k);
    return true;
  });
}

// ------------------------------------------------------------------ recent searches (this browser)

const RECENT_KEY = "earshot.recentSearches";

export function loadRecent(): string[] {
  try {
    const raw = JSON.parse(localStorage.getItem(RECENT_KEY) ?? "[]");
    return Array.isArray(raw) ? raw.filter((x): x is string => typeof x === "string").slice(0, RECENT_MAX) : [];
  } catch {
    return [];
  }
}

export function saveRecent(list: string[]) {
  try {
    if (list.length) localStorage.setItem(RECENT_KEY, JSON.stringify(list));
    else localStorage.removeItem(RECENT_KEY);
  } catch {
    // private window or storage blocked: recent searches just aren't kept
  }
}
