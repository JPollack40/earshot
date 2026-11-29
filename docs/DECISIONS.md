# Decision log

Settled product and engineering decisions, newest last, one line each. Serena confirmed every one; treat
them as settled unless she changes them. The full reasoning lives in `PROJECT_BRIEF.md` (section 1 and the
phase table). To add one: append a row with the date (or phase) and a pointer (phase, PR or brief section). To change
one: strike it through (`~~...~~`) and add the new row below, so the history stays readable.

| When | Decision | Where |
|---|---|---|
| Before phase 1 | Audience: Serena plus a few friends whose accounts she creates by hand. No app store, no public sign-ups | Brief §1 |
| Before phase 1 | Platforms: native Android (Kotlin, Compose, Media3, Room, WorkManager) with Android Auto, plus a separate React/TypeScript web player (Vite) | Brief §1 |
| Before phase 1 | Sync, accounts and server work on Supabase (Postgres with RLS on every table, edge functions; API keys stay server-side) | Brief §1 |
| Before phase 1 | Look: compact and dense, dark by default | Brief §1 |
| 2026-11-26 | Directory: Podcast Index through the `podcast-search` function; Apple's keyless search as fallback | Phase 5a |
| 2026-11-26 | Web player on GitHub Pages, deployed by Actions from `main` (public repo, so no secrets in it) | Phase 5b |
| 2026-11-26 | Everything that is Serena's syncs (subscriptions, pins, queue, positions, settings); downloads stay per device | Phase 5b |
| 2026-11-26 | Sign-in: Supabase email and password, sign-ups switched off; stay signed in per device | Phase 5b |
| 2026-11-26 | Room changes always get a real Migration: the library and pins must survive every upgrade | Phase 5b |
| 2026-11-27 | Themes: Glow (default) and Classic; per device, not synced | Phase 5c |
| 2026-11-27 | Android Auto playing screen: skip back, skip forward, Mark played only; speed is a row in the car's Queue tab; steering-wheel next/previous skip by time | Phase 5c |
| 2026-11-27 | Transcripts: the feed's own first; otherwise Deepgram Nova-3, on demand only (auto-prepare later for ticked shows) | Phase 6, 21 |
| 2026-11-27 | Bookmarks keep 60 s before to 5 s after; earbud previous/next skip by time, no bookmark on headphone taps | Phase 6 |
| 2026-11-27 | Automation rules are off until Serena sets them, never tidy queued episodes, and only the phone applies them | Phase 7 |
| 2026-11-27 | Smart playlists on phone, web and car; in Android Auto, Playlists replaces Latest (4-tab limit) | Phase 7 |
| 2026-11-27 | The phone and web open on Podcasts | Phase 7 |
| 2026-11-27 | Listening history: one synced row per stretch of listening; stretches under 5 s dropped | Phase 7 |
| Phase 16 | Releases are tag-driven (`vX.Y.Z` stable, `vX.Y.Z-beta.N` beta); the version code comes from the tag | Phase 16, `RELEASES.md` |
| Phase 18-pre | One shared copy of each transcript (`episode_transcripts`, option 2 of the transcript storage plan) instead of a private copy per person | SQL 011, 012 |
| 2026-11-29 | A Deepgram transcript always wins over a feed one (the feed's can leave out the ads); per-show "own transcript" for auto-prepare | Row 24b, SQL 017 |
| 2026-11-29 | Signing secrets live in a `release` environment that needs Serena's approval and accepts only `v*` tags; database secrets in a `backup` environment limited to `main` | Row 29 (A15) |
| 2026-11-29 | The server backup has two homes: a GitHub artifact (90 days) and a private copy outside GitHub through rclone (a year); the health check fails after 9 days without one | Row 29 (A13) |
| 2026-11-29 | Crash reports are kept 90 days and scheduled-job logs 7 days; the owner console warns at 300 MB | Row 29 (A16) |
