# Supabase backend

Project `earshot` (ref `drdpgrdewxcquswuuzfw`). Sync, accounts and the server-side work for the Android
app and the web player.

## Migrations

`migrations/` holds the schema, in order (`001_sync.sql` to `009_sync_safety.sql`). Each was run once in
the dashboard's SQL Editor (paste the whole file, Run) and is safe to run again. `005_schedule_new_episodes.sql`
has two placeholders to fill in first (`<PROJECT_URL>` and `<CRON_SECRET>`).

Every table has row-level security (only the owner, `to authenticated`). Since 2026-10-30 Supabase no longer
exposes new tables to the Data API by itself, so **every new SQL file grants explicitly** (`grant select, insert,
… on table … to authenticated`) next to its policies, as `010_safe_updates.sql` does. Sync is "last change wins" per row:
each row carries `changed_at` and a `rev`, and a trigger rejects writes older than the stored row
(with a few exceptions in 009, such as a played episode never going back to unplayed).

## Edge functions

The files in `functions/` are the source of truth (the dashboard editor keeps no history). Deploy through
Edge Functions > the function > Code, paste the file, Deploy updates. Secrets live under Edge Functions > Secrets.

| Function | What | Secrets |
|---|---|---|
| `podcast-search` | Podcast Index search for the Add screen, and (row 38) one feed by id for podcastindex.org links (`?feedid=`) | `PODCASTINDEX_KEY`, `PODCASTINDEX_SECRET` |
| `feed-proxy` | Fetches feeds and chapters for the web player (browsers can't read most feeds directly) | none |
| `transcribe` | Transcribes an episode on demand with Deepgram Nova-3 (row 33: the show's Names and terms go as `keyterm`s; `mip_opt_out=true`) | `DEEPGRAM_API_KEY` |
| `speak` | Reads a shared article aloud, a paragraph at a time, with Deepgram Aura-2; only when a Deepgram voice is picked in the phone's Settings > Articles. Stores nothing | `DEEPGRAM_API_KEY` |
| `ai` | Gemini from the transcript: summary, chapters, ads, mentions, muted topics, highlights, Ask about this episode, bookmark titles | `GEMINI_API_KEY`, optional `GEMINI_MODEL`, `GEMINI_FALLBACK_MODEL` |
| `browse` | The Browse page, categories and "You might like" | Podcast Index and Gemini keys |
| `new-episodes` | Runs every 15 minutes (pg_cron): new episodes for every subscribed feed, push notifications, leftover bookmark titles; row 33b: followed people's new episodes (Podcast Index by person) and the pushes for topic alerts, followed people and missed sends | Podcast Index and Gemini keys, `FCM_SERVICE_ACCOUNT`, `NEW_EPISODES_SECRET` |
| `handoff-push` | Phase 20: tells your phones another device took playback | `FCM_SERVICE_ACCOUNT` |
| `friend-push` | Row 33b: pushes a send to the friend's phone right away (only the sender can ask, once per send) | `FCM_SERVICE_ACCOUNT` |
| `delete-account` | Row 30: "Delete my account" (self-service from phone and web, and per friend from the owner console; typed DELETE; owner accounts refused). Needs `020_account_delete.sql`. Verify JWT off | none (service key provided by Supabase) |

### Phase 16: switches and keys

- `app_config` (010): Serena's switches, read by `ai`, `transcribe`, `speak` (with `transcribe`'s switch), `browse` and `new-episodes` on every call.
  `gemini_model` / `gemini_fallback_model` there win over the secrets. With nothing set, the fallback model is
  `gemini-3.5-flash-lite` (`gemini-3.1-flash-lite` shuts down from 2027-05-07).
- **Verify JWT is off** for `ai`, `transcribe`, `speak`, `browse`, `feed-proxy`, `podcast-search`, `new-episodes`, `handoff-push`
  and `friend-push`.
  The built-in check only understands the legacy JWT keys; each function checks the sign-in (or its secret)
  itself.
- No function accepts the legacy `anon` / `service_role` keys from callers any more. `browse` and `new-episodes`
  use the new secret key (`SUPABASE_SECRET_KEYS`, provided by Supabase once a secret key exists under Project
  Settings > API Keys) and fall back to the legacy service_role key only when there is none, so check a secret
  key exists before deactivating the legacy keys.

### Row 33b: friends, links, topic alerts, people, speaker names

- `023_friends_sends.sql`: `friend_profiles` (opt-in and the name friends see), `sends` (episodes and moments sent
  to a friend, or links with no recipient; readable only by sender and recipient, written only through
  `send_episode()` / `share_mark()`; a link is read with `open_share(id)` by any signed-in account, never listed),
  `friend_list()`, and `speaker_names` (synced between your own devices like the other sync tables).
- `024_alerts_people.sql`: `topic_alerts` / `topic_hits` (a trigger on `transcripts` checks each new transcript
  against its owner's own alerts), `followed_people` / `person_episodes` (filled by `new-episodes`) and
  `person_checks` (service role only).
- Tests: `tests/friends_alerts.test.mjs`.

### Row 39: the Listened tick

- `027_listened_tick.sql` (after 023): `friend_profiles.tell_finished` (the recipient's opt-in, off by default;
  turning it off clears the ticks they gave) and `sends.finished_at`, set only by the recipient through
  `share_finished(ids)`, and only when they opted in. The sender sees a tick; no push.
- Tests: `tests/listened_tick.test.mjs`.

### 028: a new phone can't blank what was heard

- `028_keep_heard.sql` (needs only 001 and 009): a write with no listening state never replaces a row that has been
  played. Protects v1.0.0 phones too, which upload such rows at their first sync. Tests: `tests/keep_heard.test.mjs`.

### 029: Snooze, trailers and bonus episodes

- `029_snooze_types.sql`: `episodes.snoozed_until` and `podcasts.skip_types`. Until it has been run the phone keeps
  both to itself and the web player doesn't offer Snooze. Tests: `tests/snooze.test.mjs`.

### 030: Mentioned in this episode

- `030_ai_mentions.sql`: `episode_ai` accepts kind `mentions`, made by the `ai` function (deploy it again). A name is
  kept only when it is in the transcript near its time. Tests: `tests/mentions.test.mjs`.

### 032: Muted topics and highlights

- `032_topics_highlights.sql`: `episode_ai` accepts kinds `topics` and `highlights`, made by the `ai` function (deploy
  it again). Both are made only when asked for; until 032 has run they stay on the device that asked.

## Tests

`tests/` checks the sync rules in an in-memory Postgres (PGlite), no Supabase project needed:

```
cd supabase/tests
npm install
npm test
```

## Backups

A GitHub Actions workflow dumps and encrypts the database every Monday; see "Server backup" in
[RELEASES.md](../RELEASES.md).
