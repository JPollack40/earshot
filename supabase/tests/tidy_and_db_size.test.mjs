// Row 29 (A16): the daily tidy job and the owner console's database size (019), in PGlite.
// PGlite has no pg_cron, so a small stand-in "cron" schema takes its place.
// Run: cd supabase/tests && npm install && npm test
import { test } from "node:test";
import assert from "node:assert/strict";
import { readFileSync } from "node:fs";
import { PGlite } from "@electric-sql/pglite";

const sql = (name) => readFileSync(new URL(`../migrations/${name}`, import.meta.url), "utf8");
const OWNER = "00000000-0000-0000-0000-00000000000a";
const FRIEND = "00000000-0000-0000-0000-00000000000b";
const without019Extension = () => sql("019_tidy_and_db_size.sql").replace(/^create extension if not exists pg_cron;$/m, "");

async function db() {
  const pg = new PGlite();
  await pg.exec(`
    create schema auth;
    create table auth.users (id uuid primary key, email text, created_at timestamptz default now(), last_sign_in_at timestamptz);
    insert into auth.users (id, email) values ('${OWNER}', 'owner@example.com'), ('${FRIEND}', 'friend@example.com');
    create function auth.uid() returns uuid language sql as $$ select nullif(current_setting('test.uid', true), '')::uuid $$;
    create role anon; create role authenticated; create role service_role;
    grant usage on schema public to authenticated, service_role;
    create schema cron;
    create table cron.job (jobname text primary key, schedule text, command text);
    create table cron.job_run_details (runid bigserial primary key, start_time timestamptz, end_time timestamptz);
    create function cron.schedule(name text, sched text, cmd text) returns bigint language sql as $$
      insert into cron.job values (name, sched, cmd) on conflict (jobname) do update set schedule = excluded.schedule, command = excluded.command;
      select 1::bigint;
    $$;
  `);
  for (const f of ["001_sync.sql", "010_safe_updates.sql", "014_owner_console.sql"]) await pg.exec(sql(f));
  await pg.exec(without019Extension());
  await pg.exec(`insert into public.app_owners (user_id) values ('${OWNER}')`);
  return pg;
}
const as = (pg, user) => pg.exec(`reset role; set test.uid = '${user}'; set role authenticated`);

test("tidy deletes old crash reports and job log rows, keeps recent ones, and is scheduled daily", async () => {
  const pg = await db();
  await pg.exec(`
    insert into public.crash_reports (report_id, kind, user_id, created_at) values
      ('old', 'crash', '${FRIEND}', now() - interval '91 days'),
      ('new', 'crash', '${FRIEND}', now() - interval '89 days');
    insert into cron.job_run_details (start_time, end_time) values
      (now() - interval '8 days', now() - interval '8 days'),
      (now() - interval '6 days', now() - interval '6 days'),
      (now(), null);
  `);
  const r = (await pg.query(`select public.tidy_old_rows() r`)).rows[0].r;
  assert.deepEqual(r, { crash_reports: 1, job_log: 1 });
  assert.deepEqual((await pg.query(`select report_id from public.crash_reports`)).rows, [{ report_id: "new" }]);
  assert.equal((await pg.query(`select count(*)::int n from cron.job_run_details`)).rows[0].n, 2);
  const job = (await pg.query(`select schedule, command from cron.job where jobname = 'earshot-tidy'`)).rows[0];
  assert.equal(job.schedule, "41 4 * * *");
  assert.match(job.command, /tidy_old_rows/);
});

test("people can't run the tidy themselves", async () => {
  const pg = await db();
  await as(pg, OWNER);
  await assert.rejects(pg.query(`select public.tidy_old_rows()`), /permission denied/);
});

test("only owners read the database size", async () => {
  const pg = await db();
  await as(pg, FRIEND);
  await assert.rejects(pg.query(`select public.owner_db_size()`), /owners only/);
  await as(pg, OWNER);
  const s = (await pg.query(`select public.owner_db_size() s`)).rows[0].s;
  assert.ok(Number(s.bytes) > 0);
  assert.equal(Number(s.warn_bytes), 300 * 1024 * 1024);
  assert.equal(Number(s.quota_bytes), 500 * 1024 * 1024);
  assert.equal(s.crash_reports, 0);
  assert.ok(Array.isArray(s.tables) && s.tables.length > 0 && s.tables.length <= 8);
  assert.ok(s.tables.every((t) => typeof t.name === "string" && Number(t.bytes) >= 0));
});

test("019 runs twice", async () => {
  const pg = await db();
  await pg.exec(without019Extension());
  assert.equal((await pg.query(`select count(*)::int n from cron.job where jobname = 'earshot-tidy'`)).rows[0].n, 1);
});
