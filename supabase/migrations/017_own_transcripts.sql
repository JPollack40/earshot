-- Earshot: make your own transcript even when the podcast supplies one (Serena, 2026-11-29).
-- Run once in the Supabase dashboard after 016: SQL Editor > New query > paste > Run. Safe to run again.
--
-- Why: some feeds' own transcripts (Behind the Bastards) leave out the ads, and their timings come from before
-- the ads were inserted, so Find ads finds nothing. A Deepgram transcript of the actual audio has them.
--
-- 1. podcasts.own_transcript   per show, off unless ticked (owner console > Auto-prepared shows). Auto-prepare
--                              (new-episodes function) then transcribes new episodes with Deepgram even when the
--                              feed has a transcript. The phone doesn't know this column and never sends it.
--                              Switched on for Behind the Bastards for the owners.
-- 2. transcripts_keepbest      a person's transcript is never replaced by a worse one: a feed transcript saved by
--                              a phone or the web after a Deepgram one (for example the phone fetched the feed's
--                              before it heard about the Deepgram one) keeps the Deepgram text and gets a newer
--                              changed_at, so every device pulls the Deepgram one again. Runs before
--                              transcripts_stamp (triggers of the same kind fire in name order).

alter table public.podcasts add column if not exists own_transcript boolean not null default false;

update public.podcasts
   set own_transcript = true
 where title ilike 'Behind the Bastards%'
   and user_id in (select user_id from public.app_owners)
   and not own_transcript;

create or replace function public.transcripts_keep_best() returns trigger
language plpgsql
set search_path = ''
as $$
begin
  if new.changed_at >= old.changed_at
     and public.transcript_rank(new.source, new.timed) < public.transcript_rank(old.source, old.timed) then
    new.source := old.source;
    new.timed := old.timed;
    new.segments := old.segments;
    new.changed_at := new.changed_at + 1; -- newer than what the device has, so it pulls this one back
  end if;
  return new;
end;
$$;
revoke all on function public.transcripts_keep_best() from public, anon, authenticated;

drop trigger if exists transcripts_keepbest on public.transcripts;
create trigger transcripts_keepbest before update on public.transcripts
  for each row execute function public.transcripts_keep_best();

-- What's switched on now (expect one row: Behind the Bastards, both true).
select p.title, p.auto_prepare, p.own_transcript from public.podcasts p
 where (p.auto_prepare or p.own_transcript) and p.user_id in (select user_id from public.app_owners);

notify pgrst, 'reload schema';
