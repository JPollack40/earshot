// Row 36: the synced star and pinned order (026), in an in-memory Postgres (PGlite).
// Run: cd supabase/tests && npm install && npm test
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
  for (const f of ["001_sync.sql", "003_automation_playlists.sql", "004_listening_upgrades.sql", "009_sync_safety.sql", "026_triage.sql"]) {
    await pg.exec(sql(f));
  }
  return pg;
}

test("026 adds the star and the pinned order, and can be run twice", async () => {
  const pg = await db();
  await pg.exec(sql("026_triage.sql"));
  await pg.query(
    `insert into public.episodes (user_id, id, feed_url, guid, audio_url, changed_at) values ($1, 'e1', 'https://f', 'g', 'https://a.mp3', 1)`,
    [USER],
  );
  let e = (await pg.query(`select starred from public.episodes where id = 'e1'`)).rows[0];
  assert.equal(e.starred, false, "existing and new episodes start unstarred");
  await pg.query(`update public.episodes set starred = true, changed_at = 2 where id = 'e1'`);
  e = (await pg.query(`select starred, rev from public.episodes where id = 'e1'`)).rows[0];
  assert.equal(e.starred, true);

  await pg.query(`insert into public.podcasts (user_id, feed_url, title, pinned, pin_order, changed_at) values ($1, 'https://f', 'Radiolab', true, 2, 1)`, [USER]);
  const p = (await pg.query(`select pin_order from public.podcasts where feed_url = 'https://f'`)).rows[0];
  assert.equal(p.pin_order, 2);
});

test("RLS still covers the tables the new columns live on", async () => {
  const pg = await db();
  const r = await pg.query(`select relname, relrowsecurity from pg_class where relname in ('podcasts', 'episodes') order by relname`);
  assert.deepEqual(r.rows.map((x) => [x.relname, x.relrowsecurity]), [["episodes", true], ["podcasts", true]]);
});
