// Row 33b: Send to a friend, shareable moments, speaker names (023), topic alerts and Follow a person (024),
// in an in-memory Postgres (PGlite). Run: cd supabase/tests && npm install && npm test
import { test } from "node:test";
import assert from "node:assert/strict";
import { readFileSync } from "node:fs";
import { PGlite } from "@electric-sql/pglite";

const sql = (name) => readFileSync(new URL(`../migrations/${name}`, import.meta.url), "utf8");
const A = "00000000-0000-0000-0000-00000000000a"; // Serena
const B = "00000000-0000-0000-0000-00000000000b"; // a friend
const C = "00000000-0000-0000-0000-00000000000c"; // another account

async function db() {
  const pg = new PGlite();
  await pg.exec(`
    create schema auth;
    create table auth.users (id uuid primary key);
    insert into auth.users values ('${A}'), ('${B}'), ('${C}');
    create function auth.uid() returns uuid language sql as $$ select nullif(current_setting('test.uid', true), '')::uuid $$;
    create role anon; create role authenticated; create role service_role;
    grant usage on schema public to authenticated;
    grant usage on schema auth to authenticated; -- as on Supabase
  `);
  for (const f of ["001_sync.sql", "002_transcripts_bookmarks.sql", "011_shared_transcripts.sql", "012_drop_private_transcripts.sql", "023_friends_sends.sql", "024_alerts_people.sql"]) {
    await pg.exec(sql(f));
  }
  return pg;
}

const as = (pg, user) => pg.exec(`reset role; set test.uid = '${user}'; set role authenticated`);
const asOwner = (pg) => pg.exec(`reset role; set test.uid = ''`);
const rows = async (pg, q, args = []) => (await pg.query(q, args)).rows;

const EP = JSON.stringify({ episode_id: "ep1", feed_url: "https://example.com/feed", guid: "g1", title: "Episode 1", podcast_title: "Show", audio_url: "https://example.com/1.mp3", duration_ms: 3600000 });
const optIn = async (pg, user, name) => {
  await as(pg, user);
  await pg.query(`insert into public.friend_profiles (display_name, sends_on) values ($1, true) on conflict (user_id) do update set display_name = excluded.display_name, sends_on = true`, [name]);
};
const send = (pg, to, start = 0, end = null, note = "") =>
  pg.query(`select id, recipient_id, sender_name, start_ms::int, end_ms::int, note from public.send_episode($1, $2::jsonb, $3, $4, $5)`, [to, EP, start, end, note]);

// ------------------------------------------------------------------ Send to a friend

test("friend_list shows only other opted-in people with a name, and only to someone opted in", async () => {
  const pg = await db();
  await optIn(pg, B, "Alex");
  await as(pg, C);
  await pg.query(`insert into public.friend_profiles (display_name, sends_on) values ('Casey', false)`);
  await as(pg, A);
  assert.deepEqual(await rows(pg, `select * from public.friend_list()`), [], "A hasn't opted in");
  await optIn(pg, A, "Serena");
  assert.deepEqual((await rows(pg, `select display_name from public.friend_list()`)).map((r) => r.display_name), ["Alex"]);
  // Profiles are private rows: A can't read B's directly.
  assert.equal((await rows(pg, `select count(*)::int n from public.friend_profiles`))[0].n, 1);
});

