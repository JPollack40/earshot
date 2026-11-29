// Row 36: triage and library extras. The same pure rules as the phone (android/.../data/Triage.kt),
// checked against shared/test-vectors/triage.json. TriageEp is what the rules look at for one episode.

import type { EpisodeRow } from "./types";

export interface TriageEp {
  id: string;
  show: string;
  showTitle?: string;
  title?: string;
  pubDate?: number;
  /** The length the feed states. 0 = unknown. */
  durationMs?: number;
  positionMs?: number;
  played?: boolean;
  lastPlayedAt?: number;
  inInbox?: boolean;
  queued?: boolean;
  /** When the user (or sync) last changed it; 0 = never touched. */
  changedAt?: number;
  downloaded?: boolean;
  bookmarked?: boolean;
  starred?: boolean;
  pinned?: boolean;
}

export const DAY_MS = 24 * 60 * 60 * 1000;

/** A synced episode row as the rules see it. */
export function fromRow(e: EpisodeRow, extra: Partial<TriageEp> = {}): TriageEp {
  return {
    id: e.id,
    show: e.feed_url,
    title: e.title,
    pubDate: e.pub_date,
    durationMs: e.duration_ms,
    positionMs: e.position_ms,
    played: e.played,
    lastPlayedAt: e.last_played_at ?? 0,
    inInbox: e.in_inbox,
    queued: e.queue_position != null,
    changedAt: e.changed_at ?? 0,
    starred: !!e.starred,
    ...extra,
  };
}

const n0 = (x: number | undefined) => x ?? 0;

/** Lower case, straight quotes, anything but letters and digits as single spaces. */
export function normalize(s: string): string {
  return s
    .toLowerCase()
    .replace(/[‘’]/g, "'")
    .replace(/[^a-z0-9]+/g, " ")
    .trim();
}

// ------------------------------------------------------------------ D7: date headings, "new since"

export function dateGroup(t: number, todayStart: number): string {
  if (t >= todayStart) return "Today";
  if (t >= todayStart - DAY_MS) return "Yesterday";
  if (t >= todayStart - 6 * DAY_MS) return "This week";
  if (t >= todayStart - 29 * DAY_MS) return "This month";
  return "Older";
}

export type Entry<T extends TriageEp = TriageEp> = { kind: "heading"; label: string } | { kind: "new"; count: number } | { kind: "item"; ep: T };

/** New Episodes, newest first, with date headings and the "new since you last looked" line. */
export function inboxEntries<T extends TriageEp>(items: T[], todayStart: number, lastLooked: number, headings = true): Entry<T>[] {
  const sorted = [...items].sort((a, b) => n0(b.pubDate) - n0(a.pubDate));
  const newCount = lastLooked > 0 ? sorted.filter((e) => n0(e.pubDate) > lastLooked).length : 0;
  const showLine = newCount >= 1 && newCount < sorted.length;
  const out: Entry<T>[] = [];
  let group: string | null = null;
  sorted.forEach((e, i) => {
    if (showLine && i === newCount) out.push({ kind: "new", count: newCount });
    const g = dateGroup(n0(e.pubDate), todayStart);
    if (headings && g !== group) {
      out.push({ kind: "heading", label: g });
      group = g;
    }
    out.push({ kind: "item", ep: e });
  });
  return out;
}

/** Local midnight today. */
export function todayStart(now = Date.now()): number {
  const d = new Date(now);
  d.setHours(0, 0, 0, 0);
  return d.getTime();
}

// ------------------------------------------------------------------ D8

/** After Queue or Archive on [current]: the episode after it in [ids] (the list as it was), else the one before. */
export function advanceTarget(ids: string[], current: string): string | null {
  const i = ids.indexOf(current);
  if (i < 0) return null;
  return ids[i + 1] ?? ids[i - 1] ?? null;
}

// ------------------------------------------------------------------ D9: podcast page filter chips

export type PageFilter = "all" | "unplayed" | "in_progress" | "downloaded" | "bookmarked" | "starred";

