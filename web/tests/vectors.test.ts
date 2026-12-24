// Phase 15: the web player's copies of rules the phone also has, checked against the same cases as
// android/.../SharedVectorsTest.kt (shared/test-vectors/), so the two can't drift apart.
import { readFileSync } from "node:fs";
import { describe, expect, test } from "vitest";
import type { EpisodeRow, PodcastRow } from "../src/types";
import { feedKey } from "../src/util";
import { pickRange } from "../src/markRange";
import * as spelling from "../src/spelling";
import { countsAsFinished, effectiveThreshold } from "../src/finish";
import { filtersOf, normalize, select, words, type PlaylistRow } from "../src/playlists";
import { groupByDay, howFar, openByDefault, trail, type HistoryListen } from "../src/history";
import { snoozeChoices, snoozeUntil } from "../src/snooze";
import { highlightIndex, highlightStep, parseTopics, repeatedIntro, unchecked } from "../src/skipSpans";
import { afterPull, newCursor, pullFrom } from "../src/syncCursor";
import { addRecent, directoryEpisodes, rank, ranked, showAllLabel, shown } from "../src/globalSearch";

// eslint-disable-next-line @typescript-eslint/no-explicit-any
const vectors = (name: string): any => JSON.parse(readFileSync(new URL(`../../shared/test-vectors/${name}`, import.meta.url), "utf8"));

function episode(o: Partial<EpisodeRow> & { id: string }): EpisodeRow {
  return {
    feed_url: "", guid: o.id, title: o.id, description: "", pub_date: 0, audio_url: `https://example.com/${o.id}.mp3`, mime_type: null,
    duration_ms: 0, image_url: null, chapters_url: null, transcript_url: null, transcript_type: null, position_ms: 0, played: false,
    last_played_at: 0, in_inbox: false, queue_position: null, changed_at: 0, ...o,
  };
}

