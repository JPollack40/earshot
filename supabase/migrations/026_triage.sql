-- Earshot row 36: triage and library extras. Run once in the Supabase dashboard after the earlier files:
-- SQL Editor > New query > paste > Run. Safe to run again. Nothing existing is changed or removed.
--
-- New synced columns, on tables that already have row level security (001_sync.sql: each account
-- sees and changes only its own rows), so no new policies are needed:
--   podcasts.pin_order  int, null: her own order of the pinned shows (lower first; null = by title)
--   episodes.starred    boolean: a keep-flag; the phone never tidies a starred episode out of New
--                       Episodes and keeps its download; smart playlists can filter on it
-- Until this has been run, the phone and the web player sync without these columns (and say so in
-- their logs), so running it late loses nothing but the star and the pinned order.

alter table public.podcasts add column if not exists pin_order int;
alter table public.episodes add column if not exists starred boolean not null default false;
