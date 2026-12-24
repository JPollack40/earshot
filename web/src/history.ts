// Row 34, "Where was I, first steps": the same rules as the phone (android/.../data/history/WhereWasI.kt),
// checked against the same cases (shared/test-vectors/recentlyPlayed.json and trail.json).
//  - D2, Recently played: every episode touched, by day, searchable.
//  - B1, the player's History button: this episode's recent positions, newest first.
// The web player has no jump record (B2 is phone only), so its trail comes from the listening history.

import { supabase } from "./supabase";
import { normalize } from "./playlists";

/** Local midnight (the Stats page's rule; kept here so the player doesn't load the Stats code). */
export function startOfDay(ms: number): number {
  const d = new Date(ms);
  return new Date(d.getFullYear(), d.getMonth(), d.getDate()).getTime();
}

/** One stretch of listening (a row of `listens`: phone, car or web). */
export interface HistoryListen {
  episode_id: string;
  episode_title: string;
  podcast_title: string;
  feed_url: string;
  started_at: number;
  ended_at: number;
  listened_ms: number;
  from_ms: number;
  to_ms: number;
  device: string;
}

export interface PlayedEpisode {
  episodeId: string;
  episodeTitle: string;
  podcastTitle: string;
  feedUrl: string;
  /** When the last stretch that day ended. */
  lastAt: number;
  listenedMs: number;
  /** Where the last stretch that day stopped. */
  lastPositionMs: number;
  furthestMs: number;
  /** Most recent first, each once. */
  devices: string[];
}

export interface HistoryDay {
  dayStart: number;
  episodes: PlayedEpisode[];
}

/** True when every word of the query is in the episode or podcast title (case and curly quotes ignored). */
export function matches(l: HistoryListen, query: string): boolean {
  const terms = normalize(query).split(/\s+/).filter(Boolean);
  if (!terms.length) return true;
  const text = normalize(`${l.episode_title} ${l.podcast_title}`);
  return terms.every((t) => text.includes(t));
}

/** Days, newest first; in each day each episode once, the most recently played first. A stretch counts on the day it started. */
export function groupByDay(listens: HistoryListen[], query = "", dayOf: (ms: number) => number = startOfDay): HistoryDay[] {
  const days = new Map<number, Map<string, HistoryListen[]>>();
  for (const l of listens) {
    if (!matches(l, query)) continue;
    const d = dayOf(l.started_at);
    let eps = days.get(d);
    if (!eps) days.set(d, (eps = new Map()));
    const list = eps.get(l.episode_id);
    if (list) list.push(l);
    else eps.set(l.episode_id, [l]);
  }
  const out: HistoryDay[] = [];
  for (const [dayStart, eps] of days) {
    const episodes: PlayedEpisode[] = [];
    for (const [id, stretches] of eps) {
      const newest = [...stretches].sort((a, b) => b.ended_at - a.ended_at || b.to_ms - a.to_ms);
      const last = newest[0];
      episodes.push({
        episodeId: id,
        episodeTitle: newest.find((s) => s.episode_title.trim())?.episode_title ?? "",
        podcastTitle: newest.find((s) => s.podcast_title.trim())?.podcast_title ?? "",
        feedUrl: newest.find((s) => s.feed_url.trim())?.feed_url ?? "",
        lastAt: last.ended_at,
        listenedMs: stretches.reduce((n, s) => n + s.listened_ms, 0),
        lastPositionMs: last.to_ms,
        furthestMs: Math.max(...stretches.map((s) => s.to_ms)),
        devices: [...new Set(newest.map((s) => s.device))],
      });
    }
    episodes.sort((a, b) => b.lastAt - a.lastAt || (a.episodeId < b.episodeId ? -1 : a.episodeId > b.episodeId ? 1 : 0));
    out.push({ dayStart, episodes });
  }
  return out.sort((a, b) => b.dayStart - a.dayStart);
}

/** Serena's rule for long lists: the newest day and yesterday open, older days collapsed. */
export const openByDefault = (index: number, dayStart: number, yesterdayStart: number) => index === 0 || dayStart >= yesterdayStart;

function clock(ms: number): string {
  const s = Math.floor(Math.max(0, ms) / 1000);
  const h = Math.floor(s / 3600);
  const m = Math.floor((s % 3600) / 60);
  const ss = String(s % 60).padStart(2, "0");
  return h > 0 ? `${h}:${String(m).padStart(2, "0")}:${ss}` : `${m}:${ss}`;
}

/** "Finished", "41 of 62 min", or "to 41:02" when the length isn't known. */
export function howFar(positionMs: number, durationMs: number, played: boolean): string {
  if (played || (durationMs > 0 && positionMs >= durationMs - 60_000)) return "Finished";
  if (durationMs > 0) return `${Math.floor(positionMs / 60_000)} of ${Math.floor((durationMs + 59_999) / 60_000)} min`;
  return `to ${clock(positionMs)}`;
}

