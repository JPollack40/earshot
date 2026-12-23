-- Earshot: audiobook places and bookmarks between phones. Run once in the Supabase dashboard after the earlier
-- files: SQL Editor > New query > paste > Run. Safe to run again. Nothing existing is changed or removed.
--
-- 1. book_parts: how far each audiobook file has been played, one row per file and person. part_key is made on
--    the phone from the file's name and size, so two phones with the same file share one place. The audio, the
--    file's address on the phone and the book's name are not stored here.
-- 2. bookmarks.quote: the words of an audiobook bookmark (a podcast bookmark quotes its transcript instead).
--
-- Same rules as 001_sync.sql: the newest changed_at wins, and each account sees and changes only its own rows.
-- Until this has been run, audiobook places and bookmarks stay on the phone they were made on.

create table if not exists public.book_parts (
  user_id uuid not null default auth.uid() references auth.users (id) on delete cascade,
  part_key text not null,
  position_ms bigint not null default 0,
  duration_ms bigint not null default 0,
  played boolean not null default false,
  last_played_at bigint not null default 0,
  changed_at bigint not null default 0,
  rev bigint not null default 0,
  primary key (user_id, part_key)
);
create index if not exists book_parts_rev on public.book_parts (user_id, rev);

drop trigger if exists book_parts_stamp on public.book_parts;
create trigger book_parts_stamp before insert or update on public.book_parts
  for each row execute function public.sync_stamp();

alter table public.book_parts enable row level security;
revoke all on table public.book_parts from anon, authenticated;
grant select, insert, update, delete on table public.book_parts to authenticated;

drop policy if exists "own book parts" on public.book_parts;
create policy "own book parts" on public.book_parts for all to authenticated
  using ((select auth.uid()) = user_id) with check ((select auth.uid()) = user_id);

alter table public.bookmarks add column if not exists quote text;
