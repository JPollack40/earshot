# Earshot: notes for Claude

Earshot is Serena's personal podcast player: a native Android app with Android Auto, a React web player,
and Supabase for sync, accounts and server work. Single owner plus a few friends; no store listing.
Product decisions, phase plan, status and open issues live in **PROJECT_BRIEF.md** (in Claude project
threads, the newest `PROJECT_BRIEF-*.md` in the project files is more current). Read the part you need
there; don't copy it here. Treat its decisions as settled unless Serena changes them.

## Module map

**`android/`**: one Gradle module `app`. Code namespace `com.earshot.app`; **application ID
`com.jpollack.earshot`** (use it in every `adb` / `run-as` command).
- `EarshotApp.kt`: Application; WorkManager, crash handler, push setup.
- `playback/PlaybackService.kt`: Media3 `MediaLibraryService`: the player, media session, **Android Auto
  browse tree** (`onGetLibraryRoot` / `onGetChildren`), custom car buttons and voice search
  (`onSetMediaItems`). Also `SmartAudioChain.kt` + `VoiceBoostProcessor.kt` (Smart Speed / Voice Boost),
  `PlayerConnection.kt` (UI ↔ service), `StreamCache.kt`, `ListeningLog.kt`.
- `ui/`: `MainActivity.kt`, `AppViewModel.kt`, `screens/` (Compose screens, one file per area).
- `data/`: `Repository.kt` (the app's main API), `db/` (Room: `AppDatabase.kt` holds `VERSION` and every
  Migration, `Entities.kt`, `Daos.kt`), `sync/` (`SyncEngine.kt`, `Supabase.kt`), `feed/` (RSS, OPML,
  chapters), `ai/`, `transcript/`, `browse/`, `search/`, `stats/`, `RemoteConfig.kt` (reads `app_config`),
  `Updates.kt` + `SelfUpdate.kt` (update check, beta ring, one-tap install), `CrashReports.kt`, `Backup.kt`.
- `work/`: WorkManager workers (refresh, download, cleanup, transcribe, AI sweep, bookmark titles).
- `push/`: FCM. `res/xml/automotive_app_desc.xml` + the manifest declare the Android Auto media app.
- Build types: `debug` (Serena's phone), `release` (signed in CI), `r8test` (shrunk, installs beside as
  "Earshot R8 test"), `updatetest` (side-by-side app for one-tap update tests, see `android/tools/`),
  `emulatortest` (the app the emulator tests run in; its tests empty the library, so never move them to `debug`).
- Tests: `app/src/test/java/com/earshot/app/**` (JVM unit tests; `playback/PlayerRulesTest` and
  `SmartAudioChainTest` run Media3 itself through Robolectric, `ui/ScreenshotTest` pictures the main screens),
  `app/src/androidTest/` (emulator tests; `PlaybackRulesTest` = the queue, skips, buttons and errors in the real service).

**`web/`**: React + TypeScript (Vite), GitHub Pages. `src/main.tsx` → `App.tsx`; `store.ts` (state + sync),
`supabase.ts`, `player.ts` (audio, Smart Speed / Voice Boost approximations), `feed.ts`, `screens/`.
Tests in `web/tests/` (Vitest, mostly the shared vectors).

**`supabase/`**: `migrations/NNN_*.sql` (run by hand, in order, in the SQL Editor; RLS on every table),
`functions/<name>/index.ts` (Deno edge functions: `podcast-search`, `feed-proxy`, `transcribe`, `speak`, `ai`,
`browse`, `new-episodes`, `owner` (owner console), `handoff-push`, `friend-push`; deployed by pasting into the dashboard editor), `tests/` (sync rules in PGlite).
See `supabase/README.md`.

**`shared/test-vectors/`**: JSON cases both Kotlin and TypeScript tests run, so phone and web follow the
same rules (feed keys, keywords, mark range, playlists).

## Build, lint, test

Android builds run on Serena's desktop, jrpDesktop (`C:\Dev\earshot`; since 2026-12-23, not the old VM); the cloud
can't reach Google's SDK servers. From Git Bash there, in `android/`:

```
export JAVA_HOME="/c/Program Files/Android/Android Studio/jbr"   # if it isn't set
./gradlew assembleDebug        < /dev/null   # debug APK (2 to 6 min; ~30 min with a cold cache)
./gradlew testDebugUnitTest    < /dev/null   # unit tests (what CI runs)
./gradlew lintDebug            < /dev/null   # lint, expect 0 errors
./gradlew assembleR8test       < /dev/null   # shrunk build, installs beside the real app
```

