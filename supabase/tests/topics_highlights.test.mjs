// Phase 19 (A6, A7): the "ai" function's checks on Gemini's answer for muted topics and highlights, and 032's kinds.
import { test } from "node:test";
import assert from "node:assert/strict";
import { readFileSync } from "node:fs";
import { PGlite } from "@electric-sql/pglite";

globalThis.Deno = { serve() {}, env: { get: () => undefined } };
const { checkHighlights, checkTopics, cleanTopics } = await import("../functions/ai/index.ts");
const HOUR = 3_600_000;
// A line every 7 s for an hour.
const segments = Array.from({ length: Math.ceil(HOUR / 7000) }, (_, i) => ({ s: i * 7000, e: (i + 1) * 7000, t: `line ${i}` }));

test("topics sent: text only, trimmed, once each, at most ten", () => {
  assert.deepEqual(cleanTopics([" Election ", "election", 5, null, "", "the  Royal Family"]), ["Election", "the Royal Family"]);
  assert.equal(cleanTopics(Array.from({ length: 30 }, (_, i) => `t${i}`)).length, 10);
  assert.deepEqual(cleanTopics("election"), []);
});

test("topics: only the asked ones, joined when they touch, short ones and bad times dropped", () => {
  const o = {
    topics: [
      { start: "20:00", end: "21:00", label: "election" },
      { start: "10:00", end: "12:00", label: "Election" },
      { start: "12:03", end: "14:00", label: "election" },
      { start: "30:00", end: "31:00", label: "politics" },
      { start: "40:00", end: "40:05", label: "crypto" },
      { start: "50:00", end: "49:00", label: "crypto" },
      { start: "59:00", end: "1:10:00", label: "crypto" },
      { start: "soon", end: "later", label: "crypto" },
    ],
  };
  assert.deepEqual(checkTopics(o, ["election", "crypto"], HOUR), {
    asked: ["election", "crypto"],
    topics: [
      { start: 600_000, end: 840_000, label: "election" },
      { start: 1_200_000, end: 1_260_000, label: "election" },
      { start: 3_540_000, end: HOUR, label: "crypto" },
    ],
  });
  assert.deepEqual(checkTopics(null, ["election"], HOUR), { asked: ["election"], topics: [] });
});

test("highlights: on line starts, in order, no overlap, two minutes and seven minutes at most", () => {
  const { highlights } = checkHighlights({
    highlights: [
      { start: "10:01", end: "11:00", label: "second" },
      { start: "1:00", end: "1:45", label: "first" },
      { start: "10:40", end: "11:30", label: "overlaps the second" },
      { start: "20:00", end: "29:00", label: "far too long" },
      { start: "35:00", end: "35:04", label: "too short" },
    ],
  }, segments, HOUR);
  assert.deepEqual(highlights.map((h) => h.label), ["first", "second", "overlaps the second", "far too long"]);
  for (const [i, h] of highlights.entries()) {
    assert.equal(h.start % 7000, 0, h.label);
    assert.ok(h.end - h.start >= 10_000 && h.end - h.start <= 120_000, h.label);
    if (i) assert.ok(h.start >= highlights[i - 1].end, h.label);
  }
  const many = checkHighlights({ highlights: Array.from({ length: 12 }, (_, i) => ({ start: `${i * 4}:00`, end: `${i * 4 + 1}:15`, label: `h${i}` })) }, segments, HOUR).highlights;
  assert.ok(many.reduce((n, h) => n + h.end - h.start, 0) <= 7 * 60_000);
});

test("032: episode_ai accepts the new kinds, still refuses others, and runs twice", async () => {
  const db = new PGlite();
  await db.exec("create table public.episode_ai (kind text not null constraint episode_ai_kind_check check (kind in ('chapters', 'summary', 'ads', 'mentions')))");
  await db.exec("insert into public.episode_ai values ('chapters'), ('summary'), ('ads'), ('mentions')");
  const sql = readFileSync(new URL("../migrations/032_topics_highlights.sql", import.meta.url), "utf8");
  await db.exec(sql);
  await db.exec(sql);
  await db.exec("insert into public.episode_ai values ('topics'), ('highlights')");
  await assert.rejects(db.exec("insert into public.episode_ai values ('soundbites')"));
});
