-- Earshot: "Mentioned in this episode". Run once in the Supabase dashboard after the earlier files:
-- SQL Editor > New query > paste > Run. Safe to run again. Nothing existing is changed or removed.
--
-- episode_ai (006_ai.sql) also accepts kind 'mentions':
--   data = { "mentions": [{ "at": ms, "name": text, "type": "book" | "film" | "person" | "place" | "podcast" | "other", "note": text }] }
-- Until this has been run the phone that asked still shows the list; it just isn't kept on the server.

alter table public.episode_ai drop constraint if exists episode_ai_kind_check;
alter table public.episode_ai add constraint episode_ai_kind_check check (kind in ('chapters', 'summary', 'ads', 'mentions'));
