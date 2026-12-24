// 028: a device that knows nothing about an episode can't blank its listening state (v1.0.0 phones do this at
// their first sync). Run: cd supabase/tests && npm install && npm test
import { test } from "node:test";
import assert from "node:assert/strict";
import { readFileSync } from "node:fs";
import { PGlite } from "@electric-sql/pglite";

const sql = (name) => readFileSync(new URL(`../migrations/${name}`, import.meta.url), "utf8");
const USER = "00000000-0000-0000-0000-000000000001";

async function db() {
  const pg = new PGlite();
  await pg.exec(`
    create schema auth;
    create table auth.users (id uuid primary key);
    insert into auth.users values ('${USER}');
    create function auth.uid() returns uuid language sql as $$ select '${USER}'::uuid $$;
    create role anon; create role authenticated; create role service_role;
  `);
  for (const f of ["001_sync.sql", "003_automation_playlists.sql", "004_listening_upgrades.sql", "009_sync_safety.sql", "018_sync_clock_limit.sql", "028_keep_heard.sql", "028_keep_heard.sql"]) {
    await pg.exec(sql(f));
  }
  return pg;
}

async function put(pg, row) {
  const r = { position_ms: 0, played: false, in_inbox: false, queue_position: null, last_played_at: 0, ...row };
  await pg.query(
    `insert into public.episodes (user_id, id, feed_url, guid, audio_url, position_ms, played, in_inbox, queue_position, last_played_at, changed_at)
     values ($1,'e','https://f','g','https://a.mp3',$2,$3,$4,$5,$6,$7)
     on conflict (user_id, id) do update set position_ms = excluded.position_ms, played = excluded.played, in_inbox = excluded.in_inbox,
       queue_position = excluded.queue_position, last_played_at = excluded.last_played_at, changed_at = excluded.changed_at`,
    [USER, r.position_ms, r.played, r.in_inbox, r.queue_position, r.last_played_at, r.changed_at],
  );
}
const get = async (pg) => (await pg.query(`select * from public.episodes`)).rows[0];

test("a blank row from a new phone keeps the played mark, and that phone gets the correction", async () => {
  const pg = await db();
  await put(pg, { played: true, last_played_at: 1500, changed_at: 2000 });
  const rev = Number((await get(pg)).rev);
  await put(pg, { changed_at: 9000 });
  const e = await get(pg);
  assert.equal(e.played, true);
  assert.equal(Number(e.last_played_at), 1500);
  assert.equal(Number(e.changed_at), 9001);
  assert.ok(Number(e.rev) > rev);
});

test("a blank row keeps the position and the queue place", async () => {
  const pg = await db();
  await put(pg, { position_ms: 600_000, queue_position: 2, last_played_at: 1500, changed_at: 2000 });
  await put(pg, { changed_at: 9000 });
  const e = await get(pg);
  assert.equal(Number(e.position_ms), 600_000);
  assert.equal(Number(e.queue_position), 2);
});

test("Mark unplayed still works: it keeps the time the episode was last played", async () => {
  const pg = await db();
  await put(pg, { played: true, last_played_at: 1500, changed_at: 2000 });
  await put(pg, { last_played_at: 1500, changed_at: 9000 });
  assert.equal((await get(pg)).played, false);
});

test("taking a never-played episode out of the queue still works", async () => {
  const pg = await db();
  await put(pg, { queue_position: 1, changed_at: 2000 });
  await put(pg, { changed_at: 9000 });
  assert.equal((await get(pg)).queue_position, null);
});
