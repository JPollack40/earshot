-- Earshot row 33b (phase 18 remainder), part 2: topic alerts and Follow a person.
-- Run once in the Supabase dashboard after 023 (and after 011, which holds the shared transcript copies):
-- SQL Editor > New query > paste > Run. Safe to run again. Nothing existing is changed or removed.
--
-- 1. topic_alerts      your saved transcript searches (at most 20). Words and "quoted phrases", the same rules as
--                      Search transcripts. terms is worked out here from the query.
-- 2. topic_hits        where a new transcript of yours first matches one of your alerts: the episode, the time and
--                      the passage. Made by the transcripts_topics trigger, never by apps. You can read, tick as
--                      seen and delete your own. The new-episodes function pushes new ones to your phone (only for
--                      episodes released in the last 14 days; older ones are listed without a push).
--                      Only YOUR transcripts are scanned for YOUR alerts; nothing is shared between people.
-- 3. followed_people   host or guest names you follow (at most 30). Unfollowing removes what was found for them.
-- 4. person_episodes   their new episodes on shows you don't follow, found by the new-episodes function (Podcast
--                      Index search by person, every 6 hours per name, last 14 days). You read, dismiss and delete
--                      your own; only the function adds them.
-- 5. person_checks     the function's bookkeeping per name. No app access.

-- ------------------------------------------------------------------ 1. topic_alerts

