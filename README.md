# Earshot: personal podcast player

Earshot is a podcast app built for one listener and a few friends. It's a native Android app with Android Auto, plus a web player, kept in sync through Supabase. There's no app store listing and no public sign-ups: accounts are created by hand.

- **Latest release:** [v1.0.0](https://github.com/JPollack40/earshot/releases/latest). Download the APK on an Android phone and open it. The app checks for updates itself.
- **Web player:** https://jpollack40.github.io/earshot/

| Folder | What |
|---|---|
| `android/` | Android app and Android Auto: Kotlin, Jetpack Compose, Media3, Room, WorkManager |
| `web/` | Web player: React + TypeScript (Vite), hosted on GitHub Pages |
| `supabase/` | Sync database (SQL migrations), edge functions, and SQL rule tests. See `supabase/README.md` |
| `shared/test-vectors/` | Cases that both the Kotlin and TypeScript code are tested against, so the two apps follow the same rules |

---

## Features (v1.0)

**Library and discovery**
- Add podcasts by search (Podcast Index, falling back to Apple), feed URL or OPML import. You can preview a show before following it.
- **Browse**: shows picked from what you listen to, top charts by country, categories, opt-in "Popular with your friends", and a "You might like" tab on every show. "Not interested" hides a show for good.
- Pinned podcasts, search inside a podcast, and automatic feed refresh every 2 hours. The server also finds new episodes and can send a push notification.
- **Audiobooks**: DRM-free files on your phone (places and bookmarks follow the same files to another phone), and free LibriVox books found by title or author.

**Listening**
- **New Episodes → Queue** triage (swipe to queue or archive), a drag-to-reorder queue, and **Continue listening** for episodes you started but didn't queue.
- Smart playlists and rules that sort new episodes automatically.
- **Smart Speed** (shortens silences), **Voice Boost** (evens out loudness), 0.8× to 3× speed, and per-podcast settings with a "time saved" total.
- Skip lengths you choose, a sleep timer, chapters, and a short rewind after a pause.
- Downloads with auto-delete, an optional Wi-Fi-only mode, and a 10-minute streaming buffer plus cache for dead zones.

**Transcripts and AI**
- Feed transcripts when the show provides them, otherwise Deepgram on demand. Search across all transcripts.
- **Bookmarks** keep the transcript around the moment and title themselves. Export as Markdown.
- **Audiobook chapters**: transcribe the ones you pick (the cost comes first), then read and search them, or get a summary, who's who and the story so far without spoilers.
- **Ask about this episode** (answers with tappable timestamps), **find ads**, and a **Skip ad** button that also works in the car.

**Android Auto**
- Queue, New Episodes, Playlists and Podcasts tabs, a speed list, chapters, bookmark, mark played, AI sweep and Skip ad.
- Steering-wheel skip by time, and voice: "Hey Google, play the latest *show* on Earshot".

**Sync and safety**
- Email sign-in. Subscriptions, pins, queue, positions, played state, settings, bookmarks, transcripts and playlists sync between the phone and the web.
- A per-person backup file on the phone, plus a weekly encrypted server backup (`.github/workflows/server-backup.yml`).
- Stats: listening time, streaks and weekly reviews.

---

## Building

**Android** (Windows, Android Studio):
1. Clone the repo and open the **`android`** folder in Android Studio. Let Gradle sync, and don't accept plugin upgrades: versions are pinned.
2. Create `android/local.properties` with the Supabase project URL and publishable key:
   ```
   earshot.supabaseUrl=https\://<project-ref>.supabase.co
   earshot.supabaseKey=sb_publishable_...
   ```
   Without them, search falls back to Apple and sync is off.
3. Build and install with Run ▶, or `gradlew.bat assembleDebug`. Unit tests: `gradlew.bat testDebugUnitTest`. Lint: `gradlew.bat lintDebug`.
4. Push notifications need `android/app/google-services.json` from Firebase. It isn't committed, and the app works without it.
5. `gradlew.bat assembleR8test` builds the shrunk release build signed with the debug key. It installs beside the normal app as "Earshot R8 test" with a teal icon.

**Web:** in `web/`, run `npm ci`, then `npm run dev` (local), `npm test` or `npm run build`. Merging to `main` deploys it to GitHub Pages.

**Server:** apply `supabase/migrations/` in order in the SQL Editor, and deploy each function in `supabase/functions/` through the dashboard editor. Secrets and setup are in `supabase/README.md`. SQL rule tests: in `supabase/tests`, run `npm ci && npm test`.

**Checks:** every pull request runs the web, server and phone tests (`.github/workflows/checks.yml`).

**Releases:** push a tag like `v1.0.1` from `main`. GitHub Actions tests, shrinks and signs the APK and publishes a release. Signing secrets, versioning and the server backup setup are in [`RELEASES.md`](RELEASES.md).

---

## Versions (checked November 2026)

AGP 9.5.3 · Gradle 9.6.0 · Kotlin 2.4.21 (built in through AGP 9) · KSP 2.3.14 · Compose BOM 2026.11.01 ·
Media3 1.11.1 · Room 2.8.5 · WorkManager 2.12.0 · Coil 3.6.3 · React 19.3 · Vite 8.4 · TypeScript 7.0

Android versions are in `android/gradle/libs.versions.toml`, and web versions in `web/package.json`.

---

## Privacy

Earshot has no ads, no analytics and no tracking. It's run by its owner for themselves and a few
friends, and the data below is used only to make the app work. The web player has a fuller page,
"What Earshot stores about you" (`#privacy`, linked from Settings > About on the phone).

- **Podcasts:** feeds, artwork and episode audio are downloaded straight from each podcast's own
  servers (the web player fetches feeds through Earshot's `feed-proxy` function), so each host
  sees your IP address, as with any podcast app.
- **Your account and library:** sign-in, subscriptions, pins, per-show settings, queue, playback
  positions, listening history, stars, snoozes, playlists, bookmarks, transcripts, AI results, speaker names
  and each show's "Names and terms" are stored in Earshot's Supabase project so they sync between
  your phone and the web player. The owner runs that project and can see what's stored there; the
  owner console shows people, devices and crash reports.
- **Free books:** when you search for a free audiobook, the phone sends your search words to LibriVox, and a
  book you open or follow is read from LibriVox and the Internet Archive, like any podcast.
- **Friends and alerts, only if you turn them on:** the name friends see, episodes and moments you
  send or receive (with their notes, and whether they were opened or finished, if the friend allows
  it), topic alerts and the hosts or guests you follow. A send is readable only by its sender and
  recipient. "Popular with your friends" in Browse shows a show only when at least two other people
  who joined listen to it, and never says who.
- **Search, browse and links:** search terms and the podcasts you follow are sent to Podcast Index
  through Earshot's server functions, for shows and for single episodes; browse also uses Apple's
  public podcast charts. When Podcast Index isn't available, the phone asks Apple's podcast search
  directly. Adding a show or episode from a shared link (Apple, Spotify, Overcast, Pocket Casts and
  others) makes the phone open that link to find the podcast, so that service sees your IP address.
- **Transcripts and AI, only when you ask:** the episode's audio address and that show's "Names and
  terms" are sent to Deepgram, which downloads the episode and returns the transcript; the request
  asks Deepgram not to keep the audio for model training (`mip_opt_out`). Chapters, summaries, ad
  detection, mentions, muted topics, highlights, questions, bookmark titles and Browse suggestions
  send the transcript (and your question, your list of muted topics, or the names of your favourite
  shows) to Google Gemini's free tier, where Google may
  use it and human reviewers may read it.
- **Push messages:** the phone registers with Firebase Cloud Messaging so it can be told about new
  episodes, something a friend sent you, and playback moving to another device.
- **Problem reports:** crashes, "app not responding" events and reports you send from Settings go
  to Earshot's Supabase project (a report you send yourself includes a recent log, shown to you
  first). Nothing is sent to Google's crash tools.
- **Update check:** release builds ask GitHub once a day whether there's a newer release.
- **Audiobooks and articles:** books are read from files on your phone, and a shared article is
  fetched from its own site and read aloud on the phone. An article stays on that phone. If you pick a
  Deepgram voice in Settings > Articles, the article's text goes through Earshot's server to Deepgram
  to be read (with the same opt-out from model training); the server keeps neither text nor sound. For a book,
  how far you are in each file and your bookmarks (with their text, and the book's title) sync through
  your Earshot account, so another phone with the same files carries on from there; its listening
  history isn't synced. The audio of both isn't sent anywhere, with two exceptions, both for books. When you bookmark a moment in an audiobook while signed in, the phone sends the 15
  seconds either side of it (or the stretch you set, up to 3 minutes) through Earshot's server to
  Deepgram, with the same opt-out from model training, and the text that comes back goes to Google
  Gemini with the book's title for a short bookmark title. Earshot's server keeps the text only as
  part of your synced bookmark, and never the audio. And when you pick chapters of an audiobook to
  transcribe (the cost is shown first), the phone sends the sound of those chapters the same way, with
  the book's "Names and terms" if you set any. That text stays on your phone and in the backups you make
  there: it isn't synced or shared. A chapter's summary or who's who, "The story so far" and "Ask about the
  book" send the text they need, the titles and your question to Google Gemini (the free tier described
  above), and Earshot's server keeps none of it.
- **On the phone:** everything is kept in the app's private storage. Android's own device backup
  copies only Earshot's settings. The Backup option in Settings saves a file only where you choose.
- **Your choices:** export your subscriptions (OPML) and listening history (CSV), change your
  password, or delete your account and everything stored for it, from Settings > Sync on the phone
  or Account on the web. Weekly encrypted server backups keep a copy for up to 90 days.

## Disclaimer

Earshot is an unofficial personal project, provided as is. It isn't affiliated with or endorsed by
any podcast, podcast host, Apple, Google, Podcast Index, Deepgram or Supabase. Podcasts, episodes
and artwork belong to their creators; Earshot only plays what their public feeds offer.
Transcripts, chapters, summaries and ad detection are generated automatically and can be wrong.
Android and Android Auto are trademarks of Google LLC.

Release APKs are installed from outside the Play Store, at your own risk.

## License

Earshot's code is under the [MIT License](LICENSE), provided "as is", without warranty of any
kind. The Android app and web player include open-source libraries and fonts under their own
licenses; see [THIRD_PARTY_NOTICES.md](THIRD_PARTY_NOTICES.md).