**Always close Gradle's stdin (`< /dev/null`) when it runs from a tool or script, or it can hang.**
From PowerShell use `.\gradlew.bat ...`. `android/local.properties` (gitignored) holds the Supabase URL and
publishable key. **Builds for Serena's phone must be signed with the old VM's debug key**, or the phone refuses the
update: for the Gradle command only, set `ANDROID_USER_HOME` to `C:\Dev\earshot-move` (never replace the desktop's own
key, never commit that folder, never uninstall Earshot to get around a signature error).

Web, in `web/`: `npm ci`, `npm test`, `npm run typecheck`, `npm run build` (typecheck + Vite).
On Windows, Node may need `$env:Path = "C:\Program Files\nodejs;$env:Path"`.
Server, in `supabase/tests/`: `npm ci && npm test`.
CI (`.github/workflows/checks.yml`) runs web, server and phone unit tests on every PR, and compares the main screens
with `android/app/src/test/screenshots/` (Linux only; skipped in local runs). When a screen changes on purpose, run
Checks by hand on that branch with "Make new screenshots" ticked, pull, and look at the new pictures before merging.
`emulator.yml` runs on PRs that touch `android/`: the published v1.0.0 app, and the first audiobooks
build, each with a full made-up library, are updated to the PR's release build and nothing may change (`android/tools/emulator/upgrade_test.py`), then car
browsing and the playback rules. A Room change that alters old rows on purpose must be allowed for there.

## Rules that bite

- **AGP 9 has built-in Kotlin: never add the `org.jetbrains.kotlin.android` plugin.** Versions are pinned
  in `android/gradle/libs.versions.toml` and `web/package.json`; don't accept upgrades casually.
- **Room changes need a real Migration** (and a `VERSION` bump). The destructive fallback would wipe
  Serena's library. Her pinned podcasts and library must survive every upgrade.
- Back up the phone database before installing a build (see the `device-test` skill).
- Never use Serena's phone without her written OK in the working thread naming the step.
- The repo is public: no secrets, keys, personal data or private hostnames in commits.
- Edge functions and SQL are deployed by hand: say exactly what to paste where.
- **Licenses and privacy text stay true.** The repo is MIT (`LICENSE`). When a dependency is added or
  removed (Renovate PRs that add a new package included), update `THIRD_PARTY_NOTICES.md` in the same
  PR. When a feature sends data somewhere new (a new outside service, or new data to an existing one),
  update the Privacy section at the end of `README.md`, and `web/src/screens/Privacy.tsx` where it exists.

## Releases

Tag-driven: `vX.Y.Z` = stable, `vX.Y.Z-beta.N` = beta pre-release. CI derives the version code from the
tag (MAJOR×1,000,000 + MINOR×10,000 + PATCH×100 + n, n = beta number or 99 for stable), so there's no
manual bump. Beta ring, stable rhythm, `app_config` kill switch / `hold_version` and one-tap update are in
**RELEASES.md**. Use the `release` skill.

## Working efficiently (read this)

Long threads cost most by re-reading a big context on every tool call. Keep this thread's context small.

- **Delegate reading-heavy work to subagents** and keep only their short reports:
  - `code-reviewer`: review ONE area or diff. For a big review, run several in parallel, one per area,
    then verify each finding yourself before acting.
  - `build-doctor`: run a Gradle build / lint / tests or the web build and get back only distinct errors.
    Never pull a raw build log into the main thread.
  - `researcher`: feature ideas and best practices, returns a ranked one-page shortlist with links. Use
    it instead of running research on Fable (or any big model) in the main thread.
  - Built-in **Explore** agent: broad "where is X / how does Y flow" searches across many files.
- **Read only the files you need.** Use Grep / Glob to find the spot, then read that range, not the
  whole file. Don't re-read files you already have.
- Skills: `device-test` (phone + Android Auto DHU), `release` (cut a release), `phase-handoff`.
- **When a phase is done, run the `phase-handoff` skill and finish the thread** instead of carrying on
  into the next phase. The next thread starts from `docs/handoffs/<phase>.md`, not from this history.

## Working with Serena

- One follow-up question at a time; multiple choice with the recommended option first.
- Complete drop-in files, never fragments. Command-line git steps; no VS Code (IDE is Android Studio).
- Verify versions and APIs against official docs. Make test steps concrete (named shows and episodes),
  and always include the DHU launch commands for Android Auto steps.
- She does all communication with friends; Claude only drafts.