export const PAGE_FILTER_LABELS: Record<PageFilter, string> = {
  all: "All",
  unplayed: "Unplayed",
  in_progress: "In progress",
  downloaded: "Downloaded",
  bookmarked: "Bookmarked",
  starred: "Starred",
};

export function hiddenText(f: PageFilter, n: number): string {
  switch (f) {
    case "all":
      return "";
    case "unplayed":
      return `${n} played hidden`;
    case "in_progress":
      return `${n} not in progress hidden`;
    case "downloaded":
      return `${n} not downloaded hidden`;
    case "bookmarked":
      return `${n} without bookmarks hidden`;
    case "starred":
      return `${n} not starred hidden`;
  }
}

function keeps(f: PageFilter, e: TriageEp): boolean {
  switch (f) {
    case "all":
      return true;
    case "unplayed":
      return !e.played;
    case "in_progress":
      return !e.played && n0(e.positionMs) > 0;
    case "downloaded":
      return !!e.downloaded;
    case "bookmarked":
      return !!e.bookmarked;
    case "starred":
      return !!e.starred;
  }
}

export interface Filtered<T> {
  shown: T[];
  hidden: number;
  text: string;
}

export function pageFilter<T extends TriageEp>(items: T[], f: PageFilter): Filtered<T> {
  const shown = items.filter((e) => keeps(f, e));
  const hidden = items.length - shown.length;
  return { shown, hidden, text: hidden > 0 ? hiddenText(f, hidden) : "" };
}

// ------------------------------------------------------------------ D6: New Episodes view options

export const SHORT_MS = 30 * 60_000;

export function inboxFilter<T extends TriageEp>(items: T[], pinned: boolean, short: boolean, downloaded: boolean): Filtered<T> {
  const names = [pinned && "Pinned", short && "Short", downloaded && "Downloaded"].filter(Boolean) as string[];
  if (!names.length) return { shown: items, hidden: 0, text: "" };
  const shown = items.filter(
    (e) => (!pinned || !!e.pinned) && (!short || (n0(e.durationMs) > 0 && n0(e.durationMs) <= SHORT_MS)) && (!downloaded || !!e.downloaded),
  );
  const hidden = items.length - shown.length;
  const by = names.join(" + ");
  return { shown, hidden, text: hidden > 0 ? `${hidden} hidden by ${by}` : `Nothing hidden by ${by}` };
}

export interface ShowGroup<T extends TriageEp> {
  show: string;
  showTitle: string;
  episodes: T[];
}

export function groupByShow<T extends TriageEp>(items: T[]): ShowGroup<T>[] {
  const by = new Map<string, T[]>();
  for (const e of items) {
    const list = by.get(e.show) ?? [];
    list.push(e);
    by.set(e.show, list);
  }
  return [...by.entries()]
    .map(([show, eps]) => {
      const sorted = [...eps].sort((a, b) => n0(b.pubDate) - n0(a.pubDate));
      return { show, showTitle: sorted[0].showTitle ?? "", episodes: sorted };
    })
    .sort((a, b) => n0(b.episodes[0].pubDate) - n0(a.episodes[0].pubDate));
}

// ------------------------------------------------------------------ D12: "Part 2 of 3"

const NUMBER_WORDS = ["one", "two", "three", "four", "five", "six", "seven", "eight", "nine", "ten"];
const ROMAN = ["i", "ii", "iii", "iv", "v", "vi", "vii", "viii", "ix", "x"];
const NUM = "(\\d{1,2}|one|two|three|four|five|six|seven|eight|nine|ten|iii|ii|iv|ix|viii|vii|vi|v|x|i)";
const PART_PATTERNS = [
  new RegExp(`\\bpart\\s*[:#.]?\\s*${NUM}\\b(?:\\s*(?:of|/)\\s*${NUM}\\b)?`),
  /\bpt\.?\s*(\d{1,2})\b(?:\s*(?:of|\/)\s*(\d{1,2})\b)?/,
  /\((\d{1,2})\s*(?:\/|of)\s*(\d{1,2})\)/,
];

