-- Earshot row 33b (phase 18 remainder), part 1: Send to a friend, shareable moments, speaker names sync.
-- Run once in the Supabase dashboard after 017 (it doesn't need 018-022): SQL Editor > New query > paste > Run.
-- Safe to run again. Nothing existing is changed or removed.
--
-- 1. friend_profiles   one row per person: the name friends see ("From Serena") and the opt-in for Send to a
--                      friend (off until ticked, like Popular with your friends). Only your own row is readable.
-- 2. friend_list()     the people you can send to: others who opted in and set a name. Empty unless you opted in.
-- 3. sends             an episode, or a moment in it (start, optional end), with a note, sent to one friend; or,
--                      with no recipient, a link. Readable only by the sender and the recipient. A link opens only
--                      for signed-in Earshot accounts, through open_share() with its id; there is no public page
--                      and no way to list other people's links. Written only through the functions below.
-- 4. send_episode()    makes a send (or a link). Checks both opt-ins; at most 100 a day per person.
-- 5. open_share()      reads one send or link by id (a link for any signed-in account, a send only for its two people).
-- 6. share_mark()      the recipient marks a send opened or hides it; the sender hides it from Sent.
-- 7. speaker_names     the names you gave a transcript's speakers, one row per episode, synced between your own
--                      phone and web player (last change wins, like the other sync tables). Never shared.
-- The friend-push edge function (and, as a fallback, new-episodes) sends the recipient's phone a push.

-- ------------------------------------------------------------------ 1. friend_profiles

create table if not exists public.friend_profiles (
  user_id uuid primary key default auth.uid() references auth.users (id) on delete cascade,
  display_name text not null default '' check (char_length(display_name) <= 40),
  sends_on boolean not null default false,
  updated_at timestamptz not null default now()
);
alter table public.friend_profiles enable row level security;
revoke all on table public.friend_profiles from anon, authenticated;
grant select, insert, update, delete on table public.friend_profiles to authenticated;
drop policy if exists "own friend profile" on public.friend_profiles;
create policy "own friend profile" on public.friend_profiles for all to authenticated
  using ((select auth.uid()) = user_id) with check ((select auth.uid()) = user_id);

-- ------------------------------------------------------------------ 2. friend_list()

create or replace function public.friend_list()
returns table (user_id uuid, display_name text)
language sql
stable
security definer
set search_path = ''
as $$
  select f.user_id, f.display_name
  from public.friend_profiles f
  where f.sends_on
    and btrim(f.display_name) <> ''
    and f.user_id <> (select auth.uid())
    and exists (select 1 from public.friend_profiles me where me.user_id = (select auth.uid()) and me.sends_on)
  order by lower(f.display_name);
$$;
revoke all on function public.friend_list() from public, anon;
grant execute on function public.friend_list() to authenticated;

-- ------------------------------------------------------------------ 3. sends

create table if not exists public.sends (
  id uuid primary key default gen_random_uuid(),
  sender_id uuid not null references auth.users (id) on delete cascade,
  recipient_id uuid references auth.users (id) on delete cascade, -- null: a link
  sender_name text not null default '',
  -- The episode, copied in so the recipient can play it without following the show.
  episode_id text not null,
  feed_url text not null,
  guid text not null default '',
  episode_title text not null default '',
  podcast_title text not null default '',
  image_url text,
  audio_url text not null default '',
  mime_type text,
  duration_ms bigint not null default 0,
  pub_date bigint not null default 0,
  -- The moment: where to start, and for a bookmark the end of its range.
  start_ms bigint not null default 0,
  end_ms bigint,
  note text not null default '',
  created_at timestamptz not null default now(),
  opened_at timestamptz,
  recipient_hidden boolean not null default false,
  sender_hidden boolean not null default false,
  pushed_at timestamptz
);
create index if not exists sends_recipient on public.sends (recipient_id, created_at desc);
create index if not exists sends_sender on public.sends (sender_id, created_at desc);

alter table public.sends enable row level security;
revoke all on table public.sends from anon, authenticated;
grant select on table public.sends to authenticated;
grant select, update on table public.sends to service_role; -- the push functions mark pushed_at
drop policy if exists "sends of mine" on public.sends;
create policy "sends of mine" on public.sends for select to authenticated
  using ((select auth.uid()) = sender_id or (select auth.uid()) = recipient_id);

-- ------------------------------------------------------------------ 4. send_episode()

-- [p_episode] { episode_id, feed_url, guid, title, podcast_title, image_url, audio_url, mime_type, duration_ms, pub_date }.
-- [p_recipient] null makes a link.
create or replace function public.send_episode(
  p_recipient uuid,
  p_episode jsonb,
  p_start_ms bigint default 0,
  p_end_ms bigint default null,
  p_note text default ''
) returns public.sends
language plpgsql
security definer
set search_path = ''
as $$
declare
  me uuid := auth.uid();
  my_name text;
  my_on boolean;
  r public.sends;
begin
  if me is null then
    raise exception 'not signed in' using errcode = '42501';
  end if;
  if coalesce(p_episode ->> 'episode_id', '') = '' or coalesce(p_episode ->> 'feed_url', '') = '' then
    raise exception 'an episode is required' using errcode = '22023';
  end if;
  if (select count(*) from public.sends s where s.sender_id = me and s.created_at > now() - interval '1 day') >= 100 then
    raise exception 'too many sends today' using errcode = '54000';
  end if;
  select f.display_name, f.sends_on into my_name, my_on from public.friend_profiles f where f.user_id = me;
  if p_recipient is not null then
    if p_recipient = me then
      raise exception 'that''s you' using errcode = '22023';
    end if;
    if not coalesce(my_on, false) or btrim(coalesce(my_name, '')) = '' then
      raise exception 'turn on Send to a friend and set your name first' using errcode = '42501';
    end if;
    if not exists (select 1 from public.friend_profiles f where f.user_id = p_recipient and f.sends_on and btrim(f.display_name) <> '') then
      raise exception 'that person doesn''t take sends' using errcode = '42501';
    end if;
  end if;
  insert into public.sends (
    sender_id, recipient_id, sender_name, episode_id, feed_url, guid, episode_title, podcast_title, image_url,
    audio_url, mime_type, duration_ms, pub_date, start_ms, end_ms, note
  ) values (
    me, p_recipient, btrim(coalesce(my_name, '')),
    left(p_episode ->> 'episode_id', 64),
    left(p_episode ->> 'feed_url', 2000),
    left(coalesce(p_episode ->> 'guid', ''), 2000),
    left(coalesce(p_episode ->> 'title', ''), 500),
    left(coalesce(p_episode ->> 'podcast_title', ''), 300),
    nullif(left(coalesce(p_episode ->> 'image_url', ''), 2000), ''),
    left(coalesce(p_episode ->> 'audio_url', ''), 2000),
    nullif(left(coalesce(p_episode ->> 'mime_type', ''), 100), ''),
    greatest(coalesce((p_episode ->> 'duration_ms')::bigint, 0), 0),
    greatest(coalesce((p_episode ->> 'pub_date')::bigint, 0), 0),
    greatest(coalesce(p_start_ms, 0), 0),
    case when p_end_ms is not null and p_end_ms > coalesce(p_start_ms, 0) then p_end_ms end,
    left(btrim(coalesce(p_note, '')), 500)
  )
  returning * into r;
  return r;
end;
$$;
revoke all on function public.send_episode(uuid, jsonb, bigint, bigint, text) from public, anon;
grant execute on function public.send_episode(uuid, jsonb, bigint, bigint, text) to authenticated;

-- ------------------------------------------------------------------ 5. open_share()

-- A link (no recipient) opens for any signed-in account that has its id; a send only for its two people.
create or replace function public.open_share(p_id uuid)
returns setof public.sends
language sql
stable
security definer
set search_path = ''
as $$
  select s.* from public.sends s
  where s.id = p_id
    and (select auth.uid()) is not null
    and (s.recipient_id is null or s.sender_id = (select auth.uid()) or s.recipient_id = (select auth.uid()));
$$;
revoke all on function public.open_share(uuid) from public, anon;
grant execute on function public.open_share(uuid) to authenticated;

-- ------------------------------------------------------------------ 6. share_mark()

-- The recipient: [p_opened] true stamps opened_at once; [p_hidden] hides it from Sent to you (false shows it again).
-- The sender: [p_hidden] hides it from Sent. Anyone else changes nothing. Returns whether a row changed.
create or replace function public.share_mark(p_id uuid, p_opened boolean default null, p_hidden boolean default null)
returns boolean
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
  update public.sends s
     set opened_at = case when p_opened is true then coalesce(s.opened_at, now()) else s.opened_at end,
         recipient_hidden = coalesce(p_hidden, s.recipient_hidden)
   where s.id = p_id and s.recipient_id = me;
  get diagnostics n = row_count;
  if n = 0 and p_hidden is not null then
    update public.sends s set sender_hidden = p_hidden where s.id = p_id and s.sender_id = me;
    get diagnostics n = row_count;
  end if;
  return n > 0;
end;
$$;
revoke all on function public.share_mark(uuid, boolean, boolean) from public, anon;
grant execute on function public.share_mark(uuid, boolean, boolean) to authenticated;

-- ------------------------------------------------------------------ 7. speaker_names

-- names: { "spk_1": "Ezra Klein", "spk_2": "..." }. An empty object means every name was cleared.
create table if not exists public.speaker_names (
  user_id uuid not null default auth.uid() references auth.users (id) on delete cascade,
  episode_id text not null,
  names jsonb not null default '{}'::jsonb,
  changed_at bigint not null default 0,
  rev bigint not null default 0,
  primary key (user_id, episode_id)
);
create index if not exists speaker_names_rev on public.speaker_names (user_id, rev);
drop trigger if exists speaker_names_stamp on public.speaker_names;
create trigger speaker_names_stamp before insert or update on public.speaker_names
  for each row execute function public.sync_stamp();

alter table public.speaker_names enable row level security;
revoke all on table public.speaker_names from anon, authenticated;
grant select, insert, update, delete on table public.speaker_names to authenticated;
drop policy if exists "own speaker names" on public.speaker_names;
create policy "own speaker names" on public.speaker_names for all to authenticated
  using ((select auth.uid()) = user_id) with check ((select auth.uid()) = user_id);

notify pgrst, 'reload schema';
