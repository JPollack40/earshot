import { useEffect, useSyncExternalStore } from "react";
import type { Chapter } from "./feed";
import { sameTopic } from "./skipSpans";
import { callFunction, supabase } from "./supabase";

// Phase 11: chapters, summaries and ad spans made from an episode's transcript by the "ai" edge
// function (Gemini). Results live in public.episode_ai (006_ai.sql), shared with the phone. Rows are
// fetched per episode when it's shown, and kept for the session.

export type AiKind = "chapters" | "summary" | "ads" | "mentions" | "topics" | "highlights";
/** Something talked about in the episode; type is "book", "film", "person", "place", "podcast" or "other". */
export interface Mention {
  atMs: number;
  name: string;
  type: string;
  note: string;
}
export interface AdSpan {
  startMs: number;
  endMs: number;
  label: string;
  /** Phase 19: "ad" (the default), the show's usual "intro" or a muted "topic". Only ads can be skipped automatically. */
  type?: "ad" | "intro" | "topic";
}
export interface SummaryPoint {
  atMs: number;
  text: string;
}
export interface EpisodeAi {
  chapters?: Chapter[];
  summary?: { text: string; points: SummaryPoint[]; model: string };
  ads?: AdSpan[];
  mentions?: Mention[];
  /** Phase 19 (A6): the topics the episode was checked for, and where they come up. */
  topics?: { asked: string[]; spans: AdSpan[] };
  /** Phase 19 (A7): the passages of the highlights preview. */
  highlights?: AdSpan[];
}
interface AiState {
  byEpisode: Map<string, EpisodeAi>;
  /** "episodeId|kind" being made right now. */
  running: Set<string>;
  /** Last error per "episodeId|kind". */
  errors: Map<string, string>;
  version: number;
}

const EMPTY: EpisodeAi = {};
let state: AiState = { byEpisode: new Map(), running: new Set(), errors: new Map(), version: 0 };
const listeners = new Set<() => void>();
const fetched = new Set<string>();

function emit() {
  state = { ...state, version: state.version + 1 };
  for (const l of listeners) l();
}

export function useAiState(): AiState {
  return useSyncExternalStore(
    (l) => {
      listeners.add(l);
      return () => listeners.delete(l);
    },
    () => state,
  );
}

/** An ad section that runs to the end of the episode (same as the phone's AdSkip.TO_END). */
export const AD_TO_END = Number.MAX_SAFE_INTEGER / 4;
const AD_CHAPTER = /^\s*(ad|ads|ad break|advert|advertisement|commercial|sponsor|sponsored|sponsors)\b/i;

/**
 * Phase 14: ads from generated chapters ("Ad break", "Sponsor: …"), for episodes where Find ads hasn't
 * run. Each runs to the next chapter, the last one to the end. Same rule as the phone's AdSkip.fromChapters.
 */
export function adsFromChapters(chapters: Chapter[]): AdSpan[] {
  const sorted = [...chapters].sort((a, b) => a.startMs - b.startMs);
  const out: AdSpan[] = [];
  sorted.forEach((c, i) => {
    if (!AD_CHAPTER.test(c.title)) return;
    const end = sorted[i + 1]?.startMs ?? AD_TO_END;
    if (end > c.startMs) out.push({ startMs: c.startMs, endMs: end, label: c.title.trim() });
  });
  return out;
}

// The same object for the same results, so React effects that depend on it don't rerun.
const withChapterAds = new WeakMap<EpisodeAi, EpisodeAi>();

/** What has been made for this episode (fetched from the server the first time it's asked for). */
export function useEpisodeAi(episodeId: string | null | undefined): EpisodeAi {
  const s = useAiState();
  useEffect(() => {
    if (episodeId) void load(episodeId);
  }, [episodeId]);
  const e = (episodeId && s.byEpisode.get(episodeId)) || EMPTY;
  // Phase 14: without Find ads, the ad breaks in generated chapters count as found ads.
  if (e.ads || !e.chapters) return e;
  let out = withChapterAds.get(e);
  if (!out) {
    out = { ...e, ads: adsFromChapters(e.chapters) };
    withChapterAds.set(e, out);
  }
  return out;
}