test("a send needs both opt-ins; only sender and recipient can read it", async () => {
  const pg = await db();
  await optIn(pg, A, "Serena");
  await as(pg, A);
  await assert.rejects(send(pg, B), /doesn't take sends/);
  await optIn(pg, B, "Alex");
  await as(pg, A);
  const s = (await send(pg, B, 754000, 790000, "the octopus bit")).rows[0];
  assert.equal(s.sender_name, "Serena");
  assert.equal(s.start_ms, 754000);
  assert.equal(s.end_ms, 790000);
  await assert.rejects(send(pg, A), /that's you/);

  await as(pg, B);
  assert.deepEqual((await rows(pg, `select note from public.sends`)).map((r) => r.note), ["the octopus bit"]);
  await as(pg, C);
  assert.equal((await rows(pg, `select count(*)::int n from public.sends`))[0].n, 0, "C sees nothing");
  assert.equal((await rows(pg, `select * from public.open_share($1)`, [s.id])).length, 0, "C can't open a send by id");
  // Nobody writes the table directly.
  await assert.rejects(pg.query(`insert into public.sends (sender_id, recipient_id, episode_id, feed_url) values ('${C}', '${B}', 'x', 'y')`));
  await as(pg, A);
  await assert.rejects(pg.query(`update public.sends set note = 'changed'`));
  await assert.rejects(pg.query(`delete from public.sends`));
});

test("someone who isn't opted in can't send to a friend, but can make a link", async () => {
  const pg = await db();
  await optIn(pg, B, "Alex");
  await as(pg, C);
  await assert.rejects(send(pg, B), /turn on Send to a friend/);
  const link = (await send(pg, null, 60000)).rows[0];
  assert.equal(link.recipient_id, null);
  // A link opens for any signed-in account, but can't be listed by others.
  await as(pg, A);
  assert.equal((await rows(pg, `select count(*)::int n from public.sends`))[0].n, 0);
  assert.equal((await rows(pg, `select start_ms::int from public.open_share($1)`, [link.id]))[0].start_ms, 60000);
  // Signed out: nothing.
  await pg.exec(`reset role; set test.uid = ''; set role authenticated`);
  assert.equal((await rows(pg, `select * from public.open_share($1)`, [link.id])).length, 0);
  await assert.rejects(send(pg, null), /not signed in/);
});

test("share_mark: the recipient marks opened and hides; the sender hides from Sent; others change nothing", async () => {
  const pg = await db();
  await optIn(pg, A, "Serena");
  await optIn(pg, B, "Alex");
  await as(pg, A);
  const id = (await send(pg, B)).rows[0].id;
  await as(pg, C);
  assert.equal((await rows(pg, `select public.share_mark($1, true, true) ok`, [id]))[0].ok, false);
  await as(pg, B);
  assert.equal((await rows(pg, `select public.share_mark($1, true, null) ok`, [id]))[0].ok, true);
  await pg.query(`select public.share_mark($1, null, true)`, [id]);
  await as(pg, A);
  await pg.query(`select public.share_mark($1, null, true)`, [id]);
  const r = (await rows(pg, `select opened_at is not null opened, recipient_hidden, sender_hidden from public.sends`))[0];
  assert.deepEqual(r, { opened: true, recipient_hidden: true, sender_hidden: true });
});

test("speaker names: last change wins, each person sees only their own", async () => {
  const pg = await db();
  await as(pg, A);
  await pg.query(`insert into public.speaker_names (episode_id, names, changed_at) values ('ep1', '{"spk_1":"Ezra"}', 2000)`);
  await pg.query(`insert into public.speaker_names (episode_id, names, changed_at) values ('ep1', '{"spk_1":"Old"}', 1000)
                  on conflict (user_id, episode_id) do update set names = excluded.names, changed_at = excluded.changed_at`);
  assert.deepEqual((await rows(pg, `select names from public.speaker_names`))[0].names, { spk_1: "Ezra" });
  await as(pg, B);
  assert.equal((await rows(pg, `select count(*)::int n from public.speaker_names`))[0].n, 0, "not shared between friends");
  await assert.rejects(pg.query(`insert into public.speaker_names (user_id, episode_id, names) values ('${A}', 'ep2', '{}')`));
});

// ------------------------------------------------------------------ topic alerts

const segs = (texts) => JSON.stringify(texts.map((t, i) => ({ s: i * 10000, e: i * 10000 + 9000, t })));
async function saveTranscript(pg, user, ep, texts, changedAt = 1000) {
  await as(pg, user);
  await pg.query(
    `insert into public.transcripts (episode_id, source, timed, segments, changed_at) values ($1, 'deepgram', true, $2::jsonb, $3)
     on conflict (user_id, episode_id) do update set segments = excluded.segments, changed_at = excluded.changed_at`,
    [ep, segs(texts), changedAt],
  );
}
async function addEpisode(pg, user, id, pubDate) {
  await as(pg, user);
  await pg.query(`insert into public.episodes (id, feed_url, guid, audio_url, pub_date) values ($1, 'f', $1, 'a', $2)`, [id, pubDate]);
}

test("topic_terms follows the search rules", async () => {
  const pg = await db();
  const t = (q) => rows(pg, `select public.topic_terms($1) t`, [q]).then((r) => r[0].t);
  assert.deepEqual(await t(`Octopus  "Hard Fork"  AI`), ["octopus", "hard fork", "ai"]);
  assert.deepEqual(await t(`“Sam Altman”`), ["sam altman"]);
});

test("a new transcript that mentions an alert makes one hit at the first passage, for its owner only", async () => {
  const pg = await db();
  const now = Date.now();
  await addEpisode(pg, A, "ep1", now - 2 * 86400000);
  await as(pg, A);
  await pg.query(`insert into public.topic_alerts (query) values ('"sam altman"'), ('octopus')`);
  await as(pg, B);
  await pg.query(`insert into public.topic_alerts (query) values ('octopus')`);
  await saveTranscript(pg, A, "ep1", ["Intro music", "today we talk to Sam", "Altman about the octopus", "Sam Altman again"]);
  await as(pg, A);
  const hits = await rows(pg, `select query, start_ms::int, snippet, pushed_at is null as to_push from public.topic_hits order by query`);
  assert.deepEqual(hits, [
    { query: '"sam altman"', start_ms: 10000, snippet: "today we talk to Sam", to_push: true },
    { query: "octopus", start_ms: 20000, snippet: "Altman about the octopus", to_push: true },
  ]);
  // A newer save of the same episode doesn't add a second hit.
  await saveTranscript(pg, A, "ep1", ["octopus octopus"], 2000);
  await as(pg, A);
  assert.equal((await rows(pg, `select count(*)::int n from public.topic_hits`))[0].n, 2);
  // B's alert isn't run on A's transcript, and B can't see A's hits.
  await as(pg, B);
  assert.equal((await rows(pg, `select count(*)::int n from public.topic_hits`))[0].n, 0);
  // A can tick a hit as seen, but not change anything else.
  await as(pg, A);
  const ids = (await rows(pg, `select id from public.topic_hits`)).map((r) => r.id);
  await as(pg, B);
  await pg.query(`select public.topic_hits_seen($1::uuid[])`, [ids]);
  await as(pg, A);
  assert.equal((await rows(pg, `select count(*)::int n from public.topic_hits where seen`))[0].n, 0, "B can't tick A's hits");
  await pg.query(`select public.topic_hits_seen($1::uuid[])`, [ids]);
  assert.equal((await rows(pg, `select count(*)::int n from public.topic_hits where seen`))[0].n, 2);
  await assert.rejects(pg.query(`update public.topic_hits set snippet = 'x'`));
  await assert.rejects(pg.query(`insert into public.topic_hits (user_id, alert_id, episode_id) select user_id, id, 'ep9' from public.topic_alerts limit 1`));
});

test("an old episode's hit is listed without a push; a save never fails because of alerts", async () => {
  const pg = await db();
  await addEpisode(pg, A, "old", Date.now() - 400 * 86400000);
  await as(pg, A);
  await pg.query(`insert into public.topic_alerts (query) values ('octopus')`);
  await saveTranscript(pg, A, "old", ["an octopus"]);
  await as(pg, A);
  assert.deepEqual(await rows(pg, `select pushed_at is not null as quiet from public.topic_hits`), [{ quiet: true }]);
  // Not in the library at all: still listed, quietly.
  await saveTranscript(pg, A, "unknown", ["octopus"]);
  await as(pg, A);
  assert.equal((await rows(pg, `select count(*)::int n from public.topic_hits`))[0].n, 2);
});

test("alerts: at most 20, no blank ones, no duplicates", async () => {
  const pg = await db();
  await as(pg, A);
  await assert.rejects(pg.query(`insert into public.topic_alerts (query) values ('""')`));
  for (let i = 0; i < 20; i++) await pg.query(`insert into public.topic_alerts (query) values ($1)`, [`topic ${i}`]);
  await assert.rejects(pg.query(`insert into public.topic_alerts (query) values ('one more')`), /at most 20/);
  await assert.rejects(pg.query(`insert into public.topic_alerts (query) values ('Topic  1')`));
});

// ------------------------------------------------------------------ Follow a person

test("followed people and their episodes are private; unfollowing removes what was found", async () => {
  const pg = await db();
  await as(pg, A);
  await pg.query(`insert into public.followed_people (name) values ('  Ezra   Klein ')`);
  assert.deepEqual(await rows(pg, `select name, name_key from public.followed_people`), [{ name: "Ezra Klein", name_key: "ezra klein" }]);
  await assert.rejects(pg.query(`insert into public.person_episodes (user_id, episode_id, name_key, feed_url) values ('${A}', 'e', 'ezra klein', 'f')`));
  // The function (service role) finds an episode.
  await asOwner(pg);
  await pg.query(`insert into public.person_episodes (user_id, episode_id, name_key, person, feed_url, title) values ('${A}', 'e1', 'ezra klein', 'Ezra Klein', 'f', 'Guest spot')`);
  await as(pg, B);
  assert.equal((await rows(pg, `select count(*)::int n from public.person_episodes`))[0].n, 0);
  assert.equal((await rows(pg, `select count(*)::int n from public.followed_people`))[0].n, 0);
  await as(pg, A);
  await pg.query(`select public.person_episode_dismiss('e1')`);
  assert.equal((await rows(pg, `select dismissed from public.person_episodes`))[0].dismissed, true);
  await assert.rejects(pg.query(`update public.person_episodes set title = 'x'`));
  await pg.query(`delete from public.followed_people`);
  await asOwner(pg);
  assert.equal((await rows(pg, `select count(*)::int n from public.person_episodes`))[0].n, 0);
});

test("both files can run twice", async () => {
  const pg = await db();
  await pg.exec(sql("023_friends_sends.sql"));
  await pg.exec(sql("024_alerts_people.sql"));
});
