// Row 33 (E1, E2): each show's Names and terms and word fixes (021), in an in-memory Postgres (PGlite).
// Run: cd supabase/tests && npm install && npm test
import { test } from "node:test";
import assert from "node:assert/strict";
import { readFileSync } from "node:fs";
import { PGlite } from "@electric-sql/pglite";

const sql = (name) => readFileSync(new URL(`../migrations/${name}`, import.meta.url), "utf8");
const A = "00000000-0000-0000-0000-00000000000a";
const B = "00000000-0000-0000-0000-00000000000b";
const FEED = "https://feeds.example.com/hardfork";

async function db() {
  const pg = new PGlite();
  await pg.exec(`
    create schema auth;
    create table auth.users (id uuid primary key);
    insert into auth.users values ('${A}'), ('${B}');
    create function auth.uid() returns uuid language sql as $$ select nullif(current_setting('test.uid', true), '')::uuid $$;
    create role anon; create role authenticated; create role service_role;
    grant usage on schema public to authenticated;
  `);
  await pg.exec(sql("001_sync.sql"));
  await pg.exec(sql("021_podcast_terms.sql"));
  return pg;
}

const as = (pg, user) => pg.exec(`reset role; set test.uid = '${user}'; set role authenticated`);
const put = (pg, terms, fixes, changedAt) =>
  pg.query(
    `insert into public.podcast_terms (feed_url, terms, fixes, changed_at) values ($1, $2::jsonb, $3::jsonb, $4)
     on conflict (user_id, feed_url) do update set terms = excluded.terms, fixes = excluded.fixes, changed_at = excluded.changed_at`,
    [FEED, terms === null ? null : JSON.stringify(terms), JSON.stringify(fixes), changedAt],
  );
const row = async (pg) => (await pg.query(`select terms, fixes, changed_at::int at, rev::int rev from public.podcast_terms`)).rows[0];

test("a newer change wins, an older one is kept out, and each accepted write gets a new rev", async () => {
  const pg = await db();
  await as(pg, A);
  await put(pg, null, [], 100);
  const first = await row(pg);
  assert.equal(first.terms, null);
  await put(pg, ["Kevin Roose"], [{ from: "Ruse", to: "Roose" }], 200);
  const second = await row(pg);
  assert.deepEqual(second.terms, ["Kevin Roose"]);
  assert.deepEqual(second.fixes, [{ from: "Ruse", to: "Roose" }]);
  assert.ok(second.rev > first.rev);
  await put(pg, ["Old"], [], 150);
  assert.deepEqual((await row(pg)).terms, ["Kevin Roose"], "the older change is ignored");
});

test("each person only sees and changes their own lists", async () => {
  const pg = await db();
  await as(pg, A);
  await put(pg, ["Kevin Roose"], [], 1);
  await as(pg, B);
  assert.equal((await pg.query(`select count(*)::int n from public.podcast_terms`)).rows[0].n, 0);
  await put(pg, ["Casey Newton"], [], 1);
  await assert.rejects(pg.query(`insert into public.podcast_terms (user_id, feed_url) values ('${A}', 'x')`));
  await pg.query(`update public.podcast_terms set terms = '["Hacked"]'::jsonb where user_id = '${A}'`);
  await as(pg, A);
  assert.deepEqual((await row(pg)).terms, ["Kevin Roose"]);
  await pg.exec(`reset role; set role anon`);
  await assert.rejects(pg.query(`select * from public.podcast_terms`));
});

test("lists must be JSON arrays, and the migration can run twice", async () => {
  const pg = await db();
  await as(pg, A);
  await assert.rejects(pg.query(`insert into public.podcast_terms (feed_url, terms) values ('x', '{"a":1}'::jsonb)`));
  await assert.rejects(pg.query(`insert into public.podcast_terms (feed_url, fixes) values ('y', '"no"'::jsonb)`));
  await pg.exec(`reset role`);
  await pg.exec(sql("021_podcast_terms.sql"));
});
