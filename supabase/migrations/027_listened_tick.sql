-- Earshot row 39 (I7): the quiet "Listened" tick on a send.
-- Run once in the Supabase dashboard after 023_friends_sends.sql: SQL Editor > New query > paste > Run.
-- Safe to run again. Nothing existing is changed or removed.
--
-- When a friend finishes an episode you sent them, your Sent list shows a small tick. Only if they opted in
-- (friend_profiles.tell_finished, off until they turn it on); no push, no time shown, nothing else shared.
--
-- 1. friend_profiles.tell_finished   the recipient's opt-in ("Let senders see when I finish"). Turning it off
--                                    takes back the ticks already given.
-- 2. sends.finished_at               set once, by the recipient's own device, through share_finished().
-- 3. share_finished(ids)             the recipient marks sends finished; refused (changes nothing) unless they
--                                    opted in. Only sends to them; only once each.

-- ------------------------------------------------------------------ 1 and 2. columns

alter table public.friend_profiles add column if not exists tell_finished boolean not null default false;
alter table public.sends add column if not exists finished_at timestamptz;

-- Turning the opt-in off takes back the ticks the person already gave.
create or replace function public.friend_profiles_tell_finished_off()
returns trigger
language plpgsql
security definer
set search_path = ''
as $$
begin
  if coalesce(old.tell_finished, false) and not coalesce(new.tell_finished, false) then
    update public.sends s set finished_at = null where s.recipient_id = new.user_id and s.finished_at is not null;
  end if;
  return new;
end;
$$;
revoke all on function public.friend_profiles_tell_finished_off() from public, anon, authenticated;

drop trigger if exists friend_profiles_tell_finished_off on public.friend_profiles;
create trigger friend_profiles_tell_finished_off after update of tell_finished on public.friend_profiles
  for each row execute function public.friend_profiles_tell_finished_off();

-- ------------------------------------------------------------------ 3. share_finished()

-- [p_ids] sends to you whose episode you finished. Returns how many got their tick now (0 when you haven't
-- opted in, or they were already ticked, or they aren't yours).
create or replace function public.share_finished(p_ids uuid[])
returns integer
language plpgsql
security definer
set search_path = ''
as $$
declare
  me uuid := auth.uid();
  n int := 0;
begin
  if me is null then
    raise exception 'not signed in' using errcode = '42501';
  end if;
  if not exists (select 1 from public.friend_profiles f where f.user_id = me and f.tell_finished) then
    return 0;
  end if;
  if p_ids is null or cardinality(p_ids) = 0 then
    return 0;
  end if;
  update public.sends s
     set finished_at = now()
   where s.id = any (p_ids[1:200])
     and s.recipient_id = me
     and s.finished_at is null;
  get diagnostics n = row_count;
  return n;
end;
$$;
revoke all on function public.share_finished(uuid[]) from public, anon;
grant execute on function public.share_finished(uuid[]) to authenticated;

notify pgrst, 'reload schema';