describe("shared test vectors", () => {
  test("feedKey", () => {
    for (const c of vectors("feedKey.json").cases) {
      expect(feedKey(c.a) === feedKey(c.b), `${c.a} vs ${c.b}`).toBe(c.same);
    }
  });

  test("repeated intro (phase 19, A5)", () => {
    const lines = (l: { s: number; e: number; t: string }[]) => l.map((x) => ({ startMs: x.s, endMs: x.e, text: x.t }));
    for (const c of vectors("repeatedIntro.json").cases) {
      expect(repeatedIntro(c.show, lines(c.episode), c.others.map(lines)).map((r) => [r.startMs, r.endMs]), c.name).toEqual(c.spans);
    }
  });

  test("muted topics (phase 19, A6)", () => {
    const v = vectors("mutedTopics.json");
    for (const c of v.parse) expect(parseTopics(c.in)).toEqual(c.out);
    for (const c of v.unchecked) expect(unchecked(c.muted, c.asked)).toEqual(c.out);
  });

  test("highlights preview (phase 19, A7)", () => {
    const v = vectors("highlights.json");
    const ranges = v.ranges.map(([startMs, endMs]: number[]) => ({ startMs, endMs }));
    for (const c of v.cases) {
      const to = highlightStep(ranges, c.at);
      expect(to === "done" ? -1 : to, c.name).toBe(c.to);
      expect(highlightIndex(ranges, c.at), c.name).toBe(c.index);
    }
  });

  test("keywords", () => {
    const v = vectors("keywords.json");
    for (const c of v.normalize) expect(normalize(c.in)).toBe(c.out);
    for (const c of v.words) expect(words(c.in)).toEqual(c.out);
  });

  test("markRange", () => {
    const v = vectors("markRange.json");
    const all: EpisodeRow[] = v.episodes.map((o: { id: string; podcast: string; pub: number; played?: boolean; queue?: number }) =>
      episode({ id: o.id, feed_url: o.podcast, pub_date: o.pub, played: !!o.played, queue_position: o.queue ?? null }));
    for (const c of v.cases) {
      const anchor = all.find((e) => e.id === c.anchor)!;
      const r = pickRange(all, anchor, c.direction, c.loaded);
      expect(r.rows.map((e) => e.id), `${c.anchor} ${c.direction}`).toEqual(c.ids);
      expect(r.skipped, `${c.anchor} ${c.direction}`).toBe(c.skipped);
    }
  });

  test("smart playlists", () => {
    const v = vectors("playlists.json");
    const podcasts = new Map<string, PodcastRow>();
    for (const url of v.subscribed as string[]) podcasts.set(url, { feed_url: url, subscribed: true } as PodcastRow);
    const all: EpisodeRow[] = v.episodes.map((o: { id: string; feed: string; title: string; pub: number; durationMs: number; positionMs: number; played?: boolean; starred?: boolean }) =>
      episode({ id: o.id, feed_url: o.feed, title: o.title, pub_date: o.pub, duration_ms: o.durationMs, position_ms: o.positionMs, played: !!o.played, starred: !!o.starred }));
    for (const c of v.cases) {
      const f = filtersOf({ filters: c.filters } as PlaylistRow);
      expect(select(f, all, podcasts, v.now).map((e) => e.id), c.name).toEqual(c.ids);
    }
  });

  // Row 34 (D2 and B1).
  test("recently played", () => {
    const v = vectors("recentlyPlayed.json");
    const utcDay = (ms: number) => Math.floor(ms / 86_400_000) * 86_400_000;
    // eslint-disable-next-line @typescript-eslint/no-explicit-any
    const listens: HistoryListen[] = v.listens.map((o: any) => ({
      episode_id: o.episode, episode_title: o.title, podcast_title: o.podcast, feed_url: o.feed, started_at: o.started, ended_at: o.ended,
      listened_ms: o.listened, from_ms: o.from, to_ms: o.to, device: o.device,
    }));
    for (const c of v.cases) {
      const got = groupByDay(listens, c.query, utcDay).map((d) => ({
        day: d.dayStart,
        episodes: d.episodes.map((e) => ({ id: e.episodeId, last: e.lastAt, position: e.lastPositionMs, furthest: e.furthestMs, listened: e.listenedMs, devices: e.devices })),
      }));
      expect(got, `query "${c.query}"`).toEqual(c.days);
    }
    for (const c of v.howFar) expect(howFar(c.position, c.duration, c.played)).toBe(c.out);
    for (const c of v.open) expect(openByDefault(c.index, c.day, c.yesterday)).toBe(c.out);
  });

  test("trail", () => {
    const v = vectors("trail.json");
    // eslint-disable-next-line @typescript-eslint/no-explicit-any
    const listens = v.listens.map((o: any) => ({ started_at: o.started, ended_at: o.ended, from_ms: o.from, to_ms: o.to, device: o.device }));
    // eslint-disable-next-line @typescript-eslint/no-explicit-any
    const jumps = v.jumps.map((o: any) => ({ at: o.at, from_ms: o.from, to_ms: o.to, cause: o.cause }));
    for (const c of v.cases) {
      expect(trail(listens, jumps, c.current, c.limit).map((p) => [p.kind, p.positionMs]), c.name).toEqual(c.out);
    }
  });

  test("spelling", () => {
    const v = vectors("spelling.json");
    for (const c of v.cleanWord) expect(spelling.cleanWord(c.in), c.in).toBe(c.out);
    for (const c of v.count) expect(spelling.count(c.text, c.from), `${c.from} in ${c.text}`).toBe(c.n);
    for (const c of v.apply) expect(spelling.apply(c.text, c.fixes), c.name).toEqual(c.pieces);
    for (const c of v.suggest) expect(spelling.suggest(c.title, c.author, c.people), c.title).toEqual(c.out);
    for (const c of v.keyterms) expect(spelling.keyterms(c.terms, c.fixes, c.people)).toEqual(c.out);
  });

  test("snooze", () => {
    for (const c of vectors("snooze.json").choices) expect(snoozeChoices(c.weekday).map((x) => [x.label, x.days]), `weekday ${c.weekday}`).toEqual(c.out);
    const until = new Date(snoozeUntil(new Date(2026, 11, 31, 23, 50), 1));
    expect([until.getFullYear(), until.getMonth(), until.getDate(), until.getHours()]).toEqual([2027, 0, 1, 6]);
  });

  test("finishThreshold", () => {
    const v = vectors("finishThreshold.json");
    for (const c of v.cases) expect(countsAsFinished(c.positionMs, c.durationMs, c.thresholdMs), c.name).toBe(c.finished);
    for (const c of v.effective) expect(effectiveThreshold(c.app, c.show)).toBe(c.out);
  });

  test("pullCursor (row 27)", () => {
    let c = newCursor();
    for (const [i, st] of vectors("pullCursor.json").steps.entries()) {
      if (st.op === "from") {
        expect(pullFrom(c), `step ${i}`).toBe(st.expect);
      } else {
        c = afterPull(c, st.at, st.highest, st.complete);
        expect(c, `step ${i}`).toEqual({ floor: st.floor, top: st.top, checkpoints: st.checkpoints });
      }
    }
  });

  test("globalSearch", () => {
    const v = vectors("globalSearch.json");
    for (const c of v.rank) expect(rank(c.title, c.other, c.query), `${c.title} / ${c.query}`).toBe(c.rank);
    type Item = { id: string; title: string; other: string };
    for (const c of v.ranked) {
      expect(ranked<Item>(c.items, c.query, (x) => x.title, (x) => x.other).map((x) => x.id), c.query).toEqual(c.out);
    }
    for (const c of v.sections) {
      expect(shown(c.count, c.expanded)).toBe(c.shown);
      expect(showAllLabel(c.count, c.expanded)).toBe(c.label);
    }
    for (const c of v.recent) expect(addRecent(c.before, c.add), c.add).toEqual(c.after);
    type Hit = { feedUrl: string; key: string };
    for (const c of v.directoryEpisodes) {
      expect(directoryEpisodes<Hit>(c.results, c.followed, (x) => x.feedUrl, (x) => x.key).map((x) => x.key)).toEqual(c.keep);
    }
  });
});

