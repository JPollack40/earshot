# Audiobooks B4: chapter transcripts and AI (handoff, 2026-12-24)

## Shipped
- Audiobook chapters can be transcribed one by one, read and searched, with AI on that text: chapter summary, who's
  who, the story so far, the last 10 minutes, and ask. Phone only. PR #60.
- The emulator upgrade test copies a file again when the emulator's connection drops.

## State
- Room 22 (new table `book_texts`, `MIGRATION_21_22`); next free 23. No SQL; next free 033, and 012 must still wait.
- Functions changed: `transcribe` (`?piece=1`) and `ai` (`segments` in the request). Serena has updated both.
- On Serena's phone since 2026-12-24 02:25 UTC, built from 3f4a66b; no app code changed after that. Library and
  The Toll were identical before and after.
- Tests: 427 phone unit tests pass, lint 0 errors; server, web and emulator tests run on the PR.
- Serena tried it and said "looks good", without saying which steps. Transcript quality, piece joins and AI answers on a
  real book are therefore **unverified in detail**. Steps: project files, `audiobooks/chapter-ai/CHAPTER_AI_TEST_STEPS.md`.

## How it works
- Nothing runs by itself. She ticks chapters, sees the price (Deepgram Nova-3, $0.0043 a minute, checked 2026-12-24;
  about 26 cents an hour, a little more when the book has Names and terms) and confirms.
- `BookAudio.kt` copies the book's own AAC or MP3 frames, up to 10 minutes or 8 MB a piece; other formats go as WAV.
- Text is kept in rows of about 10 minutes, because one row for a whole book would pass Android's 2 MB read limit.
- **Text stays on the phone**: never synced or shared. The functions store nothing for a book.
- **No spoilers**: the story so far, last 10 minutes and ask use only lines finished before her place, at most the newest
  ~230,000 characters (about 4 hours). A chapter's summary and who's who stay hidden until it is finished.

## Open issues
- Audio at the joins between pieces is sent, and paid for, twice (estimated at up to about 4%, more for WAV).
- "Export transcript" is still offered for a book.
- No ads, topics or highlights for books, on purpose. The web player shows none of this, since the text isn't synced.
- Sync doesn't bring the text to a new phone. A backup copies the whole database, so it should (restore not tried).

## Next steps
1. Fix whatever Serena notices as she uses it on more chapters.
2. Audiobookshelf (B5) only if she runs a server.

## Files touched
- `android/.../data/books/`: `BookPlan.kt`, `BookAudio.kt`, `BookTexts.kt`, `BookLibrary.kt`
- `android/.../work/BookTranscribeWorker.kt`, `ui/BookTextModel.kt`, `ui/screens/BookChaptersScreen.kt`
- `android/.../data/`: `db/` (Room 22), `transcript/Transcripts.kt`, `ai/EpisodeAiStore.kt`, `sync/Supabase.kt`
- `supabase/functions/transcribe/index.ts`, `supabase/functions/ai/index.ts`, `supabase/tests/book_chapters.test.mjs`
- `README.md` and `web/src/screens/Privacy.tsx` (privacy text), `android/tools/emulator/upgrade_test.py`
