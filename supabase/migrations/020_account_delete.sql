-- Earshot row 30 (I2): "Delete my account and data". Run once in the Supabase dashboard after 001-017:
-- SQL Editor > New query > paste > Run. Safe to run again. Nothing existing changes.
--
-- Every table that holds a person's rows already points at auth.users with ON DELETE CASCADE (001-017),
-- so deleting the sign-in (auth.admin deleteUser, done by the delete-account edge function) removes all
-- of them in one go. These two helpers are for that function only (service role):
--
-- 1. account_data_counts(target)    how many rows each table holds for one person, found from the
--                                   public tables' foreign keys to auth.users (so tables added later
--                                   are counted too; Supabase's own auth tables are left out),
--                                   plus any such key that does NOT cascade (expected: none). Used for
--                                   the "this deletes ..." summary and to check nothing is left after.
-- 2. account_storage_objects(target) the person's files in Supabase Storage, if any. Supabase refuses to
--                                   delete a user who owns Storage objects, so the function removes them
--                                   first. Earshot stores no files today; this keeps delete working if a
--                                   later phase does.
--
-- Shared rows that belong to nobody stay: episode_transcripts (one copy of a public episode's
-- transcript), feed_checks and browse_cache (server bookkeeping per public feed).

create or replace function public.account_data_counts(target uuid) returns jsonb
language plpgsql
security definer
set search_path = ''
as $$
declare
  r record;
  n bigint;
  tables jsonb := '{}'::jsonb;
  loose jsonb := '[]'::jsonb;
begin
  for r in
    select c.conrelid::regclass::text as tbl, a.attname::text as col, c.confdeltype as del
      from pg_catalog.pg_constraint c
      join pg_catalog.pg_attribute a on a.attrelid = c.conrelid and a.attnum = c.conkey[1]
      join pg_catalog.pg_class k on k.oid = c.conrelid
      join pg_catalog.pg_namespace s on s.oid = k.relnamespace
     where c.contype = 'f'
       and s.nspname = 'public'
       and c.confrelid = 'auth.users'::regclass
       and array_length(c.conkey, 1) = 1
     order by 1
  loop
    execute format('select count(*) from %s where %I = $1', r.tbl, r.col) into n using target;
    tables := tables || jsonb_build_object(replace(r.tbl, 'public.', ''), n);
    if r.del <> 'c' then
      loose := loose || to_jsonb(r.tbl);
    end if;
  end loop;
  return jsonb_build_object('tables', tables, 'not_cascading', loose);
end;
$$;
revoke all on function public.account_data_counts(uuid) from public, anon, authenticated;
grant execute on function public.account_data_counts(uuid) to service_role;

create or replace function public.account_storage_objects(target uuid)
returns table (bucket_id text, name text)
language plpgsql
security definer
set search_path = ''
as $$
declare
  has_owner boolean;
  has_owner_id boolean;
  cond text;
begin
  if to_regclass('storage.objects') is null then
    return;
  end if;
  select exists (select 1 from information_schema.columns where table_schema = 'storage' and table_name = 'objects' and column_name = 'owner'),
         exists (select 1 from information_schema.columns where table_schema = 'storage' and table_name = 'objects' and column_name = 'owner_id')
    into has_owner, has_owner_id;
  if has_owner and has_owner_id then
    cond := 'o.owner = $1 or o.owner_id = $1::text';
  elsif has_owner_id then
    cond := 'o.owner_id = $1::text';
  elsif has_owner then
    cond := 'o.owner = $1';
  else
    return;
  end if;
  return query execute 'select o.bucket_id::text, o.name::text from storage.objects o where ' || cond || ' order by 1, 2' using target;
end;
$$;
revoke all on function public.account_storage_objects(uuid) from public, anon, authenticated;
grant execute on function public.account_storage_objects(uuid) to service_role;
