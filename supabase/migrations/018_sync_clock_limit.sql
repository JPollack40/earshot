-- Earshot row 27 (A11): a device's clock can't win every later change. Run once in the Supabase dashboard
-- after 001-017: SQL Editor > New query > paste > Run. Safe to run again. Nothing existing is removed.
--
-- Every synced row carries changed_at (ms, the device's clock) and the newest change wins (sync_stamp, 001).
-- A phone whose clock ran hours ahead would win every later conflict until real time caught up. Now a
-- change's time is limited to the server's time plus 5 minutes when it is written; a device whose clock is a
-- little ahead is unaffected, and one far ahead keeps working (its writes land at "now + 5 minutes").
--
-- 1. sync_clamp_changed_at   trigger aa_clamp_changed_at on every synced table, named so it fires first
--                            (same-kind triggers fire in name order), before episodes_keep_played,
--                            bookmarks_keep_title, transcripts_keepbest and the *_stamp triggers compare times.
--                            An update that leaves changed_at as it was isn't touched (server jobs that
--                            don't change the time, such as 008's title retry, keep working).
-- 2. One-time tidy           rows already stored with a time more than 5 minutes ahead are brought back to
--                            now + 5 minutes, without a new rev (so no device downloads anything again).
--
-- The other half of A11 is in the apps: each pull asks again for the last few minutes of changes, so a row
-- numbered (rev) before another but committed after it is still picked up (supabase/tests/sync_overlap.test.mjs).

create or replace function public.sync_clamp_changed_at() returns trigger
language plpgsql
set search_path = ''
as $$
declare
  limit_ms bigint := (extract(epoch from clock_timestamp()) * 1000)::bigint + 5 * 60 * 1000;
begin
  if new.changed_at > limit_ms and (tg_op = 'INSERT' or new.changed_at is distinct from old.changed_at) then
    new.changed_at := limit_ms;
  end if;
  return new;
end;
$$;

do $$
declare
  t text;
  ahead boolean;
  limit_sql constant text := '(extract(epoch from clock_timestamp()) * 1000)::bigint + 5 * 60 * 1000';
begin
  foreach t in array array['podcasts', 'episodes', 'settings', 'transcripts', 'bookmarks', 'playlists', 'listens', 'episode_ai'] loop
    if to_regclass('public.' || t) is not null then
      execute format('drop trigger if exists aa_clamp_changed_at on public.%I', t);
      execute format('create trigger aa_clamp_changed_at before insert or update on public.%I
                        for each row execute function public.sync_clamp_changed_at()', t);
      -- One-time tidy, only when needed: with this table's triggers off, so the row keeps its rev and
      -- nothing else runs.
      execute format('select exists (select 1 from public.%I where changed_at > %s)', t, limit_sql) into ahead;
      if ahead then
        execute format('alter table public.%I disable trigger user', t);
        execute format('update public.%I set changed_at = %s where changed_at > %s', t, limit_sql, limit_sql);
        execute format('alter table public.%I enable trigger user', t);
      end if;
    end if;
  end loop;
end;
$$;
