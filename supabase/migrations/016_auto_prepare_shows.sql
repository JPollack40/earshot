-- Earshot phase 21 (D4): choose which shows are auto-prepared. Run once in SQL Editor after 015. Safe to run again.
--
-- podcasts.auto_prepare: off for every show unless switched on (owner console > Auto-prepare shows).
-- The new-episodes check prepares new episodes only of shows switched on here (pinned no longer matters).
-- The phone doesn't know this column and never sends it, so syncing leaves it alone.
-- Also switches on Behind the Bastards for the owners (Serena's pick, 2026-11-28).

alter table public.podcasts add column if not exists auto_prepare boolean not null default false;

update public.podcasts
   set auto_prepare = true
 where title ilike 'Behind the Bastards%'
   and user_id in (select user_id from public.app_owners)
   and not auto_prepare;

-- What's switched on now (expect one row: Behind the Bastards).
select p.title, p.auto_prepare from public.podcasts p
 where p.auto_prepare and p.user_id in (select user_id from public.app_owners);

notify pgrst, 'reload schema';