-- Same rules as searchTerms() on the web and the phone: lower case, curly quotes made straight,
-- "quoted phrases" kept together, everything else split on spaces.
create or replace function public.topic_terms(q text) returns text[]
language sql
immutable
set search_path = ''
as $$
  select coalesce(array_agg(t order by n) filter (where t <> ''), '{}')
  from (
    select btrim(regexp_replace(replace(coalesce(m[1], m[2]), '"', ''), '\s+', ' ', 'g')) as t, row_number() over () as n
    from regexp_matches(translate(lower(coalesce(q, '')), '’‘“”', '''''""'), '"([^"]+)"|(\S+)', 'g') as m
  ) x;
$$;

create table if not exists public.topic_alerts (
  id uuid primary key default gen_random_uuid(),
  user_id uuid not null default auth.uid() references auth.users (id) on delete cascade,
  query text not null check (char_length(btrim(query)) between 2 and 80),
  terms text[] not null default '{}',
  push boolean not null default true,
  created_at timestamptz not null default now()
);
create unique index if not exists topic_alerts_query on public.topic_alerts (user_id, lower(btrim(query)));

create or replace function public.topic_alerts_check() returns trigger
language plpgsql
set search_path = ''
as $$
begin
  new.query := btrim(regexp_replace(new.query, '\s+', ' ', 'g'));
  new.terms := public.topic_terms(new.query);
  if cardinality(new.terms) = 0 then
    raise exception 'type a word or a "phrase"' using errcode = '22023';
  end if;
  if tg_op = 'INSERT' and (select count(*) from public.topic_alerts a where a.user_id = new.user_id) >= 20 then
    raise exception 'at most 20 topic alerts' using errcode = '54000';
  end if;
  return new;
end;
$$;
drop trigger if exists topic_alerts_check on public.topic_alerts;
create trigger topic_alerts_check before insert or update on public.topic_alerts
  for each row execute function public.topic_alerts_check();

alter table public.topic_alerts enable row level security;
revoke all on table public.topic_alerts from anon, authenticated;
grant select, insert, update, delete on table public.topic_alerts to authenticated;
grant select on table public.topic_alerts to service_role;
drop policy if exists "own topic alerts" on public.topic_alerts;
create policy "own topic alerts" on public.topic_alerts for all to authenticated
  using ((select auth.uid()) = user_id) with check ((select auth.uid()) = user_id);

-- ------------------------------------------------------------------ 2. topic_hits

create table if not exists public.topic_hits (
  id uuid primary key default gen_random_uuid(),
  user_id uuid not null references auth.users (id) on delete cascade,
  alert_id uuid not null references public.topic_alerts (id) on delete cascade,
  query text not null default '',
  episode_id text not null,
  start_ms bigint not null default 0,
  snippet text not null default '',
  created_at timestamptz not null default now(),
  seen boolean not null default false,
  pushed_at timestamptz,
  unique (alert_id, episode_id)
);
create index if not exists topic_hits_user on public.topic_hits (user_id, created_at desc);
create index if not exists topic_hits_unpushed on public.topic_hits (created_at) where pushed_at is null;

alter table public.topic_hits enable row level security;
revoke all on table public.topic_hits from anon, authenticated;
grant select, delete on table public.topic_hits to authenticated;
grant update (seen) on table public.topic_hits to authenticated;
grant select, update on table public.topic_hits to service_role;
drop policy if exists "own topic hits" on public.topic_hits;
create policy "own topic hits" on public.topic_hits for all to authenticated
  using ((select auth.uid()) = user_id) with check ((select auth.uid()) = user_id);

-- The first passage of [segs] that matches every term (a term may run on into the next segment, as in
-- search_transcripts), or nothing.
create or replace function public.topic_first_match(segs jsonb, terms text[])
returns table (start_ms bigint, text text)
language sql
immutable
set search_path = ''
as $$
  with s as (
    select x.n, (x.seg ->> 's')::bigint as s, x.seg ->> 't' as t,
      translate(lower(x.seg ->> 't'), '’‘“”', '''''""') as cur,
      coalesce(lead(translate(lower(x.seg ->> 't'), '’‘“”', '''''""')) over (order by x.n), '') as nxt
    from jsonb_array_elements(case when jsonb_typeof(segs) = 'array' then segs else '[]'::jsonb end) with ordinality as x(seg, n)
  )
  select s.s, s.t from s
  where cardinality(terms) > 0
    and (select bool_and(strpos(s.cur || ' ' || s.nxt, term) > 0) from unnest(terms) as term)
    and (select bool_or(strpos(s.cur || ' ' || s.nxt, term) between 1 and length(s.cur)) from unnest(terms) as term)
  order by s.n
  limit 1;
$$;

-- After a transcript of yours is saved (new, or replaced by a newer one): check it against your alerts.
-- Never makes the save fail. With 012 the person's row holds no text, so the shared copy is read.
create or replace function public.transcripts_topics() returns trigger
language plpgsql
security definer
set search_path = ''
as $$
declare
  segs jsonb;
  whole text;
  a record;
  m record;
  recent boolean;
begin
  if tg_op = 'UPDATE' and new.changed_at <= old.changed_at then
    return null;
  end if;
  if not exists (select 1 from public.topic_alerts ta where ta.user_id = new.user_id) then
    return null;
  end if;
  begin
    segs := case when jsonb_typeof(new.segments) = 'array' and jsonb_array_length(new.segments) > 0 then new.segments end;
    if segs is null then
      select e.segments into segs from public.episode_transcripts e where e.episode_id = new.episode_id;
    end if;
    if segs is null or jsonb_typeof(segs) <> 'array' or jsonb_array_length(segs) = 0 then
      return null;
    end if;
    whole := translate(lower(replace(jsonb_path_query_array(segs, '$[*].t')::text, '", "', ' ')), '’‘“”', '''''""');
    -- Only episodes released in the last 14 days get a push; older ones are listed quietly.
    select coalesce(bool_or(ep.pub_date > (extract(epoch from now()) * 1000)::bigint - 14::bigint * 24 * 3600 * 1000), false)
      into recent
      from public.episodes ep where ep.user_id = new.user_id and ep.id = new.episode_id;
    for a in select ta.id, ta.query, ta.terms, ta.push from public.topic_alerts ta where ta.user_id = new.user_id loop
      if cardinality(a.terms) = 0 then continue; end if;
      if not (select bool_and(strpos(whole, term) > 0) from unnest(a.terms) as term) then continue; end if;
      select * into m from public.topic_first_match(segs, a.terms);
      if found then
        insert into public.topic_hits (user_id, alert_id, query, episode_id, start_ms, snippet, pushed_at)
        values (new.user_id, a.id, a.query, new.episode_id, coalesce(m.start_ms, 0), left(coalesce(m.text, ''), 300),
                case when a.push and coalesce(recent, false) then null else now() end)
        on conflict (alert_id, episode_id) do nothing;
      end if;
    end loop;
  exception when others then
    raise warning 'topic alerts: %', sqlerrm; -- a transcript save never fails because of an alert
  end;
  return null;
end;
$$;
revoke all on function public.transcripts_topics() from public, anon, authenticated;

drop trigger if exists transcripts_topics on public.transcripts;
create trigger transcripts_topics after insert or update on public.transcripts
  for each row execute function public.transcripts_topics();

-- Tick hits as seen (the phone's plain HTTP client can't send PATCH, so this is a function).
create or replace function public.topic_hits_seen(p_ids uuid[]) returns void
language sql
security invoker
set search_path = ''
as $$
  update public.topic_hits set seen = true where id = any (p_ids) and user_id = (select auth.uid());
$$;
revoke all on function public.topic_hits_seen(uuid[]) from public, anon;
grant execute on function public.topic_hits_seen(uuid[]) to authenticated;

-- ------------------------------------------------------------------ 3. followed_people

create or replace function public.person_key(name text) returns text
language sql
immutable
set search_path = ''
as $$
  select lower(btrim(regexp_replace(coalesce(name, ''), '\s+', ' ', 'g')));
$$;

create table if not exists public.followed_people (
  user_id uuid not null default auth.uid() references auth.users (id) on delete cascade,
  name_key text not null,
  name text not null check (char_length(btrim(name)) between 3 and 60),
  push boolean not null default false,
  created_at timestamptz not null default now(),
  primary key (user_id, name_key)
);

create or replace function public.followed_people_check() returns trigger
language plpgsql
set search_path = ''
as $$
begin
  new.name := btrim(regexp_replace(new.name, '\s+', ' ', 'g'));
  new.name_key := public.person_key(new.name);
  if tg_op = 'INSERT' and (select count(*) from public.followed_people f where f.user_id = new.user_id) >= 30 then
    raise exception 'at most 30 people' using errcode = '54000';
  end if;
  return new;
end;
$$;
drop trigger if exists followed_people_check on public.followed_people;
create trigger followed_people_check before insert or update on public.followed_people
  for each row execute function public.followed_people_check();

alter table public.followed_people enable row level security;
revoke all on table public.followed_people from anon, authenticated;
grant select, insert, update, delete on table public.followed_people to authenticated;
grant select on table public.followed_people to service_role;
drop policy if exists "own followed people" on public.followed_people;
create policy "own followed people" on public.followed_people for all to authenticated
  using ((select auth.uid()) = user_id) with check ((select auth.uid()) = user_id);

-- ------------------------------------------------------------------ 4. person_episodes

create table if not exists public.person_episodes (
  user_id uuid not null references auth.users (id) on delete cascade,
  episode_id text not null,
  name_key text not null,
  person text not null default '',
  feed_url text not null,
  guid text not null default '',
  title text not null default '',
  podcast_title text not null default '',
  description text not null default '',
  image_url text,
  audio_url text not null default '',
  mime_type text,
  duration_ms bigint not null default 0,
  pub_date bigint not null default 0,
  found_at timestamptz not null default now(),
  dismissed boolean not null default false,
  pushed_at timestamptz,
  primary key (user_id, episode_id)
);
create index if not exists person_episodes_user on public.person_episodes (user_id, pub_date desc);

alter table public.person_episodes enable row level security;
revoke all on table public.person_episodes from anon, authenticated;
grant select, delete on table public.person_episodes to authenticated;
grant update (dismissed) on table public.person_episodes to authenticated;
grant select, insert, update, delete on table public.person_episodes to service_role;
drop policy if exists "own person episodes" on public.person_episodes;
create policy "own person episodes" on public.person_episodes for all to authenticated
  using ((select auth.uid()) = user_id) with check ((select auth.uid()) = user_id);

-- Dismiss one found episode (a function for the same reason as topic_hits_seen).
create or replace function public.person_episode_dismiss(p_episode text) returns void
language sql
security invoker
set search_path = ''
as $$
  update public.person_episodes set dismissed = true where episode_id = p_episode and user_id = (select auth.uid());
$$;
revoke all on function public.person_episode_dismiss(text) from public, anon;
grant execute on function public.person_episode_dismiss(text) to authenticated;

-- Unfollowing someone removes what was found for them.
create or replace function public.followed_people_gone() returns trigger
language plpgsql
security definer
set search_path = ''
as $$
begin
  delete from public.person_episodes pe where pe.user_id = old.user_id and pe.name_key = old.name_key;
  return null;
end;
$$;
revoke all on function public.followed_people_gone() from public, anon, authenticated;
drop trigger if exists followed_people_gone on public.followed_people;
create trigger followed_people_gone after delete on public.followed_people
  for each row execute function public.followed_people_gone();

-- ------------------------------------------------------------------ 5. person_checks

create table if not exists public.person_checks (
  name_key text primary key,
  checked_at timestamptz,
  last_error text
);
alter table public.person_checks enable row level security;
revoke all on table public.person_checks from anon, authenticated;
grant select, insert, update, delete on table public.person_checks to service_role;

notify pgrst, 'reload schema';
