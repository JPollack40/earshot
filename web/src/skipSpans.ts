// Phase 19: learned intros (A5), muted topics (A6) and the highlights preview (A7). Plain rules, the same as the
// phone's data/ai/RepeatedIntro.kt, MutedTopics.kt and Highlights.kt; both run shared/test-vectors/repeatedIntro.json,
// mutedTopics.json and highlights.json.

export interface TimedText {
  startMs: number;
  endMs: number;
  text: string;
}
export interface Range {
  startMs: number;
  endMs: number;
}

// ---- A5: the part at the start that a show repeats ----

/** How much of the start of each episode is compared. */
export const INTRO_WINDOW_MS = 300_000;
const RUN = 4; // words in a row that must match
const MIN_OTHERS = 2; // other episodes that must have them
const MIN_WORDS = 20;
const MIN_MS = 10_000;
const MAX_MS = 180_000;
const MIN_SHARE = 0.6;
const GAP_MS = 8_000; // different words in between (a guest's name, the date)
const QUIET_GAP_MS = 20_000; // nothing said in between (theme music)
const EDGE_RUN = 6;

interface Word {
  w: string;
  s: number;
  e: number;
}

export function plainWords(text: string): string[] {
  return text
    .toLowerCase()
    .replace(/['‘’ʼ`]/g, "")
    .replace(/[^\p{L}\p{N}]+/gu, " ")
    .split(" ")
    .filter((w) => w);
}

/** The words of the first INTRO_WINDOW_MS, each with its share of its line's time. */
function timedWords(segments: TimedText[]): Word[] {
  const out: Word[] = [];
  for (const seg of segments) {
    if (seg.startMs >= INTRO_WINDOW_MS) continue;
    const list = plainWords(seg.text);
    const len = Math.max(seg.endMs - seg.startMs, 0);
    list.forEach((w, i) => out.push({ w, s: seg.startMs + Math.floor((len * i) / list.length), e: seg.startMs + Math.floor((len * (i + 1)) / list.length) }));
  }
  return out;
}

/**
 * The stretches near the start of [segments] whose words also open at least two of [others] (the same show's other
 * episodes): the stock intro, a repeated promo. Empty with fewer than two others to compare.
 */
export function repeatedIntro(segments: TimedText[], others: TimedText[][]): Range[] {
  const words = timedWords(segments);
  if (words.length < MIN_WORDS || others.length < MIN_OTHERS) return [];
  const runAt = (list: string[], i: number) => list.slice(i, i + RUN).join(" ");
  const seenIn = new Map<string, number>();
  for (const other of others) {
    const list = timedWords(other).map((x) => x.w);
    const runs = new Set<string>();
    for (let i = 0; i + RUN <= list.length; i++) runs.add(runAt(list, i));
    for (const r of runs) seenIn.set(r, (seenIn.get(r) ?? 0) + 1);
  }
  const mine = words.map((x) => x.w);
  const marked = new Array<boolean>(words.length).fill(false);
  for (let i = 0; i + RUN <= mine.length; i++) {
    if ((seenIn.get(runAt(mine, i)) ?? 0) >= MIN_OTHERS) marked.fill(true, i, i + RUN);
  }
  // Runs of repeated words, joined over short gaps.
  const runs: [number, number][] = [];
  for (let i = 0; i < words.length; i++) {
    if (!marked[i]) continue;
    if (i > 0 && marked[i - 1]) runs[runs.length - 1][1] = i;
    else runs.push([i, i]);
  }
  const groups: [number, number][][] = [];
  for (const r of runs) {
    const last = groups[groups.length - 1]?.at(-1);
    if (last && words[r[0]].s - words[last[1]].e <= (r[0] === last[1] + 1 ? QUIET_GAP_MS : GAP_MS)) groups[groups.length - 1].push(r);
    else groups.push([r]);
  }
  const out: Range[] = [];
  for (const g of groups) {
    // A few common words matching at either edge aren't part of the intro.
    const short = (r: [number, number]) => r[1] - r[0] + 1 < EDGE_RUN;
    while (g.length > 1 && short(g[0])) g.shift();
    while (g.length > 1 && short(g[g.length - 1])) g.pop();
    const from = g[0][0];
    const to = g[g.length - 1][1];
    const count = g.reduce((n, r) => n + r[1] - r[0] + 1, 0);
    const startMs = words[from].s;
    const endMs = words[to].e;
    if (count < MIN_WORDS || count / (to - from + 1) < MIN_SHARE) continue;
    if (endMs - startMs < MIN_MS || endMs - startMs > MAX_MS) continue;
    out.push({ startMs, endMs });
  }
  return out;
}

// ---- A6: muted topics ----

export const MAX_TOPICS = 10;
export const MAX_TOPIC_CHARS = 60;

/** The topic list as typed (one per line or comma-separated): trimmed, each once whatever its case. */
export function parseTopics(text: string): string[] {
  const out: string[] = [];
  for (const raw of text.split(/[,\n]/)) {
    const t = raw.replace(/\s+/g, " ").trim().slice(0, MAX_TOPIC_CHARS).trim();
    if (t && !out.some((o) => o.toLowerCase() === t.toLowerCase())) out.push(t);
  }
  return out.slice(0, MAX_TOPICS);
}

export const sameTopic = (a: string, b: string) => a.trim().toLowerCase() === b.trim().toLowerCase();

/** The topics in [muted] this episode hasn't been checked for ([asked] is what it was checked for). */
export function unchecked(muted: string[], asked: string[]): string[] {
  return muted.filter((m) => !asked.some((a) => sameTopic(a, m)));
}

// ---- A7: the highlights preview ----

/** A seek can land a little early, so a range counts from this much before its start. */
const EARLY_MS = 1_000;

/** Where to jump from [pos]: null = keep playing, a time = the next highlight, "done" = all have played. */
export function highlightStep(ranges: Range[], pos: number): number | "done" | null {
  for (const r of ranges) {
    if (pos < r.startMs - EARLY_MS) return r.startMs;
    if (pos < r.endMs) return null;
  }
  return "done";
}

/** Which highlight (from 0) plays at [pos]; the next one when between two. */
export function highlightIndex(ranges: Range[], pos: number): number {
  const i = ranges.findIndex((r) => pos < r.endMs);
  return i < 0 ? ranges.length - 1 : i;
}
