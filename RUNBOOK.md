# Runbook: what to do when something goes badly wrong

One short section per disaster, then the restore rehearsal. Steps are written for Serena's Windows VM
(Git Bash) and the Supabase and GitHub dashboards. Backups: `RELEASES.md`, "Server backup". Signing key:
`RELEASES.md`, "The signing key". Never paste a password, key or connection string into a commit, an
issue or a chat.

What lives where, so you know what a loss takes with it:

| Thing | Lives in | Copies |
|---|---|---|
| Library, queue, positions, transcripts, bookmarks | Supabase database | Weekly encrypted backup (GitHub artifact 90 days + second home a year); each phone's own database and its backup file |
| Supabase project address and publishable key | `web/src/config.ts`, built into the web player and every app build | The repo |
| Edge function code | `supabase/functions/` | The repo (the dashboard keeps no history) |
| Function secrets (`DEEPGRAM_API_KEY`, `DEEPGRAM_ADMIN_KEY`, `GEMINI_API_KEY`, `GEMINI_MODEL`, `GEMINI_FALLBACK_MODEL`, `PODCASTINDEX_KEY`, `PODCASTINDEX_SECRET`, `FCM_SERVICE_ACCOUNT`, `NEW_EPISODES_SECRET`) | Supabase > Edge Functions > Secrets | Your password manager only |
| Vault entries and schedules (`005`, `019`) | Supabase database (`vault`, `cron`), not in the backup | Re-run the SQL files |
| Release signing key | VM `C:\repos\earshot-keys\` and the GitHub `release` environment | Your password manager |
| Backup passphrase, second-home config | GitHub `backup` environment | Your password manager |

## Project paused or restricted

Signs: the apps can't sync, the web player can't sign in, the daily health check fails on Podcast Index.

1. supabase.com/dashboard > the `earshot` project. A paused project shows **Restore project**: click it
   (a Free project can be restored for 90 days after pausing; it takes a few minutes). The 15-minute
   new-episodes job normally keeps the project active, so ask why it stopped.
2. If every request answers 402, the organisation passed the Free plan's database size (the average over
   the billing period, all projects together). Owner console > **Database size** shows the biggest
   tables. Delete the rehearsal project if it still exists (Project Settings > General > Delete project),
   delete old rows (crash reports, old transcripts) and wait: shrinking doesn't lift it at once. Upgrading
   to Pro for a month lifts it immediately.
3. Phones keep playing downloads meanwhile and sync again by themselves afterwards.

## Project deleted (or past 90 days paused)

Everything comes back from the backup into a new project; the address changes, so every app needs a new
build. The kill switch can't warn friends, because it lived in the lost project.

1. Create a new project (supabase.com/dashboard > **New project**), same region as before.
2. Restore the newest backup: follow "Restore rehearsal" below, steps 3 to 8, into the new project.
3. Re-run, in SQL Editor, `005_schedule_new_episodes.sql` (fill its two placeholders) and
   `019_tidy_and_db_size.sql`, so the schedules and vault entries exist again.
4. Paste every function from `supabase/functions/` (Edge Functions > Deploy a new function > Via editor,
   Verify JWT off as each file's header says) and set the function secrets from your password manager.
5. Authentication > Sign In / Providers: Email on, **Allow new users to sign up** off. URL Configuration:
   Site URL and redirect URLs as in the old project (the web player's address).
6. Put the new URL and publishable key in `web/src/config.ts` and `android/local.properties`; merge, let
   the web deploy run, then release a new app version (`release` skill). Friends install it with one tap
   only if their old build can still check for updates (it reads GitHub, not Supabase), so this works.
7. Update the `backup` environment's `SUPABASE_DB_URL` and `SUPABASE_DB_PASSWORD`, run Actions > Server
   backup > Run workflow, and check it goes green.

## Database password leaked

The apps never use it; only the backup does.

1. Supabase > Project Settings > Database > **Reset database password**. Save the new one in your password
   manager.
2. GitHub > Settings > Environments > `backup` > `SUPABASE_DB_PASSWORD` > update.
3. Actions > Server backup > Run workflow; it should go green.

## Signing key lost (or leaked)

1. Lost from the VM: restore `earshot-release.jks` and its password from your password manager to
   `C:\repos\earshot-keys\`. Nothing else changes.
2. Leaked: remove the four secrets from the `release` environment at once (so no run can use them), and
   check github.com/JPollack40/earshot/releases for a release you didn't make; delete it if there is one.
   A copy of the key alone can't reach phones: one-tap update only installs what is on this repo's
   Releases page, which needs your approval in the `release` environment.
3. Truly gone (or leaked and you want it retired): make a new key (`RELEASES.md`), put it in the `release`
   environment, release a new version. Phones can't update across keys: each person first checks
   everything is synced (Settings > Account > Sync now), uninstalls, and installs the new APK from the Releases page.
   Downloads are lost; the library comes back from sync.

## GitHub account locked

The apps and the web player keep working (they talk to Supabase; GitHub Pages stays up). Lost meanwhile:
releases, update checks find nothing new, weekly backups and the daily health check.

1. Sign in with a two-factor recovery code (kept in your password manager), or github.com/login >
   **Having problems?** > recover the account, then GitHub Support.
2. While locked out for more than a week, take a backup by hand from the VM: install the PostgreSQL 18
   command line tools (see "Restore rehearsal", step 2) and run, in Git Bash, the two `pg_dump` commands
   from `.github/workflows/server-backup.yml` with your connection string, then `gpg --symmetric` the file.
3. The second home still holds every backup up to the lock.
4. Scheduled workflows also stop by themselves after 60 days without any repository activity: if the
   health check emails stop entirely, Actions > the workflow > **Enable workflow**.

## An API key leaked

GitHub emails a secret-scanning alert when a known key format is pushed. For any key:

1. Make a new key at the provider and revoke the old one: Deepgram (console.deepgram.com > API Keys),
   Google AI Studio for Gemini (aistudio.google.com > API keys), Podcast Index (api.podcastindex.org >
   your account), Firebase (Project settings > Service accounts > new private key, then delete the old
   key in Google Cloud > IAM > Service accounts > Keys).
2. Supabase > Edge Functions > Secrets: replace the value. Functions read it on their next start.
3. Supabase secret (service role) key: Project Settings > API Keys > create a new secret key, then
   delete the leaked one. Functions get it automatically.
4. `NEW_EPISODES_SECRET`: set a new random value as the function secret and in the vault
   (`005_schedule_new_episodes.sql` header shows the `vault.update_secret` line).
5. The publishable key and project URL are public by design (they ship in every page); nothing to do.
6. If the key was committed: removing the commit doesn't help (forks and caches keep it). Revoking does.

## Phone lost

1. google.com/android/find: lock it, and erase it if it won't come back.
2. Sign the lost phone out of Earshot: Supabase > SQL Editor, with your account's email:
   `delete from auth.sessions where user_id = (select id from auth.users where email = '<your email>');`
   (it signs out every device within the hour; sign in again on the others). Then change your password:
   Supabase > Authentication > Users > your account > **Send password recovery**.
3. Remove its push registration: Table Editor > `push_devices` > delete the lost phone's row.
4. If your authenticator app was on it: sign in to GitHub and Supabase with recovery codes and set up
   two-factor again on the new phone.
5. The library is on the server; on the new phone install the latest release, sign in, and it syncs.
   Downloads and phone-only articles are lost unless you kept the phone's backup file.

## Restore rehearsal

Do this every few months, and after changing the backup. It restores the newest backup into a second
free Supabase project and signs in to it from the web player run locally, never the real app.

1. **Second project.** supabase.com/dashboard > **New project**, name `earshot-rehearsal`, same
   organisation, a generated database password (keep it in your password manager). Free accounts get two
   active projects, and the database size limit counts both together, so delete it at the end.
2. **Tools on the VM.** Git Bash already has `gpg`. For `psql`: postgresql.org/download/windows >
   the installer for version 18 > in **Select Components** tick only **Command Line Tools**. Then in Git
   Bash: `export PATH="/c/Program Files/PostgreSQL/18/bin:$PATH"` and `psql --version` (should say 18).
3. **Get the newest backup.** GitHub > Actions > Server backup > newest green run > Artifacts > download
   (or the newest file from the second home). In Git Bash, in that folder:
   ```
   unzip earshot-db-*.zip
   gpg -o earshot-db.sql.gz -d earshot-db-*.sql.gz.gpg     # asks for BACKUP_PASSPHRASE
   gunzip earshot-db.sql.gz
   ```
4. **Split it into its two parts** (accounts, Earshot's tables):
   ```
   n=$(grep -n '^-- PostgreSQL database dump$' earshot-db.sql | sed -n 2p | cut -d: -f1)
   head -n $((n-1)) earshot-db.sql > part1.sql
   tail -n +$n earshot-db.sql > part2.sql
   grep -l 'COPY auth.users' part1.sql part2.sql
   ```
   The file that last command names is the accounts part (part1 from row 29 on, part2 in older backups).
5. **Prepare the new project.** Its SQL Editor: `create extension if not exists pg_cron; create extension if not exists pg_net;`
6. **Connection.** The rehearsal project > **Connect** > **Session pooler**: copy the string, delete
   `:[YOUR-PASSWORD]`. In Git Bash: `export PGPASSWORD='<rehearsal database password>'`.
7. **Restore, accounts first:**
   ```
   psql "<session pooler string>" -f <accounts part>.sql > restore-accounts.log 2>&1
   psql "<session pooler string>" -f <tables part>.sql > restore-tables.log 2>&1
   grep -n ERROR restore-*.log
   ```
   Expected and harmless: `schema "public" already exists`. Anything else (for example a column the new
   project's `auth.users` doesn't have) goes in your notes.
8. **Check the data.** SQL Editor in both projects, compare:
   `select (select count(*) from auth.users) users, (select count(*) from public.podcasts) podcasts, (select count(*) from public.episodes) episodes, (select count(*) from public.transcripts) transcripts;`
9. **Sign in.** On the VM, in `web/`: open `src/config.ts`, temporarily put the rehearsal project's URL
   and publishable key (Project Settings > API Keys) in `SUPABASE_URL` and `SUPABASE_KEY`, then
   `npm run dev`, open the address it prints, sign in with your usual email and password. Your podcasts
   (Radiolab, Hard Fork, The Daily...) and queue should be there. Then `git checkout src/config.ts` so
   the change is never committed.
10. **Write down** what broke and how long it took (target: under an hour), then delete the rehearsal
   project: Project Settings > General > **Delete project**.
