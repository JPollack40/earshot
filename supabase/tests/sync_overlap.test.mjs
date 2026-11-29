// Row 27 (A11): a row committed late is still pulled, and a device's clock can't run far ahead of the server.
// Run: cd supabase/tests && npm install && npm test
//
// PGlite is one connection, so two transactions can't really be open at once here. The late commit is replayed
// in the order another connection would see it: transaction A writes its row (taking rev R from the sequence)
// and rolls back, which leaves R used, exactly as a still-open transaction holds it; B writes and commits (rev
// R + 1); the device pulls; then A's row becomes visible with rev R, as its commit would make it.
import { test } from "node:test";
import assert from "node:assert/strict";
import { readFileSync } from "node:fs";
import { PGlite } from "@electric-sql/pglite";
// The web player's cursor (TypeScript, run directly by Node); the phone's PullCursor.kt follows the same vectors.
import { afterPull, newCursor, pullFrom, OVERLAP_MS } from "../../web/src/syncCursor.ts";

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
  for (const f of ["001_sync.sql", "003_automation_playlists.sql", "004_listening_upgrades.sql", "009_sync_safety.sql", "018_sync_clock_limit.sql"]) {
    await pg.exec(sql(f));
  }
  return pg;
}

const insertEpisode = `insert into public.episodes (user_id, id, feed_url, guid, audio_url, in_inbox, changed_at)
  values ($1, $2, 'https://f', $2, 'https://a/' || $2 || '.mp3', true, $3)
  on conflict (user_id, id) do update set position_ms = excluded.position_ms, changed_at = excluded.changed_at`;

/** A device's copy: applies a pulled row only when it is newer (the phone's and the web's merge rule). */
function device() {
  const rows = new Map();
  let applied = 0;
  return {
    rows,
    get applied() { return applied; },
    apply(r) {
      const local = rows.get(r.id);
      if (local && Number(r.changed_at) <= local.changed_at) return; // as new or older: nothing to do
      rows.set(r.id, { changed_at: Number(r.changed_at), position_ms: Number(r.position_ms) });
      applied++;
    },
  };
}

async function pullRows(pg, after) {
  return (await pg.query(`select id, rev, changed_at, position_ms from public.episodes where rev > $1 order by rev`, [after])).rows;
}

/** Writes episode [id] in a transaction that rolls back, leaving its rev used; returns that rev. */
async function startSlowTransaction(pg, id, changedAt) {
  let rev;
  await pg.transaction(async (tx) => {
    await tx.query(insertEpisode, [USER, id, changedAt]);
    rev = Number((await tx.query(`select rev from public.episodes where id = $1`, [id])).rows[0].rev);
    await tx.rollback();
  });
  return rev;
}

/** The slow transaction commits: its row becomes visible with the rev it took earlier. */
async function commitSlowTransaction(pg, id, changedAt, rev) {
  await pg.exec(`set session_replication_role = replica`); // the stamp trigger already ran when A wrote
  await pg.query(
    `insert into public.episodes (user_id, id, feed_url, guid, audio_url, in_inbox, changed_at, rev)
     values ($1, $2, 'https://f', $2, 'https://a/' || $2 || '.mp3', true, $3, $4)`,
    [USER, id, changedAt, rev],
  );
  await pg.exec(`set session_replication_role = origin`);
}

test("two overlapping transactions: the overlap pull catches the row committed late", async () => {
  const pg = await db();
  const now = Date.now();
  await pg.query(insertEpisode, [USER, "old", now - 10_000]);

  // A (the server's new-episodes job) takes rev R but hasn't committed; B (the other device) commits R + 1.
  const lateRev = await startSlowTransaction(pg, "late", now);
  await pg.query(insertEpisode, [USER, "early", now]);
  const earlyRev = Number((await pg.query(`select rev from public.episodes where id = 'early'`)).rows[0].rev);
  assert.ok(earlyRev > lateRev, "Postgres numbers rows when they're written, not when they commit");

  // Device pulls between B's commit and A's: it sees "old" and "early", not "late".
  const plain = device();
  const overlap = device();
  let plainCursor = 0;
  let cursor = newCursor();
  const t0 = 1_000_000;
  for (const r of await pullRows(pg, plainCursor)) { plain.apply(r); plainCursor = Math.max(plainCursor, Number(r.rev)); }
  {
    let seen = 0;
    for (const r of await pullRows(pg, pullFrom(cursor))) { overlap.apply(r); seen = Math.max(seen, Number(r.rev)); }
    cursor = afterPull(cursor, t0, seen, true);
  }
  assert.equal(plain.rows.has("late"), false);
  assert.equal(plainCursor, earlyRev);

  // A commits.
  await commitSlowTransaction(pg, "late", now, lateRev);

  // The old way ("rev above the highest I've seen") never asks for it again.
  for (const r of await pullRows(pg, plainCursor)) plain.apply(r);
  assert.equal(plain.rows.has("late"), false, "a plain cursor skips the late row for good");

  // The overlap pull 30 s later asks again from the trusted point and gets it.
  const before = overlap.applied;
  {
    let seen = 0;
    const from = pullFrom(cursor);
    assert.ok(from < lateRev, "still asking from before the late row");
    const rows = await pullRows(pg, from);
    assert.ok(rows.some((r) => r.id === "early"), "early comes again");
    for (const r of rows) { overlap.apply(r); seen = Math.max(seen, Number(r.rev)); }
    cursor = afterPull(cursor, t0 + 30_000, seen, true);
  }
  assert.equal(overlap.rows.has("late"), true, "the overlap pull catches the late row");
  assert.equal(overlap.applied - before, 1, "rows seen twice change nothing (only the late row is applied)");

  // Once a pull has finished 3 minutes later, the overlap is trusted and an idle device asks again for nothing.
  for (const r of await pullRows(pg, pullFrom(cursor))) overlap.apply(r);
  cursor = afterPull(cursor, t0 + OVERLAP_MS + 30_000, 0, true);
  assert.equal(cursor.floor, earlyRev);
  assert.equal((await pullRows(pg, pullFrom(cursor))).length, 0);
});

