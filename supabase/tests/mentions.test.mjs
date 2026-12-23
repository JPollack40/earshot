// "Mentioned in this episode": names are kept only when the transcript has them, and 030 lets them be saved.
import { test } from "node:test";
import assert from "node:assert/strict";
import { readFileSync } from "node:fs";
import { PGlite } from "@electric-sql/pglite";

globalThis.Deno = { serve() {}, env: { get: () => undefined } };
const { checkMentions } = await import("../functions/ai/index.ts");
const sql = (name) => readFileSync(new URL(`../migrations/${name}`, import.meta.url), "utf8");
const USER = "00000000-0000-0000-0000-000000000001";

const segments = [
  { s: 0, e: 10_000, t: "Welcome back to the show." },
  { s: 60_000, e: 70_000, t: "I just finished The Left Hand of Darkness, what a book." },
  { s: 600_000, e: 610_000, t: "We were in Lisbon last summer." },
];

test("made-up, repeated and misplaced mentions are dropped; the rest are in order", () => {
  const out = checkMentions({
    mentions: [
      { at: "10:00", name: "Lisbon", type: "place", note: "a summer trip" },
      { at: "1:00", name: "The Left Hand of Darkness", type: "book", note: "just finished it" },
      { at: "1:05", name: "the left hand of darkness", type: "book", note: "again" },
      { at: "1:00", name: "Dune", type: "book", note: "never said" },
      { at: "0:05", name: "Lisbon", type: "place", note: "wrong time" },
      { at: "10:05", name: "last summer", type: "season", note: "" },
      { at: "nonsense", name: "Lisbon", type: "place", note: "" },
    ],
  }, segments);
  assert.deepEqual(out.map((m) => [m.at, m.name, m.type]), [
    [60_000, "The Left Hand of Darkness", "book"],
    [600_000, "Lisbon", "place"],
    [605_000, "last summer", "other"],
  ]);
  assert.deepEqual(checkMentions(null, segments), []);
});

test("030 runs twice, keeps what is there, and still refuses unknown kinds", async () => {
  const pg = new PGlite();
  await pg.exec(`
    create schema auth;
    create table auth.users (id uuid primary key);
    insert into auth.users values ('${USER}');
    create function auth.uid() returns uuid language sql as $$ select '${USER}'::uuid $$;
    create role anon; create role authenticated; create role service_role;
  `);
  await pg.exec(sql("001_sync.sql"));
  await pg.exec(sql("006_ai.sql"));
  const add = (kind) => pg.query("insert into public.episode_ai (user_id, episode_id, kind) values ($1, 'e', $2)", [USER, kind]);
  await add("summary");
  await assert.rejects(add("mentions"));
  await pg.exec(sql("030_ai_mentions.sql"));
  await pg.exec(sql("030_ai_mentions.sql"));
  await add("mentions");
  await assert.rejects(add("horoscope"));
  assert.equal((await pg.query("select count(*)::int as n from public.episode_ai")).rows[0].n, 2);
});