// eslint-disable-next-line @typescript-eslint/no-explicit-any
function spansOf(list: any, noLabel: string): AdSpan[] {
  // eslint-disable-next-line @typescript-eslint/no-explicit-any
  return (Array.isArray(list) ? list : []).map((a: any) => ({ startMs: Number(a.start) || 0, endMs: Number(a.end) || 0, label: String(a.label || noLabel) }))
    .filter((a: AdSpan) => a.endMs > a.startMs)
    .sort((a: AdSpan, b: AdSpan) => a.startMs - b.startMs);
}

// Loose parsing of the stored shapes (times in ms).
// eslint-disable-next-line @typescript-eslint/no-explicit-any
function apply(episodeId: string, kind: string, data: any, model: string) {
  const cur = { ...(state.byEpisode.get(episodeId) ?? {}) };
  if (kind === "chapters") {
    // eslint-disable-next-line @typescript-eslint/no-explicit-any
    cur.chapters = (Array.isArray(data?.chapters) ? data.chapters : []).map((c: any) => ({ startMs: Number(c.start) || 0, title: String(c.title ?? ""), generated: true }))
      .filter((c: Chapter) => c.title)
      .sort((a: Chapter, b: Chapter) => a.startMs - b.startMs);
  } else if (kind === "summary") {
    cur.summary = {
      text: String(data?.summary ?? ""),
      // eslint-disable-next-line @typescript-eslint/no-explicit-any
      points: (Array.isArray(data?.points) ? data.points : []).map((p: any) => ({ atMs: Number(p.at) || 0, text: String(p.text ?? "") })).filter((p: SummaryPoint) => p.text),
      model,
    };
  } else if (kind === "mentions") {
    // eslint-disable-next-line @typescript-eslint/no-explicit-any
    cur.mentions = (Array.isArray(data?.mentions) ? data.mentions : [])
      // eslint-disable-next-line @typescript-eslint/no-explicit-any
      .map((m: any) => ({ atMs: Number(m.at) || 0, name: String(m.name ?? ""), type: String(m.type || "other"), note: String(m.note ?? "") }))
      .filter((m: Mention) => m.name)
      .sort((a: Mention, b: Mention) => a.atMs - b.atMs);
  } else if (kind === "ads") {
    cur.ads = spansOf(data?.ads, "Ad");
  } else if (kind === "topics") {
    cur.topics = {
      asked: (Array.isArray(data?.asked) ? data.asked : []).map(String),
      spans: spansOf(data?.topics, "").map((t) => ({ ...t, type: "topic" as const })),
    };
  } else if (kind === "highlights") {
    cur.highlights = spansOf(data?.highlights, "");
  }
  state.byEpisode.set(episodeId, cur);
}

async function load(episodeId: string) {
  if (fetched.has(episodeId)) return;
  fetched.add(episodeId);
  const { data, error } = await supabase.from("episode_ai").select("kind,data,model").eq("episode_id", episodeId);
  if (error) return; // table not there yet (006_ai.sql), or offline: nothing to show
  for (const r of (data ?? []) as { kind: string; data: unknown; model: string }[]) apply(episodeId, r.kind, r.data, r.model ?? "");
  emit();
}

/** Asks the server to make [kind] from the episode's transcript. Errors are kept in state.errors. [topics]: for "topics". */
export async function generate(e: { id: string; title: string }, podcastTitle: string, kind: AiKind, topics?: string[]): Promise<EpisodeAi | undefined> {
  const key = `${e.id}|${kind}`;
  if (state.running.has(key)) return undefined;
  state.running.add(key);
  state.errors.delete(key);
  emit();
  try {
    const { data, error } = await supabase.functions.invoke("ai", { body: { episodeId: e.id, kind, title: e.title, podcast: podcastTitle, ...(topics ? { topics } : {}) } });
    if (error) {
      let msg = error.message;
      const ctx = (error as { context?: Response }).context;
      if (ctx && typeof ctx.json === "function") {
        try {
          msg = ((await ctx.json()) as { error?: string }).error ?? msg;
        } catch {
          // Keep the general message.
        }
      }
      throw new Error(msg);
    }
    const res = data as { data: unknown; model?: string };
    apply(e.id, kind, res.data, res.model ?? "");
    return state.byEpisode.get(e.id);
  } catch (err) {
    state.errors.set(key, err instanceof Error ? err.message : String(err));
  } finally {
    state.running.delete(key);
    emit();
  }
  return undefined;
}

/**
 * Own-transcript feature: after a Deepgram transcript replaces an older one (usually the feed's, which
 * can leave out the ads and has timings from before ads were inserted), makes the ads again, and the
 * chapters and summary too when they had been made from the old transcript.
 */
