# Phase 19 labs: Skip intro, Mute a topic, Highlights (handoff, 2026-12-24)

## Shipped
- A5 Skip intro, A6 Mute a topic, A7 Highlights preview, phone and web: PR #58, merged as aa31ac8.
- PR #59 (audiobook bookmarks sync later when the file couldn't be read) came in with it.
- Emulator tests retry the build tool download (a download server refused the Compose plugin twice).

## State
- Room 21 (unchanged); next free 22. SQL up to 032 run, except 012, which must wait until every friend has
  left v1.0.0; next free 033. `ai` function redeployed.
- On Serena's phone: fdee632, installed 2026-12-24 02:11 UTC. App code is the same as main at aa31ac8.
- Tests: 418 phone unit tests, web, server and emulator upgrade tests pass.
- Phone, Android Auto and listening tests: **pending** (Serena). Steps with named shows: project files,
  `phase19-labs/PHASE19_TEST_STEPS.md`.

## How it works
- **Skip intro**: no AI. `RepeatedIntro.kt` / `web/src/skipSpans.ts` compare the first 5 minutes with 12 other timed
  transcripts of the show. The repeated part must hold the show's name, or follow it within 3 s: without that rule,
  repeated ads and a stock joke counted as intros. On 86 real episodes it finds 9 (DISGRACELAND, Gom Jabbar).
- **Mute a topic / Highlights**: `ai` kinds `topics` and `highlights`, only on a tap (Find ads and the AI sweep also check
  muted topics). A feed's own `podcast:soundbite` clips are used when there are two or more (phone only, never synced).
- **A highlights preview leaves no trace**: no saved place, played mark or history. Anything new that saves the position
  must check `previewOf()` in `PlaybackService.kt` (`savePlace` in `web/src/player.ts`).

## Open issues
- The topic and highlight prompts have not been tried against real episodes yet (unverified quality).
- Decided: Skip intro may cover a content warning (three full DISGRACELAND episodes); Serena is fine with it as it is.
- A name the transcript misspells badly is missed (one Gom Jabbar episode). A show with "Code" in its name never matches
  by its full name (the word before is taken for a promo code).

## Next steps
1. Serena goes through the test steps; tune the prompts in `supabase/functions/ai/index.ts` from what she hears.
2. Next phase: audiobook transcripts and AI by chapter (its own thread).

## Files touched
- `android/.../data/ai/`: `RepeatedIntro.kt`, `MutedTopics.kt`, `Highlights.kt`, `EpisodeAiResults.kt`, `EpisodeAiStore.kt`
- `android/.../playback/`: `PlaybackService.kt`, `PlayerConnection.kt`, `PlayerButtons.kt`
- `android/.../ui/screens/`: `PhraseSkipSettings.kt`, `AiPanel.kt`, `PlayerSheet.kt`, `PlaybackControls.kt`
- `web/src/`: `skipSpans.ts`, `intro.ts`, `player.ts`, `screens/Highlights.tsx`, `screens/AiPanel.tsx`
- `supabase/`: `functions/ai/index.ts`, `migrations/032_topics_highlights.sql`, `tests/topics_highlights.test.mjs`
- `shared/test-vectors/`: `repeatedIntro.json`, `mutedTopics.json`, `highlights.json`