export function deviceLabel(device: string): string {
  if (device === "car") return "Car";
  if (device === "web") return "Web";
  if (device === "phone") return "Phone";
  return device.charAt(0).toUpperCase() + device.slice(1);
}

// ---- B1: trail ----

export interface JumpEntry {
  at: number;
  from_ms: number;
  to_ms: number;
  cause: string;
}

export type TrailKind = "STOPPED" | "STARTED" | "LEFT";

export interface TrailPoint {
  at: number;
  positionMs: number;
  kind: TrailKind;
  /** Device for STOPPED / STARTED, the jump cause for LEFT. */
  detail: string;
  toMs?: number;
}

/** Jumps she chose (same list as JumpCause.CHOSEN on the phone). */
const CHOSEN = new Set(["skip", "seek", "chapter", "car", "earbuds", "transcript", "bookmark", "notes", "ai", "history", "back"]);
const KIND_ORDER: Record<TrailKind, number> = { STOPPED: 0, STARTED: 1, LEFT: 2 };
export const SAME_PLACE_MS = 20_000;
const MIN_LEFT_JUMP_MS = 60_000;
const MIN_POSITION_MS = 5_000;

/**
 * This episode's recent positions, newest first: where each stretch stopped and started, and where
 * she jumped away from. Places within 20 s of a newer one, or of the current position, are left out.
 */
export function trail(listens: Pick<HistoryListen, "started_at" | "ended_at" | "from_ms" | "to_ms" | "device">[], jumps: JumpEntry[], currentMs: number | null, limit = 10): TrailPoint[] {
  const all: TrailPoint[] = [];
  for (const l of listens) {
    all.push({ at: l.ended_at, positionMs: l.to_ms, kind: "STOPPED", detail: l.device });
    all.push({ at: l.started_at, positionMs: l.from_ms, kind: "STARTED", detail: l.device });
  }
  for (const j of jumps) {
    if (CHOSEN.has(j.cause) && Math.abs(j.to_ms - j.from_ms) >= MIN_LEFT_JUMP_MS) all.push({ at: j.at, positionMs: j.from_ms, kind: "LEFT", detail: j.cause, toMs: j.to_ms });
  }
  const sorted = all.filter((p) => p.positionMs >= MIN_POSITION_MS).sort((a, b) => b.at - a.at || KIND_ORDER[a.kind] - KIND_ORDER[b.kind]);
  const kept: TrailPoint[] = [];
  for (const p of sorted) {
    if (kept.length >= limit) break;
    if (currentMs != null && Math.abs(p.positionMs - currentMs) < SAME_PLACE_MS) continue;
    if (kept.some((k) => Math.abs(k.positionMs - p.positionMs) < SAME_PLACE_MS)) continue;
    kept.push(p);
  }
  return kept;
}

// ---- Loading ----

const COLUMNS = "episode_id,episode_title,podcast_title,feed_url,started_at,ended_at,listened_ms,from_ms,to_ms,device";

function toListen(r: Record<string, unknown>): HistoryListen {
  return {
    episode_id: String(r.episode_id ?? ""),
    episode_title: String(r.episode_title ?? ""),
    podcast_title: String(r.podcast_title ?? ""),
    feed_url: String(r.feed_url ?? ""),
    started_at: Number(r.started_at),
    ended_at: Number(r.ended_at),
    listened_ms: Number(r.listened_ms),
    from_ms: Number(r.from_ms),
    to_ms: Number(r.to_ms),
    device: String(r.device ?? ""),
  };
}

/** All of this account's listening history, newest first (paged; PostgREST returns 1000 rows at most per call). */
export async function loadHistory(): Promise<HistoryListen[]> {
  const out: HistoryListen[] = [];
  const page = 1000;
  for (let i = 0; i < 200; i++) {
    const { data, error } = await supabase
      .from("listens")
      .select(COLUMNS)
      .order("started_at", { ascending: false })
      .order("id", { ascending: true })
      .range(i * page, i * page + page - 1);
    if (error) throw new Error(error.message);
    const rows = (data ?? []) as Record<string, unknown>[];
    out.push(...rows.map(toListen));
    if (rows.length < page) break;
  }
  return out;
}

/** One episode's latest stretches, for the History button in the player. */
export async function loadEpisodeHistory(episodeId: string): Promise<HistoryListen[]> {
  const { data, error } = await supabase.from("listens").select(COLUMNS).eq("episode_id", episodeId).order("ended_at", { ascending: false }).limit(200);
  if (error) throw new Error(error.message);
  return ((data ?? []) as Record<string, unknown>[]).map(toListen);
}
