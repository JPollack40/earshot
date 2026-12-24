// 031: audiobook places keep the newest change, stay private to their owner, and bookmarks keep their words.
import { test } from "node:test";
import assert from "node:assert/strict";
import { readFileSync } from "node:fs";
import { PGlite } from "@electric-sql/pglite";

const sql = (name) => readFileSync(new URL(`../migrations/${name}`, import.meta.url), "utf8");
const A = "00000000-0000-0000-0000-000000000001";
const B = "00000000-0000-0000-0000-000000000002";

test("031 runs twice, the newest place wins, and nobody sees another person's books", async () => {
  const pg = new PGlite();
  await pg.exec(`
    create schema auth;
    create table auth.users (id uuid primary key);
    insert into auth.users values ('${A}'), ('${B}');
    create function auth.uid() returns uuid language sql as $$ select current_setting('app.uid')::uuid $$;
    create role anon; create role authenticated; create role service_role;
    grant usage on schema auth to authenticated;
    set app.uid = '${A}';
  `);
  for (const f of ["001_sync.sql", "002_transcripts_bookmarks.sql", "009_sync_safety.sql", "018_sync_clock_limit.sql"]) await pg.exec(sql(f));
  await pg.exec("insert into public.bookmarks (id, episode_id, changed_at) values ('b', 'e', 1)");
  await pg.exec(sql("031_audiobook_sync.sql"));
  await pg.exec(sql("031_audiobook_sync.sql"));
  assert.equal((await pg.query("select quote from public.bookmarks")).rows[0].quote, null);

  await pg.exec("set role authenticated");
  const save = (pos, at) =>
    pg.query(
      `insert into public.book_parts (part_key, position_ms, changed_at) values ('k', $1, $2)
       on conflict (user_id, part_key) do update set position_ms = excluded.position_ms, changed_at = excluded.changed_at`,
      [pos, at],
    );
  await save(60_000, 2000);
  await save(5_000, 1000); // an older change arriving late
  const rows = async () => (await pg.query("select position_ms, rev from public.book_parts")).rows;
  assert.equal(Number((await rows())[0].position_ms), 60_000);
  assert.ok(Number((await rows())[0].rev) > 0);

  await pg.exec(`set app.uid = '${B}'`);
  assert.deepEqual(await rows(), []);
  await assert.rejects(pg.query(`insert into public.book_parts (user_id, part_key) values ('${A}', 'x')`));
});