export async function remakeAfterNewTranscript(e: { id: string; title: string }, podcastTitle: string, mutedTopics: string[] = []) {
  const { data, error } = await supabase.from("episode_ai").select("kind").eq("episode_id", e.id);
  const had = new Set(error ? [] : ((data ?? []) as { kind: string }[]).map((r) => r.kind));
  const kinds: AiKind[] = ["ads"];
  if (had.has("chapters")) kinds.push("chapters");
  if (had.has("summary")) kinds.push("summary");
  if (had.has("mentions")) kinds.push("mentions");
  if (had.has("highlights")) kinds.push("highlights");
  for (const kind of kinds) await generate(e, podcastTitle, kind);
  if (had.has("topics") && mutedTopics.length) await generate(e, podcastTitle, "topics", mutedTopics);
}

/** Same rule as the phone's AdSkip.current: an ad "plays" from its start to 1.5 s before its end. */
export function currentAd(ads: AdSpan[] | undefined, pos: number): AdSpan | null {
  return ads?.find((a) => pos >= a.startMs && pos < a.endMs - 1500) ?? null;
}

/** Phase 19: what each kind's button says. */
export const skipAction = (a: AdSpan) => (a.type === "intro" ? "Skip intro" : a.type === "topic" ? "Skip topic" : "Skip ad");

/**
 * Same rule as the phone's AdSkip.withButtons: everything with a Skip button, start order. An intro mostly covered by
 * a found ad is left out; topics count only while they are still on the muted list.
 */
export function spansWithButtons(ads: AdSpan[], intro: AdSpan[], topics: AdSpan[], muted: string[]): AdSpan[] {
  const own = intro.filter((i) => ads.reduce((n, a) => n + Math.max(0, Math.min(i.endMs, a.endMs) - Math.max(i.startMs, a.startMs)), 0) * 2 < i.endMs - i.startMs);
  return [...ads, ...own, ...topics.filter((t) => muted.some((m) => sameTopic(m, t.label)))].sort((a, b) => a.startMs - b.startMs);
}

/** Same rule as the phone's AdSkip.skipTarget: back-to-back ads (gap under 5 s) go together. */
export function adSkipTarget(ads: AdSpan[], pos: number, alreadySkipped: Set<number>): number | null {
  let ad = currentAd(ads, pos);
  if (!ad || alreadySkipped.has(ad.startMs)) return null;
  let end = ad.endMs;
  for (;;) {
    const next = ads.find((a) => a.startMs > ad!.startMs && a.startMs <= end + 5000 && a.endMs > end);
    if (!next) break;
    ad = next;
    end = next.endMs;
  }
  return end;
}

export const AD_SKIP_LABELS: Record<string, string> = { auto: "Skip automatically", button: "Show a Skip ad button", off: "Off" };

/** Phase 13: an answer to a typed question, from the transcript, with supporting quotes. Not saved. */
export interface EpisodeAnswer {
  question: string;
  answer: string;
  quotes: AnswerQuote[];
}

/**
 * Row 27 (A12): a supporting quote. found: the "ai" function found its words in the transcript near its time
 * (shown with a tick), or didn't (greyed, "not found in the transcript"); undefined from a function deployed
 * before row 27 (shown as before).
 */
export interface AnswerQuote extends SummaryPoint {
  found?: boolean;
}

/** Reads the function's quotes, keeping its found flag when it sent one. */
export function answerQuotes(raw: { at?: unknown; text?: unknown; found?: unknown }[] | undefined): AnswerQuote[] {
  return (raw ?? [])
    .map((q) => ({ atMs: Number(q.at) || 0, text: String(q.text ?? "").trim(), ...(typeof q.found === "boolean" ? { found: q.found } : {}) }))
    .filter((q) => q.text);
}

export async function askEpisode(e: { id: string; title: string }, podcastTitle: string, question: string): Promise<EpisodeAnswer> {
  const res = await callFunction<{ data?: { answer?: string; quotes?: { at: number; text: string; found?: boolean }[] } }>("ai", {
    episodeId: e.id,
    kind: "ask",
    question,
    title: e.title,
    podcast: podcastTitle,
  });
  return {
    question,
    answer: (res.data?.answer ?? "").trim(),
    quotes: answerQuotes(res.data?.quotes),
  };
}