function num(s: string | undefined): number | null {
  if (!s) return null;
  if (/^\d+$/.test(s)) return Number(s);
  const w = NUMBER_WORDS.indexOf(s);
  if (w >= 0) return w + 1;
  const r = ROMAN.indexOf(s);
  if (r >= 0) return r + 1;
  return null;
}

export interface Part {
  n: number;
  total: number | null;
  base: string;
}

function partBase(rest: string): string {
  return normalize(rest)
    .split(" ")
    .filter((w) => w && !/^\d+$/.test(w) && w !== "ep" && w !== "episode")
    .join(" ");
}

export function parsePart(title: string): Part | null {
  const lower = title.toLowerCase().replace(/[‘’]/g, "'");
  for (const re of PART_PATTERNS) {
    const m = re.exec(lower);
    if (!m) continue;
    const n = num(m[1]);
    if (n == null) continue;
    const total = num(m[2]);
    if (n < 1 || n > 20) continue;
    if (total != null && (total < n || total > 20)) continue;
    const rest = lower.slice(0, m.index) + lower.slice(m.index + m[0].length);
    return { n, total, base: partBase(rest) };
  }
  return null;
}

export interface PartInfo {
  n: number;
  total: number | null;
  earlierUnplayed: string[];
}

export const partLabel = (p: PartInfo) => (p.total != null ? `Part ${p.n} of ${p.total}` : `Part ${p.n}`);

export function partQueueLabel(numbers: number[]): string | null {
  if (!numbers.length) return null;
  if (numbers.length === 1) return `Queue part ${numbers[0]} first`;
  return `Queue parts ${numbers[0]}–${numbers[numbers.length - 1]} first`;
}

export function partInfo(ep: TriageEp, siblings: TriageEp[]): PartInfo | null {
  const me = parsePart(ep.title ?? "");
  if (!me) return null;
  const same: [TriageEp, Part][] =
    me.base.length < 3
      ? []
      : siblings
          .filter((s) => s.id !== ep.id && s.show === ep.show)
          .map((s) => [s, parsePart(s.title ?? "")] as [TriageEp, Part | null])
          .filter((x): x is [TriageEp, Part] => x[1] != null && x[1].base === me.base);
  const highest = Math.max(me.n, ...same.map((x) => x[1].n));
  const total = me.total ?? (highest > me.n ? highest : null);
  const seen = new Set<number>();
  const earlier = same
    .filter((x) => x[1].n < me.n && !x[0].played)
    .sort((a, b) => a[1].n - b[1].n || n0(a[0].pubDate) - n0(b[0].pubDate))
    .filter((x) => (seen.has(x[1].n) ? false : (seen.add(x[1].n), true)));
  return { n: me.n, total, earlierUnplayed: earlier.map((x) => x[0].id) };
}

/** partInfo for every episode of [items] that names a part, parsing each title once. */
export function partInfos(items: TriageEp[]): Map<string, PartInfo> {
  const groups = new Map<string, TriageEp[]>();
  for (const e of items) {
    const p = parsePart(e.title ?? "");
    if (!p) continue;
    const key = `${e.show}\n${p.base}`;
    const list = groups.get(key) ?? [];
    list.push(e);
    groups.set(key, list);
  }
  const out = new Map<string, PartInfo>();
  for (const g of groups.values()) for (const e of g) {
    const info = partInfo(e, g);
    if (info) out.set(e.id, info);
  }
  return out;
}

export function partNumbers(ids: string[], siblings: TriageEp[]): number[] {
  return ids
    .map((id) => siblings.find((s) => s.id === id))
    .map((s) => (s ? parsePart(s.title ?? "")?.n : undefined))
    .filter((n): n is number => n != null);
}

export function queueEarlierFirst(queue: string[], id: string, earlier: string[]): string[] {
  const rest = queue.filter((q) => !earlier.includes(q));
  const at = rest.indexOf(id);
  if (at >= 0) {
    rest.splice(at, 0, ...earlier);
    return rest;
  }
  return [...rest, ...earlier, id];
}

