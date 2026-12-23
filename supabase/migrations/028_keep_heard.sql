-- Earshot: a new phone can't blank what was heard. Run once in the Supabase dashboard after the earlier files:
-- SQL Editor > New query > paste > Run. Safe to run again. Needs only 001 and 009; protects every app version,
-- v1.0.0 included, as soon as it has run.
--
-- A phone signing in for the first time read every feed and uploaded the last 60 days of episodes as changed
-- "now", with nothing heard. Those rows replaced the played marks and positions stored here. Once an episode has
-- been played its last_played_at never goes back to 0 in any version ("Mark unplayed" keeps it), so a write that
-- does that comes from a device that knows nothing about the episode: the stored state stays. The kept row
-- gets a time 1 ms past the write's, so the device that sent it takes the correction at its next sync.
--
-- Not covered: an episode queued or marked played without ever being played looks the same as one deliberately
-- taken out of the queue. The app's own fix (SyncStamp) covers those.

create or replace function public.episodes_keep_heard() returns trigger
language plpgsql
set search_path = ''
as $$
begin
  if old.last_played_at > 0 and new.last_played_at = 0 and not new.played and new.position_ms = 0
     and new.changed_at >= old.changed_at then
    new.played := old.played;
    new.position_ms := old.position_ms;
    new.last_played_at := old.last_played_at;
    new.queue_position := old.queue_position;
    new.in_inbox := old.in_inbox;
    new.changed_at := new.changed_at + 1;
  end if;
  return new;
end;
$$;

-- Triggers of the same kind fire in name order, so this runs before episodes_keep_played (009) and episodes_stamp (001).
drop trigger if exists episodes_keep_heard on public.episodes;
create trigger episodes_keep_heard before update on public.episodes
  for each row execute function public.episodes_keep_heard();
