// Row 30 (I2): deleting a person removes every row they own, and the delete-account helpers (020).
// Run: cd supabase/tests && npm install && npm test
import { test } from "node:test";
import assert from "node:assert/strict";
import { readFileSync } from "node:fs";
import { PGlite } from "@electric-sql/pglite";

const sql = (name) => readFileSync(new URL(`../migrations/${name}`, import.meta.url), "utf8");
const GONE = "00000000-0000-0000-0000-0000000000d1";
const STAYS = "00000000-0000-0000-0000-0000000000d2";

// Every migration that runs without Supabase's extensions (005 needs pg_cron and pg_net).
const FILES = [
  "001_sync.sql", "002_transcripts_bookmarks.sql", "003_automation_playlists.sql", "004_listening_upgrades.sql",
  "006_ai.sql", "007_browse.sql", "008_bookmark_titles.sql", "009_sync_safety.sql", "010_safe_updates.sql",
  "011_shared_transcripts.sql", "013_now_playing.sql", "014_owner_console.sql", "015_auto_prepare.sql",
  "016_auto_prepare_shows.sql", "017_own_transcripts.sql", "020_account_delete.sql",
];

async function db() {
  const pg = new PGlite();
  await pg.exec(`
    create schema auth;
    create table auth.users (id uuid primary key, email text, created_at timestamptz default now(), last_sign_in_at timestamptz);
    insert into auth.users (id, email) values ('${GONE}', 'gone@example.com'), ('${STAYS}', 'stays@example.com');
    create function auth.uid() returns uuid language sql as $$ select nullif(current_setting('test.uid', true), '')::uuid $$;
    create role anon; create role authenticated; create role service_role;
    grant usage on schema public to authenticated, service_role;
  `);
  for (const f of FILES) await pg.exec(sql(f));
  return pg;
}

async function fill(pg, user) {
  const u = `'${user}'`;
  await pg.exec(`
    insert into public.podcasts (user_id, feed_url, title) values (${u}, 'https://feeds.example.com/daily', 'The Daily');
    insert into public.episodes (user_id, id, feed_url, guid, audio_url) values (${u}, 'e1', 'https://feeds.example.com/daily', 'g1', 'https://a.example.com/1.mp3');
    insert into public.settings (user_id) values (${u});
    insert into public.transcripts (user_id, episode_id, source, segments) values (${u}, 'e1', 'deepgram', '[{"s":0,"e":1,"t":"hi"}]');
    insert into public.bookmarks (user_id, id, episode_id, position_ms) values (${u}, 'b1', 'e1', 1000);
    insert into public.playlists (user_id, id, name) values (${u}, 'p1', 'Walks');
    insert into public.listens (user_id, id, episode_id) values (${u}, 'l1', 'e1');
    insert into public.push_devices (user_id, token) values (${u}, 'tok-${user}');
    insert into public.episode_ai (user_id, episode_id, kind) values (${u}, 'e1', 'summary');
    insert into public.browse_prefs (user_id) values (${u});
    insert into public.browse_hidden (user_id, feed_url) values (${u}, 'https://feeds.example.com/x');
    insert into public.crash_reports (user_id, report_id, kind) values (${u}, 'r1', 'report');
    insert into public.now_playing (user_id, device, episode_id) values (${u}, 'web', 'e1');
    insert into public.app_devices (user_id, device_id) values (${u}, 'android:1');
  `);
}

const counts = async (pg, user) => (await pg.query(`select public.account_data_counts('${user}') c`)).rows[0].c;

test("every table with a person's rows cascades from auth.users and is counted", async () => {
  const pg = await db();
  await fill(pg, GONE);
  await fill(pg, STAYS);
  const before = await counts(pg, GONE);
  assert.deepEqual(before.not_cascading, []);
  for (const t of ["podcasts", "episodes", "settings", "transcripts", "bookmarks", "playlists", "listens", "push_devices",
    "episode_ai", "browse_prefs", "browse_hidden", "crash_reports", "now_playing", "app_devices"]) {
    assert.equal(Number(before.tables[t]), 1, `${t} counted`);
  }
  assert.ok("app_owners" in before.tables);

  await pg.exec(`delete from auth.users where id = '${GONE}'`);
  const after = await counts(pg, GONE);
  for (const [t, n] of Object.entries(after.tables)) assert.equal(Number(n), 0, `${t} emptied`);
  const other = await counts(pg, STAYS);
  assert.equal(Number(other.tables.podcasts), 1, "the other person's rows stay");
  assert.equal(Number(other.tables.listens), 1);
  // The shared transcript copy belongs to nobody and stays.
  assert.equal((await pg.query(`select count(*)::int n from public.episode_transcripts`)).rows[0].n, 1);
});

test("only the service role may call the helpers", async () => {
  const pg = await db();
  await pg.exec(`set test.uid = '${GONE}'; set role authenticated`);
  await assert.rejects(pg.query(`select public.account_data_counts('${STAYS}')`), /permission denied/);
  await assert.rejects(pg.query(`select * from public.account_storage_objects('${STAYS}')`), /permission denied/);
  await pg.exec(`reset role; set role service_role`);
  assert.ok(await counts(pg, STAYS));
});

test("storage objects: none without a storage schema, the person's own files with one", async () => {
  const pg = await db();
  assert.equal((await pg.query(`select * from public.account_storage_objects('${GONE}')`)).rows.length, 0);
  await pg.exec(`
    create schema storage;
    create table storage.objects (id serial primary key, bucket_id text, name text, owner uuid, owner_id text);
    insert into storage.objects (bucket_id, name, owner, owner_id) values
      ('files', 'gone/a.json', '${GONE}', '${GONE}'), ('files', 'gone/b.json', null, '${GONE}'), ('files', 'stays/c.json', '${STAYS}', '${STAYS}');
  `);
  const rows = (await pg.query(`select * from public.account_storage_objects('${GONE}')`)).rows;
  assert.deepEqual(rows, [{ bucket_id: "files", name: "gone/a.json" }, { bucket_id: "files", name: "gone/b.json" }]);
});

test("020 runs twice", async () => {
  const pg = await db();
  await pg.exec(sql("020_account_delete.sql"));
  assert.ok(await counts(pg, GONE));
});
