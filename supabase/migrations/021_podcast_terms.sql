-- Earshot row 33 (E1, E2): transcript spelling. Run once in the Supabase dashboard (needs only 001):
-- SQL Editor > New query > paste > Run. Safe to run again. Nothing existing changes.
--
-- podcast_terms: one row per person and show (by feed address), synced like playlists (changed_at
-- decides, every accepted write gets a new rev from sync_rev, see 001_sync.sql).
--   terms  the show's "Names and terms" list, sent to Deepgram as key terms when one of its episodes is
--          transcribed: ["Kevin Roose", "Casey Newton", "Hard Fork"]. null = never edited, so each device
--          uses the list it suggests from the show's title, author and hosts.
--   fixes  word fixes, applied when a transcript is shown: [{"from": "Ruse", "to": "Roose"}].
-- Each person's lists are their own (never shared with friends).

create table if not exists public.podcast_terms (
  user_id uuid not null default auth.uid() references auth.users (id) on delete cascade,
  feed_url text not null,
  terms jsonb,
  fixes jsonb not null default '[]'::jsonb,
  changed_at bigint not null default 0,
  rev bigint not null default 0,
  primary key (user_id, feed_url),
  constraint podcast_terms_terms_array check (terms is null or jsonb_typeof(terms) = 'array'),
  constraint podcast_terms_fixes_array check (jsonb_typeof(fixes) = 'array'),
  constraint podcast_terms_size check (pg_column_size(coalesce(terms, '[]'::jsonb)) + pg_column_size(fixes) < 65536)
);

create index if not exists podcast_terms_rev on public.podcast_terms (user_id, rev);

drop trigger if exists podcast_terms_stamp on public.podcast_terms;
create trigger podcast_terms_stamp before insert or update on public.podcast_terms
  for each row execute function public.sync_stamp();

alter table public.podcast_terms enable row level security;
revoke all on table public.podcast_terms from anon, authenticated;
grant select, insert, update, delete on table public.podcast_terms to authenticated;

drop policy if exists "own podcast terms" on public.podcast_terms;
create policy "own podcast terms" on public.podcast_terms for all to authenticated
  using ((select auth.uid()) = user_id) with check ((select auth.uid()) = user_id);