// ------------------------------------------------------------------ D11: rerun label

const RERUN_WORDS = /\b(rebroadcast|re-broadcast|encore|rerun|re-run|from the archives?|from our archives?|from the vault)\b|\(repeat\)|\[repeat\]/;
const RERUN_WORDS_ALL = new RegExp(RERUN_WORDS.source, "g");

export const rerunWords = (title: string) => RERUN_WORDS.test(title.toLowerCase());
export const rerunBase = (title: string) => normalize(title.toLowerCase().replace(RERUN_WORDS_ALL, " "));
const bigWords = (s: string) => new Set(s.split(" ").filter((w) => w.length >= 3));

export interface Rerun {
  byWords: boolean;
  originalId: string | null;
}

export function rerun(ep: TriageEp, siblings: TriageEp[]): Rerun | null {
  const byWords = rerunWords(ep.title ?? "");
  const base = rerunBase(ep.title ?? "");
  const older = siblings
    .filter((s) => s.id !== ep.id && s.show === ep.show && n0(s.pubDate) <= n0(ep.pubDate) - DAY_MS)
    .sort((a, b) => n0(b.pubDate) - n0(a.pubDate));
  const sameTitle = base.length >= 8 ? older.filter((o) => rerunBase(o.title ?? "") === base) : [];
  // The original is the latest older one without rerun words (else an earlier rerun of it).
  const plain = sameTitle.filter((o) => !rerunWords(o.title ?? ""));
  const recurring = plain.length >= 2 && !byWords;
  let original: TriageEp | undefined = recurring ? undefined : (plain[0] ?? sameTitle[0]);
  const dur = n0(ep.durationMs);
  if (!original && dur > 10 * 60_000) {
    const mine = bigWords(base);
    original = older.find((o) => {
      const od = n0(o.durationMs);
      if (!(od > 10 * 60_000 && Math.abs(od - dur) <= 2_000 && mine.size)) return false;
      const theirs = bigWords(rerunBase(o.title ?? ""));
      if (!theirs.size) return false;
      const common = [...mine].filter((w) => theirs.has(w)).length;
      return common * 2 >= Math.max(mine.size, theirs.size);
    });
  }
  if (!byWords && !original) return null;
  return { byWords, originalId: original?.id ?? null };
}

/** D11's ready-made rule: the words a show's "Skip if the title contains" gets from "Add rerun words". */
export const RERUN_RULE_WORDS = "rebroadcast, encore, rerun, from the archive, from the vault";

export function withRerunWords(current: string | null | undefined): string {
  const have = (current ?? "").split(",").map((w) => w.toLowerCase().replace(/[‘’]/g, "'").replace(/[“”]/g, '"').trim()).filter(Boolean);
  const add = RERUN_RULE_WORDS.split(",").map((w) => w.trim()).filter((w) => !have.includes(w));
  const base = (current ?? "").trim().replace(/,+$/, "");
  return [...(base ? [base] : []), ...add].join(", ");
}

export const playedOriginal = (o: TriageEp | undefined) => !!o && !!o.played && n0(o.lastPlayedAt) > 0;

// ------------------------------------------------------------------ D13: "why it's here"

export const finished = (e: TriageEp) => !!e.played && n0(e.lastPlayedAt) > 0;
export const archivedUnplayed = (e: TriageEp) =>
  !e.played && n0(e.positionMs) === 0 && !e.inInbox && !e.queued && n0(e.changedAt) > n0(e.pubDate) && n0(e.changedAt) > 0;

export function whyHere(ep: TriageEp, siblings: TriageEp[]): string | null {
  const earlier = siblings
    .filter((s) => s.id !== ep.id && s.show === ep.show && n0(s.pubDate) < n0(ep.pubDate))
    .sort((a, b) => n0(b.pubDate) - n0(a.pubDate))
    .slice(0, 10);
  if (earlier.length >= 5) {
    const n = earlier.filter(finished).length;
    if (n * 10 >= earlier.length * 8) return `You finished ${n} of the last ${earlier.length} from this show`;
  }
  // Touched all at once (subscribing uploads the recent episodes) isn't a run of decisions.
  const streak: TriageEp[] = [];
  for (const e of earlier) {
    if (!archivedUnplayed(e)) break;
    streak.push(e);
  }
  const times = streak.map((e) => n0(e.changedAt));
  if (streak.length >= 5 && Math.max(...times) - Math.min(...times) >= DAY_MS) return `You archived the last ${streak.length} unplayed`;
  return null;
}

