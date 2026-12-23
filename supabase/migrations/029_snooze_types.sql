-- Earshot: Snooze, and rules for trailers and bonus episodes. Run once in the Supabase dashboard after the
-- earlier files: SQL Editor > New query > paste > Run. Safe to run again. Nothing existing is changed or removed.
--
-- New synced columns, on tables that already have row level security (001_sync.sql: each account sees and
-- changes only its own rows), so no new policies are needed:
--   episodes.snoozed_until  bigint, null: out of New Episodes until this time (ms); the phone or the web
--                           player, whichever sees it first, then puts the episode back
--   podcasts.skip_types     text, null: which new trailers and bonus episodes are skipped ("none", "trailer",
--                           "bonus" or "trailer,bonus"; null = the app-wide choice)
-- Until this has been run, the phone keeps both to itself and the web player doesn't offer them.

alter table public.episodes add column if not exists snoozed_until bigint;
alter table public.podcasts add column if not exists skip_types text;
