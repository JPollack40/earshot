// Row 36: the web player's triage rules, checked against the same cases as the phone's
// TriageVectorsTest.kt (shared/test-vectors/triage.json).
import { readFileSync } from "node:fs";
import { describe, expect, test } from "vitest";
import * as T from "../src/triage";

// eslint-disable-next-line @typescript-eslint/no-explicit-any
const v: any = JSON.parse(readFileSync(new URL("../../shared/test-vectors/triage.json", import.meta.url), "utf8"));
const ep = (o: Partial<T.TriageEp> & { id: string }): T.TriageEp => ({ show: "", ...o });
const entryKey = (e: T.Entry) => (e.kind === "heading" ? `h:${e.label}` : e.kind === "new" ? `new:${e.count}` : `e:${e.ep.id}`);

describe("triage vectors", () => {
  test("parsePart", () => {
    for (const c of v.parts) {
      const p = T.parsePart(c.title);
      if (c.n == null) expect(p, c.title).toBeNull();
      else expect(p, c.title).toEqual({ n: c.n, total: c.total, base: c.base });
    }
  });

  test("partInfo", () => {
    const all: T.TriageEp[] = v.partInfo.episodes.map(ep);
    for (const c of v.partInfo.cases) {
      const me = all.find((e) => e.id === c.id)!;
      const info = T.partInfo(me, all);
      if (c.label == null) {
        expect(info, c.id).toBeNull();
        continue;
      }
      expect(T.partLabel(info!), c.id).toBe(c.label);
      expect(info!.earlierUnplayed, c.id).toEqual(c.earlier);
      expect(T.partQueueLabel(T.partNumbers(info!.earlierUnplayed, all)), c.id).toBe(c.button);
    }
    for (const c of v.queueEarlierFirst) expect(T.queueEarlierFirst(c.queue, c.id, c.earlier)).toEqual(c.out);
  });

  test("rerun", () => {
    const all: T.TriageEp[] = v.reruns.episodes.map(ep);
    for (const c of v.reruns.cases) {
      const r = T.rerun(all.find((e) => e.id === c.id)!, all);
      if (!c.rerun) expect(r, c.id).toBeNull();
      else expect(r, c.id).toEqual({ byWords: c.byWords, originalId: c.original });
    }
  });

  test("whyHere", () => {
    for (const c of v.whyHere.cases) expect(T.whyHere(ep(c.ep), c.siblings.map(ep)), c.name).toBe(c.line);
  });

  test("looseEnds", () => {
    const l = v.looseEnds;
    expect(T.looseEnds(l.episodes.map(ep), l.now, new Set(l.letGo)).map((e) => e.id)).toEqual(l.ids);
  });

  test("sortQueue", () => {
    const q: T.TriageEp[] = v.queueSort.queue.map(ep);
    for (const c of v.queueSort.cases) expect(T.sortQueue(q, c.sort, c.keepTop), `${c.sort} ${c.keepTop}`).toEqual(c.ids);
  });

  test("inboxEntries", () => {
    const i = v.inboxEntries;
    const all: T.TriageEp[] = i.episodes.map(ep);
    for (const c of i.cases) expect(T.inboxEntries(all, i.today, c.lastLooked, c.headings).map(entryKey), String(c.lastLooked)).toEqual(c.entries);
  });

  test("advanceTarget", () => {
    for (const c of v.advance) expect(T.advanceTarget(c.ids, c.current)).toBe(c.next);
  });

  test("filters", () => {
    const pf: T.TriageEp[] = v.pageFilter.episodes.map(ep);
    for (const c of v.pageFilter.cases) {
      const r = T.pageFilter(pf, c.filter);
      expect(r.shown.map((e) => e.id), c.filter).toEqual(c.ids);
      expect(r.text, c.filter).toBe(c.text);
    }
    const inf: T.TriageEp[] = v.inboxFilter.episodes.map(ep);
    for (const c of v.inboxFilter.cases) {
      const r = T.inboxFilter(inf, c.pinned, c.short, c.downloaded);
      expect(r.shown.map((e) => e.id)).toEqual(c.ids);
      expect(r.text).toBe(c.text);
    }
  });
});

test("rerun rule words", () => {
  for (const c of v.rerunRule) expect(T.withRerunWords(c.in)).toBe(c.out);
});
