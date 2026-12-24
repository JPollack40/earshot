// Row 39 (I7): the quiet "Listened" tick on a send (027), in an in-memory Postgres (PGlite).
// Run: cd supabase/tests && npm install && npm test
import { test } from "node:test";
import assert from "node:assert/strict";
import { readFileSync } from "node:fs";
import { PGlite } from "@electric-sql/pglite";

const sql = (name) => readFileSync(new URL(`../migrations/${name}`, import.meta.url), "utf8");
const A = "00000000-0000-0000-0000-00000000000a"; // the sender
const B = "00000000-0000-0000-0000-00000000000b"; // the recipient
const C = "00000000-0000-0000-0000-00000000000c"; // someone else

async function db() {
  const pg = new PGlite();
  await pg.exec(`
    create schema auth;
    create table auth.users (id uuid primary key);
    insert into auth.users values ('${A}'), ('${B}'), ('${C}');
    create function auth.uid() returns uuid language sql as $$ select nullif(current_setting('test.uid', true), '')::uuid $$;
    create role anon; create role authenticated; create role service_role;
    grant usage on schema public to authenticated;
    grant usage on schema auth to authenticated;
  `);
  for (const f of ["001_sync.sql", "023_friends_sends.sql", "027_listened_tick.sql"]) await pg.exec(sql(f));
  return pg;
}

const as = (pg, user) => pg.exec(`reset role; set test.uid = '${user}'; set role authenticated`);
const rows = async (pg, q, args = []) => (await pg.query(q, args)).rows;
const EP = JSON.stringify({ episode_id: "ep1", feed_url: "https://example.com/feed", guid: "g1", title: "Episode 1", podcast_title: "Show", audio_url: "https://example.com/1.mp3" });
const optIn = async (pg, user, name) => {
  await as(pg, user);
  await pg.query(`insert into public.friend_profiles (display_name, sends_on) values ($1, true) on conflict (user_id) do update set display_name = excluded.display_name, sends_on = true`, [name]);
};
const finished = (pg, ids) => pg.query(`select public.share_finished($1::uuid[]) n`, [ids]).then((r) => r.rows[0].n);
const tick = async (pg, id) => (await rows(pg, `select finished_at from public.sends where id = $1`, [id]))[0]?.finished_at ?? null;

async function setup() {
  const pg = await db();
  await optIn(pg, A, "Serena");
  await optIn(pg, B, "Alex");
  await as(pg, A);
  const id = (await rows(pg, `select id from public.send_episode($1, $2::jsonb)`, [B, EP]))[0].id;
  return { pg, id };
}

test("no tick unless the recipient opted in; then once, and the sender sees it", async () => {
  const { pg, id } = await setup();
  await as(pg, B);
  assert.equal(await finished(pg, [id]), 0, "off by default");
  await as(pg, A);
  assert.equal(await tick(pg, id), null);

  await as(pg, B);
  await pg.query(`update public.friend_profiles set tell_finished = true`);
  assert.equal(await finished(pg, [id]), 1);
  assert.equal(await finished(pg, [id]), 0, "only once");
  await as(pg, A);
  assert.ok(await tick(pg, id), "the sender sees the tick");
});

test("only the recipient can tick; the sender and others change nothing", async () => {
  const { pg, id } = await setup();
  for (const u of [A, C]) {
    await as(pg, u);
    await pg.query(`insert into public.friend_profiles (tell_finished) values (true) on conflict (user_id) do update set tell_finished = true`);
    assert.equal(await finished(pg, [id]), 0);
  }
  await as(pg, A);
  assert.equal(await tick(pg, id), null);
  // Nobody writes the column directly.
  await as(pg, B);
  await assert.rejects(pg.query(`update public.sends set finished_at = now()`));
});

test("turning the opt-in off takes back the ticks", async () => {
  const { pg, id } = await setup();
  await as(pg, B);
  await pg.query(`update public.friend_profiles set tell_finished = true`);
  assert.equal(await finished(pg, [id]), 1);
  await pg.query(`update public.friend_profiles set tell_finished = false`);
  await as(pg, A);
  assert.equal(await tick(pg, id), null);
});

test("027 can run twice", async () => {
  const pg = await db();
  await pg.exec(sql("027_listened_tick.sql"));
});
