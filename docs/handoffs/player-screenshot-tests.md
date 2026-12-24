# Player and screenshot tests (handoff, 2026-12-24)

## Shipped (branch `claude/project-thread-q6igyr`, not merged yet)
- 13 player tests that run Media3 itself on the JVM: `PlayerRulesTest`, `SmartAudioChainTest`.
- 7 emulator tests of the real `PlaybackService` (queue, skips, buttons, errors): `PlaybackRulesTest`.
- 15 pictures of the main screens (`ScreenshotTest`), compared on every pull request.
- Fix: in the Glow theme the player sheet's title, times and skip icons were black on the dark tint.

## State
- Room 22, SQL and functions: unchanged. No phone install needed for the tests; the Glow fix is **not** on
  Serena's phone and has only been seen in the test picture.
- The emulator tests passed on this branch's first commit (run 51491088657). The pull request's own checks
  are the result for the current code.

## How it works
- Pictures are made and compared **on Linux in GitHub Actions only** (fonts differ elsewhere); local runs skip them.
- A screen changed on purpose: Actions > Checks > Run workflow on that branch, tick "Make new screenshots", pull,
  and look at the new pictures before merging. The job commits them to the branch, never to main.
- A failed comparison leaves the old/new/difference pictures in the run's `screenshot-changes` artifact.
- AndroidX keeps the first test's Application for the whole run; `forgetLastTestsApp()` clears it. Without it every
  picture shows the first test's library.
- Roborazzi is used without its Gradle plugin (system properties set in `app/build.gradle.kts`).

## Open issues
- On a 411 dp wide screen the "Earshot" title breaks over two lines ("Earsh/ot"), because seven icons share the row.
  The pictures show it as it is today; fixing it means making new ones.
- Not covered: how Smart Speed and Voice Boost sound, Android Auto's own screens, a real car, earbuds.

## Next steps
1. Media3 1.12 upgrade: run these tests first on main, then on the upgrade branch.

## Files touched
- `android/app/src/test/`: the three tests above, `screenshots/`, `resources/robolectric.properties`
- `android/app/src/androidTest/`: `PlaybackTestBase.kt` (new, shared setup), `PlaybackRulesTest.kt`, `CarPlaybackTest.kt`
- `android/app/src/main/`: `EarshotApp.kt` (now `open`), `ui/screens/PlayerSheet.kt` (text colour)
- `.github/workflows/checks.yml`, `emulator.yml`; `android/app/build.gradle.kts`; `THIRD_PARTY_NOTICES.md`; `CLAUDE.md`
