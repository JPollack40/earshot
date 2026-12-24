// 029: the snooze and trailer/bonus columns, and that a phone or web player from before them can't undo a snooze.
import { test } from "node:test";
import assert from "node:assert/strict";
import { readFileSync } from "node:fs";
import { PGlite } from "@electric-sql/pglite";

const sql = (name) => readFileSync(new URL(`../migrations/${name}`, import.meta.url), "utf8");
const USER = "00000000-0000-0000-0000-000000000001";

test("029 runs twice, keeps what is there, and an older app's write leaves the snooze alone", async () => {
  const pg = new PGlite();
  await pg.exec(`
    create schema auth;
    create table auth.users (id uuid primary key);
    insert into auth.users values ('${USER}');
    create function auth.uid() returns uuid language sql as $$ select '${USER}'::uuid $$;
    create role anon; create role authenticated; create role service_role;
  `);
  for (const f of ["001_sync.sql", "003_automation_playlists.sql", "004_listening_upgrades.sql", "009_sync_safety.sql", "018_sync_clock_limit.sql", "026_triage.sql", "028_keep_heard.sql"]) {
    await pg.exec(sql(f));
  }
  await pg.exec(`insert into public.episodes (user_id, id, feed_url, guid, audio_url, in_inbox, changed_at) values ('${USER}','e','https://f','g','https://a.mp3',true,1000)`);
  await pg.exec(sql("029_snooze_types.sql"));
  await pg.exec(sql("029_snooze_types.sql"));
  const get = async () => (await pg.query("select in_inbox, snoozed_until from public.episodes")).rows[0];
  assert.deepEqual(await get(), { in_inbox: true, snoozed_until: null });

  await pg.exec("update public.episodes set in_inbox = false, snoozed_until = 5000, changed_at = 2000");
  // An app from before 029 doesn't send the column at all.
  await pg.exec(`insert into public.episodes (user_id, id, feed_url, guid, audio_url, in_inbox, changed_at) values ('${USER}','e','https://f','g','https://a.mp3',false,3000)
    on conflict (user_id, id) do update set in_inbox = excluded.in_inbox, changed_at = excluded.changed_at`);
  assert.equal(Number((await get()).snoozed_until), 5000);
});
