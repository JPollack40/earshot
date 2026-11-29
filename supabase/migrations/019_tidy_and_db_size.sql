-- Earshot overnight row 29 (A16): keep the tables that only grow in check, and show the database size.
-- Run once in the Supabase dashboard after 017 (and 018 if you have it): SQL Editor > New query > paste > Run.
-- Safe to run again (it replaces the schedule and the functions). Nothing a person keeps is touched.
--
-- Why: the Free plan restricts the WHOLE organisation (every request answers 402) when the average database
-- size over the billing period passes 500 MB, and shrinking afterwards does not lift it at once.
--
-- 1. tidy_old_rows()   deletes crash reports older than 90 days (public.crash_reports, rows can be ~400 KB)
--                      and scheduled-job log rows older than 7 days (cron.job_run_details: the 15-minute
--                      new-episodes job adds 96 a day and Supabase never cleans them).
--                      By hand: select public.tidy_old_rows();   (answers how many rows went)
-- 2. earshot-tidy      a pg_cron job (the same scheduler 005 uses) running tidy_old_rows() daily at 04:41 UTC.
--                      To stop it: select cron.unschedule('earshot-tidy');
-- 3. owner_db_size()   the database size and the biggest tables, for the owner console (warning at 300 MB).
--                      Refused for anyone but an owner (014).

create extension if not exists pg_cron;

create or replace function public.tidy_old_rows() returns jsonb
language plpgsql
security definer
set search_path = ''
as $$
declare
  crashes bigint := 0;
  job_log bigint := 0;
begin
  delete from public.crash_reports where created_at < now() - interval '90 days';
  get diagnostics crashes = row_count;
  if to_regclass('cron.job_run_details') is not null then
    execute 'delete from cron.job_run_details where end_time < now() - interval ''7 days''';
    get diagnostics job_log = row_count;
  end if;
  return jsonb_build_object('crash_reports', crashes, 'job_log', job_log);
end;
$$;
revoke execute on function public.tidy_old_rows() from public, anon, authenticated;

select cron.schedule('earshot-tidy', '41 4 * * *', $$ select public.tidy_old_rows(); $$);

create or replace function public.owner_db_size() returns jsonb
language plpgsql
stable
security definer
set search_path = ''
as $$
begin
  if not public.is_owner() then
    raise exception 'owners only' using errcode = '42501';
  end if;
  return jsonb_build_object(
    'bytes', pg_catalog.pg_database_size(pg_catalog.current_database()),
    'warn_bytes', 300::bigint * 1024 * 1024,
    'quota_bytes', 500::bigint * 1024 * 1024,
    'crash_reports', (select count(*) from public.crash_reports),
    'tables', coalesce((
      select jsonb_agg(jsonb_build_object('name', t.name, 'bytes', t.bytes) order by t.bytes desc)
      from (
        select n.nspname || '.' || c.relname as name, pg_catalog.pg_total_relation_size(c.oid) as bytes
        from pg_catalog.pg_class c
        join pg_catalog.pg_namespace n on n.oid = c.relnamespace
        where c.relkind in ('r', 'p', 'm')
          and n.nspname not in ('pg_catalog', 'information_schema', 'pg_toast')
        order by bytes desc
        limit 8
      ) t
    ), '[]'::jsonb)
  );
end;
$$;
revoke all on function public.owner_db_size() from public, anon;
grant execute on function public.owner_db_size() to authenticated;

notify pgrst, 'reload schema';