test("a write is applied once however often it is pulled (server side too)", async () => {
  const pg = await db();
  const now = Date.now();
  await pg.query(insertEpisode, [USER, "ep", now]);
  const first = (await pg.query(`select rev, changed_at from public.episodes where id = 'ep'`)).rows[0];
  // The same change uploaded again (a device retrying) keeps the row as it was, apart from a new rev.
  await pg.query(insertEpisode, [USER, "ep", now]);
  const again = (await pg.query(`select rev, changed_at from public.episodes where id = 'ep'`)).rows[0];
  assert.equal(Number(again.changed_at), Number(first.changed_at));
});

test("a device clock far ahead is limited to the server's time plus 5 minutes", async () => {
  const pg = await db();
  const now = Date.now();
  await pg.query(insertEpisode, [USER, "ep", now + 24 * 3600_000]); // phone clock a day ahead
  const stored = Number((await pg.query(`select changed_at from public.episodes where id = 'ep'`)).rows[0].changed_at);
  assert.ok(stored <= Date.now() + 5 * 60_000 && stored >= now + 5 * 60_000 - 5_000, `stored ${stored - now} ms ahead`);

  // Six minutes later (by the server's clock) a correct device's change wins, which it wouldn't for a day before.
  await pg.query(
    `update public.episodes set position_ms = 42000, changed_at = $1 where id = 'ep'`,
    [stored + 60_000],
  );
  assert.equal(Number((await pg.query(`select position_ms from public.episodes where id = 'ep'`)).rows[0].position_ms), 42000);
});

test("a small clock lead and server updates that keep changed_at are untouched", async () => {
  const pg = await db();
  const now = Date.now();
  await pg.query(insertEpisode, [USER, "ep", now + 60_000]); // a minute ahead: fine
  assert.equal(Number((await pg.query(`select changed_at from public.episodes where id = 'ep'`)).rows[0].changed_at), now + 60_000);

  // A row stored ahead before 018 (simulated with triggers off) isn't clamped by an update that doesn't change the time,
  // so the update isn't thrown away as "older".
  await pg.exec(`set session_replication_role = replica`);
  await pg.query(`update public.episodes set changed_at = $1 where id = 'ep'`, [now + 3600_000]);
  await pg.exec(`set session_replication_role = origin`);
  await pg.query(`update public.episodes set title = 'Retitled' where id = 'ep'`);
  const e = (await pg.query(`select title, changed_at from public.episodes where id = 'ep'`)).rows[0];
  assert.equal(e.title, "Retitled");
  assert.equal(Number(e.changed_at), now + 3600_000);
});

test("018 brings rows already stored far ahead back to now + 5 minutes without a new rev", async () => {
  const pg = await db();
  const now = Date.now();
  await pg.query(insertEpisode, [USER, "ep", now]);
  await pg.exec(`set session_replication_role = replica`);
  await pg.query(`update public.episodes set changed_at = $1 where id = 'ep'`, [now + 7 * 24 * 3600_000]);
  await pg.exec(`set session_replication_role = origin`);
  const revBefore = Number((await pg.query(`select rev from public.episodes where id = 'ep'`)).rows[0].rev);
  await pg.exec(sql("018_sync_clock_limit.sql")); // safe to run again
  const e = (await pg.query(`select rev, changed_at from public.episodes where id = 'ep'`)).rows[0];
  assert.equal(Number(e.rev), revBefore);
  assert.ok(Number(e.changed_at) <= Date.now() + 5 * 60_000);
  // Its triggers are back on: a new write still gets a rev.
  await pg.query(insertEpisode, [USER, "ep2", now]);
  assert.ok(Number((await pg.query(`select rev from public.episodes where id = 'ep2'`)).rows[0].rev) > revBefore);
});
