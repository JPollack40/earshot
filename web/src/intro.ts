import { useEffect, useState } from "react";
import type { AdSpan } from "./ai";
import * as notes from "./notes";
import { INTRO_WINDOW_MS, repeatedIntro, type TimedText } from "./skipSpans";
import * as store from "./store";
import type { EpisodeRow } from "./types";

// Phase 19 (A5): the show's usual intro in an episode, learned by comparing transcripts in this browser (no AI).

/** How many other episodes the intro is learned from (the same as the phone). */
const COMPARE = 12; // enough to hold two more bonus or weekly episodes between the regular ones
const NONE: AdSpan[] = [];
const found = new Map<string, { changedAt: number; spans: AdSpan[] }>();

async function opening(episodeId: string): Promise<TimedText[] | null> {
  const t = await notes.loadTranscript(episodeId).catch(() => null);
  if (!t?.timed || !Array.isArray(t.segments)) return null;
  return t.segments.filter((s) => s.s < INTRO_WINDOW_MS).map((s) => ({ startMs: s.s, endMs: s.e, text: s.t }));
}

async function learn(e: EpisodeRow, saved: ReadonlyMap<string, { timed: boolean; changed_at: number }>): Promise<AdSpan[]> {
  const mine = saved.get(e.id);
  if (!mine?.timed) return NONE;
  const known = found.get(e.id);
  if (known?.changedAt === mine.changed_at) return known.spans;
  const others = [...store.getState().episodes.values()]
    .filter((o) => o.feed_url === e.feed_url && o.id !== e.id && saved.get(o.id)?.timed)
    .sort((a, b) => b.pub_date - a.pub_date)
    .slice(0, COMPARE);
  if (others.length < 2) return NONE; // looked at again when more transcripts have arrived
  const target = await opening(e.id);
  if (!target) return NONE;
  const rest = (await Promise.all(others.map((o) => opening(o.id)))).filter((t): t is TimedText[] => !!t);
  const spans = repeatedIntro(store.getState().podcasts.get(e.feed_url)?.title ?? "", target, rest).map((r) => ({ ...r, label: "Usual intro", type: "intro" as const }));
  found.set(e.id, { changedAt: mine.changed_at, spans });
  return spans;
}

/** The usual intro of [e]; transcripts are only read while the start of the episode is playing. */
export function useIntro(e: EpisodeRow | null, positionMs: number, on: boolean): AdSpan[] {
  const n = notes.useNotes();
  const [state, setState] = useState<{ id: string; spans: AdSpan[] }>({ id: "", spans: NONE });
  const near = on && positionMs < INTRO_WINDOW_MS;
  useEffect(() => {
    if (!e || !near) return;
    let gone = false;
    void learn(e, n.transcripts).then((spans) => !gone && setState({ id: e.id, spans }));
    return () => {
      gone = true;
    };
    // eslint-disable-next-line react-hooks/exhaustive-deps
  }, [e?.id, near, n.transcripts.size]);
  return on && e && state.id === e.id ? state.spans : NONE;
}
