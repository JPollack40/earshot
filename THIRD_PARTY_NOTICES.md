# Third-party notices

Earshot's own code is under the [MIT License](LICENSE). The Android APK and the web player also
include the open-source software and fonts below, each under its own license. The full text of each
license is at the link given.

Versions are pinned in `android/gradle/libs.versions.toml` and `web/package.json`.

## Android app (APK)

| Component | Copyright | License |
|---|---|---|
| AndroidX / Jetpack: Core, Activity, Lifecycle, Navigation Event, Jetpack Compose (UI, Foundation, Material 3, Material Icons), Media3 (ExoPlayer, Session, Datasource, Database), Room, WorkManager, Window | The Android Open Source Project | [Apache License 2.0](https://www.apache.org/licenses/LICENSE-2.0) |
| Kotlin standard library, kotlinx.coroutines | JetBrains s.r.o. and Kotlin contributors | [Apache License 2.0](https://www.apache.org/licenses/LICENSE-2.0) |
| Coil 3 (image loading) | Coil Contributors | [Apache License 2.0](https://www.apache.org/licenses/LICENSE-2.0) |
| OkHttp, Okio (used by Coil) | Square, Inc. | [Apache License 2.0](https://www.apache.org/licenses/LICENSE-2.0) |
| Reorderable (drag to reorder) | Calvin Liang | [Apache License 2.0](https://www.apache.org/licenses/LICENSE-2.0) |
| Firebase Cloud Messaging | Google LLC | [Apache License 2.0](https://www.apache.org/licenses/LICENSE-2.0); some Google Play services parts it pulls in are under the [Android Software Development Kit License](https://developer.android.com/studio/terms) |
| Sora font | The Sora Project Authors | [SIL Open Font License 1.1](android/third_party/Sora-OFL.txt) |

## Web player

| Component | Copyright | License |
|---|---|---|
| React, React DOM, Scheduler | Meta Platforms, Inc. and affiliates | [MIT](https://github.com/facebook/react/blob/main/LICENSE) |
| Supabase JS client (supabase-js, auth-js, postgrest-js, realtime-js, storage-js, functions-js) | Supabase | [MIT](https://github.com/supabase/supabase-js/blob/master/LICENSE) |
| Phoenix (used by realtime-js) | Chris McCord | [MIT](https://github.com/phoenixframework/phoenix/blob/main/LICENSE.md) |
| Inter font (via @fontsource-variable/inter) | The Inter Project Authors | [SIL Open Font License 1.1](https://github.com/rsms/inter/blob/master/LICENSE.txt) |
| Sora font (via @fontsource-variable/sora) | The Sora Project Authors | [SIL Open Font License 1.1](android/third_party/Sora-OFL.txt) |

Build and test tools (Gradle, the Android Gradle Plugin, KSP, Vite, TypeScript, Vitest, JUnit,
AndroidX Test, Compose UI Test, Media3 Test Utils, WorkManager Testing, Robolectric, Roborazzi, org.json) are used to build or test Earshot but aren't shipped in the APK or the web player.

## Apache License 2.0 notice

Licensed under the Apache License, Version 2.0 (the "License"); you may not use these components
except in compliance with the License. You may obtain a copy of the License at
https://www.apache.org/licenses/LICENSE-2.0. Unless required by applicable law or agreed to in
writing, software distributed under the License is distributed on an "AS IS" BASIS, WITHOUT
WARRANTIES OR CONDITIONS OF ANY KIND, either express or implied. See the License for the specific
language governing permissions and limitations under the License.

## Services

Earshot uses these services but doesn't include their code: Supabase (sync, accounts, edge
functions), Podcast Index (search, browse), Apple's podcast charts and iTunes Lookup (browse),
Deepgram (transcripts), Google Gemini (AI chapters, summaries, ad detection, questions), Firebase
Cloud Messaging (push messages), GitHub (releases and update checks, web hosting). Each has its own
terms. Podcasts, episodes and artwork belong to their creators.