// ------------------------------------------------------------------ D14: loose ends

export function looseEnds<T extends TriageEp>(items: T[], now: number, letGo: Set<string> = new Set()): T[] {
  return items
    .filter((e) => {
      const d = n0(e.durationMs);
      const at = n0(e.lastPlayedAt);
      return !e.played && !e.queued && d > 0 && n0(e.positionMs) * 4 > d * 3 && at >= 1 && at <= now - 3 * DAY_MS && !letGo.has(e.id);
    })
    .sort((a, b) => n0(a.lastPlayedAt) - n0(b.lastPlayedAt));
}

// ------------------------------------------------------------------ D5: one-shot queue sorts

export type QueueSort = "oldest" | "newest" | "shortest" | "time_left" | "by_show" | "interleave";

export const QUEUE_SORT_LABELS: Record<QueueSort, string> = {
  oldest: "Oldest first",
  newest: "Newest first",
  shortest: "Shortest first",
  time_left: "Least time left first",
  by_show: "By show",
  interleave: "Interleave shows",
};

const left = (e: TriageEp) => (n0(e.durationMs) > 0 ? Math.max(0, n0(e.durationMs) - n0(e.positionMs)) : Number.MAX_SAFE_INTEGER);

// Array.prototype.sort is stable, so ties keep the current order (as Kotlin's sortedBy does).
export function sortQueue(queue: TriageEp[], sort: QueueSort, keepTop = 0): string[] {
  const k = Math.max(0, Math.min(queue.length, keepTop));
  const fixed = queue.slice(0, k);
  const rest = queue.slice(k);
  let sorted: TriageEp[];
  switch (sort) {
    case "oldest":
      sorted = [...rest].sort((a, b) => n0(a.pubDate) - n0(b.pubDate));
      break;
    case "newest":
      sorted = [...rest].sort((a, b) => n0(b.pubDate) - n0(a.pubDate));
      break;
    case "shortest":
      sorted = [...rest].sort((a, b) => Number(n0(a.durationMs) <= 0) - Number(n0(b.durationMs) <= 0) || n0(a.durationMs) - n0(b.durationMs));
      break;
    case "time_left":
      sorted = [...rest].sort((a, b) => (left(a) < left(b) ? -1 : left(a) > left(b) ? 1 : 0));
      break;
    case "by_show":
      sorted = [...rest].sort((a, b) => {
        const ta = (a.showTitle ?? "").toLowerCase();
        const tb = (b.showTitle ?? "").toLowerCase();
        if (ta !== tb) return ta < tb ? -1 : 1;
        if (a.show !== b.show) return a.show < b.show ? -1 : 1;
        return n0(a.pubDate) - n0(b.pubDate);
      });
      break;
    case "interleave":
      sorted = interleave(rest, fixed.length ? fixed[fixed.length - 1].show : null);
      break;
  }
  return [...fixed, ...sorted].map((e) => e.id);
}

function interleave(items: TriageEp[], before: string | null): TriageEp[] {
  const order = [...new Set(items.map((e) => e.show))];
  const queues = new Map(order.map((s) => [s, items.filter((e) => e.show === s)]));
  const out: TriageEp[] = [];
  let last = before;
  while (out.length < items.length) {
    const candidates = order.filter((s) => queues.get(s)!.length);
    let pick: string | null = null;
    for (const s of candidates) {
      if (s === last) continue;
      if (pick == null || queues.get(s)!.length > queues.get(pick)!.length) pick = s;
    }
    pick ??= candidates[0];
    out.push(queues.get(pick)!.shift()!);
    last = pick;
  }
  return out;
}
