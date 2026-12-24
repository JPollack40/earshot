-- Earshot: Mute a topic and the highlights preview (phase 19). Run once in the Supabase dashboard after the earlier files:
-- SQL Editor > New query > paste > Run. Safe to run again. Nothing existing is changed or removed.
--
-- episode_ai (006_ai.sql) also accepts
--   kind 'topics':     data = { "asked": [text], "topics": [{ "start": ms, "end": ms, "label": one of asked }] }
--   kind 'highlights': data = { "highlights": [{ "start": ms, "end": ms, "label": text }] }
-- Until this has been run the phone that asked still has the result; it just isn't kept on the server.

-- Needs the table to itself for a moment: gives up after 10 s instead of waiting (and holding up sync) if something is
-- using it. If it says "lock timeout", nothing has changed: run it again a minute later.
set lock_timeout = '10s';

alter table public.episode_ai drop constraint if exists episode_ai_kind_check;
alter table public.episode_ai add constraint episode_ai_kind_check
  check (kind in ('chapters', 'summary', 'ads', 'mentions', 'topics', 'highlights'));

reset lock_timeout;
