package com.earshot.app.ui

import androidx.core.content.edit
import android.app.Application
import android.net.Uri
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateListOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import android.util.Log
import androidx.compose.runtime.mutableIntStateOf
import com.earshot.app.EarshotApp
import com.earshot.app.data.ImportStatus
import com.earshot.app.data.PlaybackDefaults
import com.earshot.app.data.PlaybackPrefs
import com.earshot.app.data.Handoff
import com.earshot.app.data.Settings
import com.earshot.app.playback.OutputProfiles
import com.earshot.app.data.SleepSchedule
import com.earshot.app.data.TimeSaved
import com.earshot.app.data.TidyDefaults
import com.earshot.app.data.PlaylistFilters
import com.earshot.app.data.db.Playlist
import com.earshot.app.data.db.Podcast
import com.earshot.app.data.db.EpisodeWithPodcast
import com.earshot.app.data.db.Bookmark
import com.earshot.app.data.transcript.LoadedTranscript
import com.earshot.app.data.transcript.TranscribeState
import com.earshot.app.data.transcript.TranscriptHit
import com.earshot.app.data.feed.Chapter
import com.earshot.app.data.ai.AdSkip
import com.earshot.app.data.ai.AdSpan
import com.earshot.app.data.ai.AiKinds
import com.earshot.app.data.ai.EpisodeAiState
import com.earshot.app.data.search.Directory
import com.earshot.app.data.search.SearchSource
import com.earshot.app.data.search.SearchResult
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.Job
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.receiveAsFlow
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.flatMapLatest
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.mapLatest
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.coroutines.flow.first
import com.earshot.app.data.LibraryCheckup.Kind as K

sealed interface Screen {
    data object Library : Screen
    data class PodcastDetail(val podcastId: Long) : Screen
    data object Add : Screen
    data object Settings : Screen
    /** An episode's transcript; [focusMs] scrolls to and highlights a moment (from search). */
    data class TranscriptView(val episodeId: String, val focusMs: Long? = null) : Screen
    data object Bookmarks : Screen
    data object TranscriptSearch : Screen
    /** A smart playlist's episodes (phase 7). */
    data class PlaylistDetail(val playlistId: String) : Screen
    /** "Set up for your car" (phase 9): getting Earshot into Android Auto. */
    data object CarSetup : Screen
    /** Listening stats (Stats phase). */
    data object Stats : Screen
    /** Row 34 (D2): Recently played. */
    data object RecentlyPlayed : Screen
    /** Phase 13: a Browse row's "See all", or one category's shows (see [BrowseModel.list]). */
    data object BrowseList : Screen
    /** Phase 13: every category. */
    data object BrowseCategories : Screen
    /** Phase 13: Browse settings. */
    data object BrowseSettings : Screen
    /** A week, month or year in review, for the calendar period starting at [from]. */
    data class StatsReview(val kind: com.earshot.app.data.stats.ReviewKind, val from: Long) : Screen
    /** Row 35 (D1): everything Earshot did without a tap, with Undo (Settings > Automation > Activity). */
    data object Activity : Screen
    /** Audiobooks phase 1: one book's page. */
    data class BookDetail(val podcastId: Long) : Screen
    /** Audiobooks B4: a book's chapters, to transcribe and read about. */
    data class BookChapters(val podcastId: Long) : Screen
    /** Row 33b: Sent to you, Sent, topic alerts, people you follow. */
    data object ForYou : Screen
    /** Row 32 (D3): the one search field. */
    data object GlobalSearch : Screen
    data object FreeBooks : Screen // LibriVox
}

/** Library tabs. Phase 7: Playlists added; the app opens on Podcasts. Phase 13: Browse replaced Latest. */
object Tabs {
    const val QUEUE = 0
    const val NEW = 1
    const val BROWSE = 2
    const val PLAYLISTS = 3
    const val PODCASTS = 4
    /** Audiobooks phase 1. */
    const val BOOKS = 5
    val NAMES = listOf("Queue", "New Episodes", "Browse", "Playlists", "Podcasts", "Books")
}

/** A Markdown file to hand to the share sheet. */
data class ShareRequest(val fileName: String, val markdown: String)

@OptIn(ExperimentalCoroutinesApi::class)
class AppViewModel(application: Application) : AndroidViewModel(application) {
    private val app = application as EarshotApp
    val repo = app.repository
    val player = app.player

    // ---- Navigation (simple back stack; no nav library needed yet) ----
    val backStack = mutableStateListOf<Screen>(Screen.Library)
    var showPlayer by mutableStateOf(false)

    /** Library tab (see [Tabs]); opens on Podcasts. Kept here so Glow's bottom bar can switch it. */
    var libraryTab by mutableIntStateOf(Tabs.PODCASTS)

    /** Glow's bottom bar: go back to the library on [tab], closing any pages on top (previews close as usual). */
    fun showTab(tab: Int) {
        libraryTab = tab
        if (twoPanesShowing) return // the page beside the library stays open
        while (backStack.size > 1) back()
    }

    /** Fold layouts: the library is on the left and pages open on the right. */
    var twoPanesShowing = false

    /** The last touch was in the library pane, so what it opens replaces the page on the right. */
    var touchedLibraryPane = false

    fun navigate(screen: Screen) {
        if (twoPanesShowing && touchedLibraryPane) while (backStack.size > 1) back()
        backStack.add(screen)
    }

    /**
     * Opens a podcast's page from anywhere its name or artwork shows (phase 7). Closes the player
     * sheet. A podcast kept only for queued episodes opens as a preview, so all its episodes show.
     */
    fun openPodcastPage(podcastId: Long) {
        showPlayer = false
        if (backStack.lastOrNull() == Screen.PodcastDetail(podcastId)) return
        viewModelScope.launch {
            val p = repo.podcasts.get(podcastId) ?: return@launch
            if (p.subscribed) navigate(Screen.PodcastDetail(podcastId)) else openPodcast(p.feedUrl)
        }
    }

    /** "Find this podcast": the search page, already filled in. */
    fun findShow(name: String) {
        showPlayer = false
        globalSearch.onQuery(name)
        navigate(Screen.GlobalSearch)
    }

    /** The same, by feed address (bookmarks and transcripts keep only the feed). */
    fun openPodcastByFeed(feedUrl: String) {
        if (feedUrl.isBlank()) return
        showPlayer = false
        viewModelScope.launch {
            val p = repo.findPodcast(feedUrl)
            if (p != null && p.subscribed) openPodcastPage(p.id) else openPodcast(feedUrl)
        }
    }

    fun back(): Boolean {
        if (backStack.size <= 1) return false
        val left = backStack.removeAt(backStack.lastIndex)
        sheetEpisodeId = null
        // Leaving a previewed podcast without subscribing: keep only what was queued or is playing.
        if (left is Screen.PodcastDetail && left !in backStack) {
            viewModelScope.launch { repo.closePreview(left.podcastId, keepId = nowPlaying.value.episodeId) }
        }
        return true
    }

    /** Phase 13: Browse Podcasts. */
    val browse = BrowseModel(app, viewModelScope) { say(it) }

    /** Row 33b: Send to a friend, links, topic alerts and Follow a person. */
    val forYou = ForYouModel(app, viewModelScope) { say(it) }

    // ---- Row 39: Settings > Labs (Serena only, both off by default) ----

    /** Labs shows on debug builds and for an owner account (checked on the server once the app opens). */
    val labsOwner: StateFlow<Boolean> = com.earshot.app.data.labs.Labs.owner(app)

    /** J2: "You skipped 12:10 to 14:05. Was that an ad?", waiting since an episode finished. */
    val adQuestion: StateFlow<com.earshot.app.data.labs.AdQuestion?> = com.earshot.app.data.labs.AdQuestions.waiting(app)

    /** J2: every ad she marked (Settings > Labs shows the count and the per-show hints). */
    val markedAds: StateFlow<List<com.earshot.app.data.labs.MarkedAd>> = com.earshot.app.data.labs.AdQuestions.markedAds(app)

    fun answerAdQuestion(q: com.earshot.app.data.labs.AdQuestion, wasAd: Boolean) {
        com.earshot.app.data.labs.AdQuestions.answer(app, q, wasAd)
        if (wasAd) say("Marked as an ad: it's skipped like a found ad from now on")
    }

    fun forgetMarkedAds() {
        com.earshot.app.data.labs.AdQuestions.forgetMarked(app)
        say("Forgot the ads you marked")
    }

    /** J5: the level memory suggestion on screen, with its text. */
    var levelSuggestion by mutableStateOf<Pair<com.earshot.app.data.labs.LevelSuggestion, String>?>(null)
        private set

    /** J5: looks for a suggestion (at most one a month). Called when the app opens. */
    fun checkLevelMemory() {
        val lm = com.earshot.app.data.labs.LevelMemory
        if (levelSuggestion != null || !com.earshot.app.data.labs.Labs.on(app, com.earshot.app.data.labs.Labs.LEVEL_MEMORY)) return
        viewModelScope.launch {
            try {
                val podcasts = repo.podcasts.getAll()
                val own = podcasts.filter { it.speed != null || it.smartSpeed != null || it.voiceBoost != null }.map { it.id }.toSet()
                val ownBoost = podcasts.filter { it.voiceBoost == true }.map { it.id }.toSet()
                val car = com.earshot.app.playback.OutputProfiles.apply(
                    Settings.playbackDefaults(app).value,
                    com.earshot.app.playback.OutputProfiles.enabled(app).value,
                    com.earshot.app.playback.OutputProfiles.profiles(app).value,
                    com.earshot.app.playback.Output.CAR,
                )
                val s = lm.suggest(
                    lm.samples(app), System.currentTimeMillis(), lm.lastSuggestedAt(app), lm.declined(app),
                    com.earshot.app.playback.AudioProfile(car.speed, car.smartSpeed, car.voiceBoost), own, ownBoost,
                ) ?: return@launch
                val title = when (s) {
                    is com.earshot.app.data.labs.LevelSuggestion.ShowSettings -> podcasts.firstOrNull { it.id == s.podcastId }?.title
                    is com.earshot.app.data.labs.LevelSuggestion.ShowLouder -> podcasts.firstOrNull { it.id == s.podcastId }?.title
                    else -> ""
                } ?: return@launch // the show is gone
                lm.shown(app)
                levelSuggestion = s to lm.text(s, title, com.earshot.app.playback.OutputProfiles.enabled(app).value)
            } catch (e: kotlinx.coroutines.CancellationException) {
                throw e
            } catch (e: Exception) {
                android.util.Log.w("Earshot", "Level memory: couldn't check", e)
            }
        }
    }

    /** J5: Yes applies the suggestion (and only then); No means never this one again; Not now just closes it. */
    fun answerLevel(yes: Boolean?) {
        val (s, _) = levelSuggestion ?: return
        levelSuggestion = null
        val lm = com.earshot.app.data.labs.LevelMemory
        when (yes) {
            null -> Unit
            false -> lm.decline(app, s)
            true -> when (s) {
                is com.earshot.app.data.labs.LevelSuggestion.CarProfile -> {
                    val op = com.earshot.app.playback.OutputProfiles
                    op.setProfile(app, com.earshot.app.playback.Output.CAR, s.profile)
                    if (!op.enabled(app).value) op.setEnabled(app, true)
                    say("Car profile set: ${lm.describe(s.profile)}")
                }
                is com.earshot.app.data.labs.LevelSuggestion.ShowSettings -> {
                    updatePodcastPlayback(s.podcastId) { it.copy(speed = s.profile.speed, smartSpeed = s.profile.smartSpeed, voiceBoost = s.profile.voiceBoost) }
                    say("Saved as that show's own setting")
                }
                is com.earshot.app.data.labs.LevelSuggestion.ShowLouder -> {
                    updatePodcastPlayback(s.podcastId) { it.copy(voiceBoost = true) }
                    say("Voice Boost on for that show")
                }
            }
        }
    }

    /** Debug builds: three weeks of made-up level history, so the J5 suggestion can be tried now. */
    fun fakeLevelHistory() {
        viewModelScope.launch {
            val shows = repo.podcasts.getAll().filter { it.subscribed }
            if (shows.size < 2) {
                say("Follow at least two shows first")
                return@launch
            }
            com.earshot.app.data.labs.LevelMemory.fakeHistory(app, shows[0].id, shows[1].id)
            levelSuggestion = null
            say("Added 3 weeks of made-up history (${shows[0].title} louder, at 1.5×)")
            checkLevelMemory()
        }
    }

    /** Row 33b: an Earshot link (?share=<id>) opened in the app: show it on Friends and alerts. */
    fun openShareLink(id: String) {
        navigate(Screen.ForYou)
        forYou.openLink(id)
    }

    /** Row 33b: a topic alert notification's Play: the episode at the moment its transcript mentions the topic. */
    fun playTopicHit(episodeId: String, startMs: Long) {
        viewModelScope.launch {
            var item = repo.episodes.getWithPodcast(episodeId)
            if (item == null) {
                app.sync.sync("topic alert")
                item = repo.episodes.getWithPodcast(episodeId)
            }
            if (item == null) say("That episode isn't on this phone yet. Try again in a moment.")
            else {
                player.playAt(item, startMs)
                showPlayer = true
            }
        }
    }

    // ---- Row 32 (D3/D4): one search field ----
    val globalSearch = GlobalSearchModel(app, viewModelScope)

    /** The episode whose detail sheet shows over any screen (search results open it). */
    var sheetEpisodeId by mutableStateOf<String?>(null)

    /** A Settings group to show on its own when Settings next opens (a setting found by search). */
    var settingsFocus: String? = null

    fun openSetting(entry: SettingEntry) {
        when (val t = entry.target) {
            is SettingTarget.Group -> {
                settingsFocus = t.name
                navigate(Screen.Settings)
            }
            is SettingTarget.Page -> navigate(t.screen)
            is SettingTarget.LibraryTab -> showTab(t.tab)
        }
    }

    /**
     * D4: an episode of a show she doesn't follow. Opens the show's page as a preview (nothing is
     * subscribed) with that episode's sheet on top, so she can play or queue it from there.
     */
    fun openDirectoryEpisode(ep: com.earshot.app.data.search.DirectoryEpisode) {
        if (openingUrl != null) return
        viewModelScope.launch {
            openingUrl = ep.feedUrl
            try {
                val podcast = repo.preview(ep.feedUrl)
                navigate(Screen.PodcastDetail(podcast.id))
                val found = repo.episodes.getWithPodcast(com.earshot.app.data.Repository.episodeId(podcast.feedUrl, ep.guid))
                    ?: repo.episodes.getForPodcast(podcast.id, 5000).firstOrNull {
                        it.episode.audioUrl == ep.audioUrl || it.episode.title.equals(ep.title, ignoreCase = true)
                    }
                if (found != null) sheetEpisodeId = found.episode.id else say("Couldn't find that episode in the show's feed any more")
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                say("Couldn't open that podcast: ${e.message}")
            } finally {
                openingUrl = null
            }
        }
    }

    /** Row 38: links coming in (Add by link, subscribe links, OPML files, earshot:// links) and their confirm sheet. */
    val links = LinkModel(this, app, viewModelScope) { say(it) }

    // ---- Data ----
    val library = repo.observeLibrary().stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), emptyList())
    val inbox = repo.observeInbox().stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), emptyList())
    val snoozed = repo.observeSnoozed().stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), emptyList())
    val queue = repo.observeQueue().stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), emptyList())
    /** Phase 13: started, unfinished episodes that aren't queued (top of the Queue tab). */
    val continueListening = repo.episodes.observeContinue(20).stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), emptyList())
    val nowPlaying = player.state
    val sleepTimer = player.sleepTimer

    val currentEpisode: StateFlow<EpisodeWithPodcast?> = player.state
        .map { it.episodeId }
        .distinctUntilChanged()
        .flatMapLatest { id -> if (id == null) flowOf(null) else repo.observeEpisode(id) }
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), null)

    /** The playing episode's chapters: from the feed, the audio file or the transcript (phase 10). */
    val chapters: StateFlow<List<Chapter>> = currentEpisode
        .map { it?.episode }
        .distinctUntilChanged { a, b -> a?.id == b?.id && a?.chaptersUrl == b?.chaptersUrl }
        // Phase 11: loaded again when chapters are generated for it.
        .combine(app.chapters.changes) { ep, _ -> ep }
        .mapLatest { ep -> if (ep == null) emptyList() else app.chapters.load(ep) }
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), emptyList())

    // ---- Phase 11: AI from transcripts ----

    /** Chapters, summary and ads made for the playing episode so far. */
    val ai: StateFlow<EpisodeAiState> = currentEpisode
        .map { it?.episode?.id }
        .distinctUntilChanged()
        .flatMapLatest { id -> if (id == null) flowOf(EpisodeAiState()) else app.ai.observe(id) }
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), EpisodeAiState())

    /** "episodeId|kind" for everything being made right now. */
    val aiRunning: StateFlow<Set<String>> = app.ai.running

    /** What found ads do: "auto", "button" or "off" (synced). */
    val adSkip: StateFlow<String> = Settings.adSkip(app)

    fun updateAdSkip(mode: String) {
        Settings.setAdSkip(app, mode)
        app.sync.request("settings")
    }

    /** Phase 19: show a Skip intro button (A5) and the muted topics (A6), both synced. */
    val skipIntro: StateFlow<Boolean> = Settings.skipIntro(app)
    val mutedTopics: StateFlow<List<String>> = Settings.mutedTopics(app)

    fun updateSkipIntro(on: Boolean) {
        Settings.setSkipIntro(app, on)
        app.sync.request("settings")
    }

    fun updateMutedTopics(topics: List<String>) {
        Settings.setMutedTopics(app, topics)
        app.sync.request("settings")
    }

    /** Phase 19 (A5): the show's usual intro in the playing episode, learned from its other episodes. */
    val intro: StateFlow<List<AdSpan>> = currentEpisode
        .map { it?.episode?.id }
        .distinctUntilChanged()
        .combine(skipIntro) { id, on -> id.takeIf { on } }
        .flatMapLatest { id ->
            if (id == null || com.earshot.app.data.books.Books.isBook(id)) flowOf(emptyList()) else app.transcripts.observeIntro(id)
        }
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), emptyList())

    /** Everything in the playing episode with a Skip button: found ads (when set to a button), the usual intro, muted topics. */
    private val skipSpans: StateFlow<List<AdSpan>> = combine(ai, adSkip, intro, mutedTopics) { a, mode, i, muted ->
        AdSkip.withButtons(a.ads.orEmpty(), mode == AdSkip.BUTTON, i, com.earshot.app.data.ai.MutedTopics.active(a.topics, muted))
    }.stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), emptyList())

    /** What has a Skip button now (not during a highlights preview, which only plays its passages). */
    val currentAd: StateFlow<AdSpan?> = combine(skipSpans, nowPlaying, player.highlights) { spans, np, preview ->
        if (preview != null) null else AdSkip.current(spans, np.positionMs)
    }.distinctUntilChanged().stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), null)

    /** Phase 13: back up a little when resuming after a pause or interruption (synced). */
    val resumeRewind: StateFlow<Boolean> = Settings.resumeRewind(app)

    // ---- Row 35: the activity log (D1), "Counts as finished" (B4), the muted-playback guard (B5) ----

    val activity: StateFlow<List<com.earshot.app.data.db.ActivityEntry>> =
        repo.observeActivity().stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), emptyList())

    fun undoActivity(entry: com.earshot.app.data.db.ActivityEntry) {
        viewModelScope.launch {
            val ok = repo.undoActivity(entry.id) { app.sync.sync("undo") }
            if (ok) {
                app.sync.request("activity undo")
                val kind = com.earshot.app.data.ActivityLog.Kind.of(entry.kind)
                val download = kind == com.earshot.app.data.ActivityLog.Kind.DOWNLOAD_DELETED || kind == com.earshot.app.data.ActivityLog.Kind.DOWNLOAD_FAILED
                say(if (download) "Downloading again" else "Undone")
            } else {
                say("Can't undo that any more (the episode may have left the library, or downloads are at the storage limit)")
            }
        }
    }

    fun updateFinishThreshold(ms: Long) {
        Settings.updatePlaybackDefaults(app) { it.copy(finishThresholdMs = ms) }
        app.sync.request("settings")
    }

    val mutedGuard: StateFlow<Boolean> = Settings.mutedGuard(app)

    fun updateMutedGuard(on: Boolean) = Settings.setMutedGuard(app, on)

    fun updateResumeRewind(on: Boolean) {
        Settings.setResumeRewind(app, on)
        app.sync.request("settings")
    }

    // ---- Phase 13: Ask about this episode ----
    var askQuestion by mutableStateOf("")
    var askAnswer by mutableStateOf<com.earshot.app.data.ai.EpisodeAnswer?>(null)
        private set
    var asking by mutableStateOf(false)
        private set
    var askError by mutableStateOf<String?>(null)
        private set
    private var askFor: String? = null

    fun ask(item: EpisodeWithPodcast) {
        val q = askQuestion.trim()
        if (q.isEmpty() || asking) return
        if (askFor != item.episode.id) askAnswer = null
        askFor = item.episode.id
        asking = true
        askError = null
        viewModelScope.launch {
            try {
                askAnswer = app.ai.ask(item.episode, item.podcastTitle, q)
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                askError = e.message ?: "That didn't work"
            } finally {
                asking = false
            }
        }
    }

    // ---- Phase 18: Describe a playlist in words ----
    var describing by mutableStateOf(false)
        private set
    var describeError by mutableStateOf<String?>(null)
        private set

    fun describePlaylist(text: String, library: List<com.earshot.app.data.db.PodcastWithCount>, onResult: (String, com.earshot.app.data.PlaylistFilters) -> Unit) {
        if (describing || text.isBlank()) return
        describing = true
        describeError = null
        viewModelScope.launch {
            try {
                val (name, f) = app.ai.describePlaylist(text.trim(), library.map { it.podcast.feedUrl to it.podcast.title })
                onResult(name, f)
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                describeError = e.message ?: "That didn't work"
            } finally {
                describing = false
            }
        }
    }

    // ---- Phase 19 (A2): Catch me up ----
    /** The recap, its episode and whether it's "last 5 minutes" (lastMinutes > 0). */
    var recap by mutableStateOf<Triple<String, Int, com.earshot.app.data.ai.EpisodeSummary>?>(null)
        private set
    var recapping by mutableStateOf(false)
        private set
    var recapError by mutableStateOf<String?>(null)
        private set

    fun catchMeUp(item: EpisodeWithPodcast, lastMinutes: Int = 0) {
        if (recapping) return
        val upTo = nowPlaying.value.takeIf { it.episodeId == item.episode.id }?.positionMs ?: item.episode.positionMs
        recapping = true
        recapError = null
        viewModelScope.launch {
            try {
                recap = Triple(item.episode.id, lastMinutes, app.ai.recap(item.episode, item.podcastTitle, upTo, lastMinutes))
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                recapError = e.message ?: "That didn't work"
            } finally {
                recapping = false
            }
        }
    }

    fun recapFor(episodeId: String) = recap?.takeIf { it.first == episodeId }

    /** The answer, only if it's for [episodeId] (a new episode starts a fresh question). */
    fun answerFor(episodeId: String) = askAnswer?.takeIf { askFor == episodeId }

    fun skipAd() {
        val ad = currentAd.value ?: return
        val np = nowPlaying.value
        // Back-to-back ads are skipped together; an ad that runs to the end goes to the end.
        var to = AdSkip.skipTarget(skipSpans.value, np.positionMs) ?: ad.endMs
        if (np.durationMs > 0) to = minOf(to, np.durationMs)
        player.skipBy(to - np.positionMs, com.earshot.app.data.history.JumpCause.AD)
    }

    /** Makes chapters, a summary or the ad list for an episode from its transcript (Gemini, on the server). */
    /**
     * Phase 16: why the last Summary / Chapters / Find ads failed, per "episodeId|kind", shown inside the
     * AI dialog (a snackbar would be hidden behind it), e.g. Serena's "Paused" message.
     */
    var aiErrors by mutableStateOf<Map<String, String>>(emptyMap())
        private set

    fun generateAi(item: EpisodeWithPodcast, kind: String) {
        val key = "${item.episode.id}|$kind"
        aiErrors = aiErrors - key
        viewModelScope.launch {
            try {
                app.ai.generate(item.episode, item.podcastTitle, kind)
                when (kind) {
                    AiKinds.ADS -> {
                        val n = app.ai.ads(item.episode.id).size
                        say(if (n == 0) "No ads found in this episode" else "Found $n ad${if (n == 1) "" else "s"}")
                    }
                    AiKinds.CHAPTERS -> say("Chapters made from the transcript")
                    AiKinds.TOPICS -> {
                        val n = app.ai.topics(item.episode.id)?.spans?.size ?: 0
                        say(if (n == 0) "None of your muted topics came up" else "Your muted topics come up $n time${if (n == 1) "" else "s"}")
                    }
                }
                // Phase 19 (A6): Find ads also looks for the muted topics this episode hasn't been checked for.
                if (kind == AiKinds.ADS) {
                    val asked = app.ai.topics(item.episode.id)?.asked.orEmpty()
                    if (com.earshot.app.data.ai.MutedTopics.unchecked(mutedTopics.value, asked).isNotEmpty()) generateAi(item, AiKinds.TOPICS)
                }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                // Phase 14: logged too, so a failure can be traced afterwards.
                android.util.Log.w("Earshot", "AI $kind failed for ${item.episode.title}: ${e.message}", e)
                aiErrors = aiErrors + (key to (e.message ?: "That didn't work"))
                say(e.message ?: "That didn't work")
            }
        }
    }

    // ---- Phase 19 (A7): the highlights preview ----

    /** Episode whose highlights are being made, and why the last try failed (episode id to text), shown in its sheet. */
    var makingHighlights by mutableStateOf<String?>(null)
        private set
    var highlightsError by mutableStateOf<Pair<String, String>?>(null)
        private set

    fun aiFor(episodeId: String): Flow<EpisodeAiState> = app.ai.observe(episodeId)

    /**
     * Plays the highlights of [item]: the ones made before, else the feed's own clips, else asks for new ones (from
     * the transcript, only on this tap). [again] always asks. [onStarted] runs once they play.
     */
    fun playHighlights(item: EpisodeWithPodcast, again: Boolean = false, onStarted: () -> Unit = {}) {
        val id = item.episode.id
        if (makingHighlights != null) return
        makingHighlights = id
        highlightsError = null
        val before = player.state.value
        viewModelScope.launch {
            try {
                var ranges = if (again) emptyList() else app.ai.highlights(id)
                if (ranges.isEmpty()) {
                    if (item.episode.transcriptUrl != null) app.transcripts.ensureFeedTranscript(item.episode)
                    app.ai.generate(item.episode, item.podcastTitle, AiKinds.HIGHLIGHTS)
                    ranges = app.ai.highlights(id)
                }
                if (ranges.isEmpty()) throw IllegalStateException("No highlights were found in this episode")
                // Picking them can take a minute or two: never cut into something started or paused meanwhile.
                val now = player.state.value
                if (now.episodeId != before.episodeId || now.isPlaying != before.isPlaying) {
                    say("The highlights of ${item.episode.title} are ready. Tap Play highlights to hear them.")
                    return@launch
                }
                player.playHighlights(id, ranges)
                onStarted()
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                android.util.Log.w("Earshot", "Highlights failed for ${item.episode.title}: ${e.message}", e)
                highlightsError = id to (e.message ?: "That didn't work")
            } finally {
                makingHighlights = null
            }
        }
    }

    /** After a preview: play the episode properly (from its own place), or put it at the end of the queue. */
    fun afterHighlights(episodeId: String, play: Boolean) {
        player.clearHighlightsDone()
        viewModelScope.launch {
            val item = repo.episodes.getWithPodcast(episodeId) ?: return@launch
            if (play) player.play(item) else queueLast(item)
        }
    }

    /** Phase 10: trim ads stitched onto this podcast's episodes ("start", "end" or null = off). Synced. */
    // ---- Phase 22 (B6): Library check-up on Stats ----

    var checkup by mutableStateOf<List<com.earshot.app.data.LibraryCheckup.Finding>?>(null)
        private set
    private val checkupDismissed = mutableSetOf<String>()

    private fun findingKey(f: com.earshot.app.data.LibraryCheckup.Finding) = "${f.kind}:${f.podcastId}"

    fun refreshCheckup() {
        viewModelScope.launch {
            checkup = repo.libraryCheckup().filter { findingKey(it) !in checkupDismissed }
        }
    }

    fun dismissFinding(f: com.earshot.app.data.LibraryCheckup.Finding) {
        checkupDismissed += findingKey(f)
        checkup = checkup?.filter { it != f }
    }

    /** The one-tap fix for a finding (suggestions only until this is tapped). */
    fun fixFinding(f: com.earshot.app.data.LibraryCheckup.Finding) {
        when (f.kind) {
            K.PASSED_OVER -> f.podcastId?.let { id -> updateRules(id) { it.copy(newEpisodeAction = com.earshot.app.data.Automation.NewEpisodeAction.SKIP.key) } }
            K.ALWAYS_FIRST -> f.podcastId?.let { id -> updateRules(id) { it.copy(newEpisodeAction = com.earshot.app.data.Automation.NewEpisodeAction.QUEUE_NEXT.key) } }
            K.QUIET -> f.podcastId?.let { navigate(Screen.PodcastDetail(it)) }
            K.STALE_QUEUE -> viewModelScope.launch { f.episodeIds.forEach { repo.removeFromQueue(it) } }
        }
        if (f.kind != K.QUIET) dismissFinding(f)
    }

    /** Phase 20 (B3): catch-up drip for a serial show (this phone only). */
    fun setDrip(podcastId: Long, on: Boolean) {
        viewModelScope.launch { repo.setDrip(podcastId, on) }
    }

    fun setAdTrim(podcastId: Long, mode: String?) {
        viewModelScope.launch { repo.podcasts.setAdTrim(podcastId, mode) }
    }

    /** Ticks or unticks a chapter of the playing episode; unticked chapters are skipped (synced). */
    fun setChapterSkipped(startMs: Long, skip: Boolean) {
        val ep = currentEpisode.value?.episode ?: return
        viewModelScope.launch {
            val now = repo.episodes.get(ep.id) ?: return@launch
            val set = com.earshot.app.data.feed.SkippedChapters.parse(now.skippedChapters)
                .filterNot { kotlin.math.abs(it - startMs) <= 1_000 }.toMutableSet()
            if (skip) set += startMs
            repo.episodes.setSkippedChapters(ep.id, com.earshot.app.data.feed.SkippedChapters.toJson(set))
        }
    }

    fun podcast(id: Long) = repo.observePodcast(id)
    fun episodesFor(podcastId: Long) = repo.observeEpisodes(podcastId)

    // A channel (not a SharedFlow) so messages sent while the UI is away, e.g. behind the file
    // picker, are queued and shown on return instead of being dropped.
    private val _messages = Channel<UiMessage>(Channel.BUFFERED)
    val messages: Flow<UiMessage> = _messages.receiveAsFlow()
    private fun say(msg: String) {
        _messages.trySend(UiMessage(msg))
    }

    /** Phase 16: a message with an Undo button (shown a little longer). */
    private fun sayWithUndo(msg: String, undo: suspend () -> Unit) {
        _messages.trySend(UiMessage(msg, "Undo") { viewModelScope.launch { undo() } })
    }

    /** Runs a triage action on [ids] and offers Undo, which puts their played/queue/New state back. */
    private fun undoable(ids: List<String>, message: (Int) -> String?, action: suspend () -> Int) {
        viewModelScope.launch {
            val before = repo.snapshotEpisodes(ids)
            val n = action()
            // A repeat of an action already done (a swipe can report twice) changes nothing: no second
            // message, whose Undo would put back the already-changed state (PR D test B3).
            if (repo.snapshotEpisodes(ids) == before) return@launch
            val text = message(n) ?: return@launch
            if (n > 0) sayWithUndo(text) {
                repo.restoreEpisodes(before) { app.sync.sync("undo") }
                app.sync.request("undo")
            } else say(text)
        }
    }

    // ---- Phase 9: updates and backup ----

    /** A newer release on GitHub, shown as a banner until installed or dismissed. */
    var update by mutableStateOf<com.earshot.app.data.UpdateInfo?>(null)
        private set
    var updateChecking by mutableStateOf(false)
        private set

    /** Checks GitHub for a newer release. [manual] = the Settings button (always says what it found). */
    fun checkForUpdate(manual: Boolean) {
        if (updateChecking) return
        updateChecking = true
        viewModelScope.launch {
            try {
                val u = com.earshot.app.data.Updates.check(app)
                if (u == null) {
                    if (manual) say("Earshot is up to date (${com.earshot.app.BuildConfig.VERSION_NAME})")
                } else if (manual || com.earshot.app.data.Updates.dismissed(app) != u.version) {
                    update = u
                }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                Log.w("Earshot", "Update check failed", e)
                if (manual) {
                    say(if (e.message?.contains("HTTP 404") == true) "No release has been published yet" else "Couldn't check for updates: ${e.message}")
                }
            } finally {
                updateChecking = false
            }
        }
    }

    /** Phase 13: release notes shown once after an update (or from Settings > About). */
    var whatsNew by mutableStateOf<com.earshot.app.data.ReleaseNotes?>(null)
        private set

    fun showWhatsNew(manual: Boolean) {
        viewModelScope.launch {
            try {
                val notes = com.earshot.app.data.Updates.releaseNotes()
                if (manual || notes.notes.isNotBlank()) whatsNew = notes
                if (!manual) com.earshot.app.data.Updates.markWhatsNewSeen(app)
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                Log.w("Earshot", "What's new failed", e)
                if (manual) say("Couldn't load the release notes: ${e.message}")
            }
        }
    }

    fun dismissWhatsNew() {
        whatsNew = null
    }

    /** Phase 16: Settings > Updates > Get beta updates. */
    var betaUpdates by mutableStateOf(com.earshot.app.data.Updates.betaUpdates(app))
        private set

    fun updateBetaUpdates(on: Boolean) {
        com.earshot.app.data.Updates.setBetaUpdates(app, on)
        betaUpdates = on
        update = null
        if (on || com.earshot.app.data.Updates.automatic) checkForUpdate(manual = on)
    }

    /** Phase 16: one-tap update (download, SHA-256 check, install). */
    fun installUpdate() {
        val u = update ?: return
        com.earshot.app.data.SelfUpdate.reset()
        viewModelScope.launch { com.earshot.app.data.SelfUpdate.install(app, u) }
    }

    fun dismissUpdate() {
        update?.let { com.earshot.app.data.Updates.dismiss(app, it.version) }
        update = null
    }

    // ---- Phase 16: Report a problem ----

    var reportSending by mutableStateOf(false)
        private set

    private suspend fun problemRow(note: String, includeLog: Boolean): org.json.JSONObject =
        kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.IO) {
            com.earshot.app.data.CrashReports.report(
                app, "report", note.lineSequence().firstOrNull().orEmpty().take(200), "",
                if (includeLog) com.earshot.app.data.CrashReports.recentLog() else "", note, System.currentTimeMillis(),
            )
        }

    /** The report as it would be sent (note, versions, device and log), for the preview. */
    fun previewProblemReport(includeLog: Boolean, show: (String) -> Unit) {
        viewModelScope.launch {
            val r = problemRow("(your note)", includeLog)
            show(
                "App: ${r.optString("app_version")} (${r.optString("version_code")}, ${r.optString("build_type")})\n" +
                    "Phone: ${r.optString("device")}, Android ${r.optString("android")}\n" +
                    "Account: ${app.sync.supabase.session.value?.email ?: "not signed in"}\n" +
                    if (includeLog) "\nLog:\n${r.optString("log")}" else "\n(no log)",
            )
        }
    }

    fun sendProblemReport(note: String, includeLog: Boolean, onDone: () -> Unit) {
        if (reportSending) return
        if (!app.sync.canSync) {
            say("Sign in first (Settings > Sync), so the report can be sent")
            return
        }
        reportSending = true
        viewModelScope.launch {
            try {
                com.earshot.app.data.CrashReports.saveProblemReport(app, problemRow(note.trim(), includeLog))
                app.sendCrashReports()
                val left = com.earshot.app.data.CrashReports.pendingCount(app)
                say(if (left == 0) "Report sent. Thank you!" else "Saved. It will be sent when Earshot can reach the server.")
                onDone()
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                say("Couldn't send the report: ${e.message}")
            } finally {
                reportSending = false
            }
        }
    }

    /** A backup chosen for restoring, checked and waiting for confirmation. */
    var restoreCandidate by mutableStateOf<com.earshot.app.data.Backup.Info?>(null)
        private set
    var backupBusy by mutableStateOf(false)
        private set

    fun exportBackup(uri: Uri) {
        backupBusy = true
        viewModelScope.launch {
            try {
                val info = com.earshot.app.data.Backup.export(app, uri)
                say("Backed up ${info.podcasts} podcasts and ${info.episodes} episodes")
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                say("Backup failed: ${e.message}")
            } finally {
                backupBusy = false
            }
        }
    }

    fun inspectBackup(uri: Uri) {
        backupBusy = true
        viewModelScope.launch {
            try {
                restoreCandidate = com.earshot.app.data.Backup.inspect(app, uri)
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                say(e.message ?: "Couldn't read that backup")
            } finally {
                backupBusy = false
            }
        }
    }

    // ---- Row 25 (A17): episodes that ended while a sleep timer was running ----

    /** Waiting for "Did you hear the end?": not marked played or archived until she answers. */
    val heldAfterSleep = com.earshot.app.playback.SleepHold.held(app)

    /** Held episodes she chose to answer later; asked again next time the app opens. */
    var heldAskLater by mutableStateOf(emptySet<String>())
        private set

    /** She heard it: finished as usual (marked played, out of New Episodes, download tidy-up). */
    fun heldHeard(id: String) {
        viewModelScope.launch {
            repo.setPlayed(id, true)
            com.earshot.app.playback.SleepHold.release(app, id)
            app.cleanupDownloads("finished after sleep timer")
            app.sync.request("finished after sleep timer")
        }
    }

    /** She didn't: back to the front of the queue, where the sleep timer was set (or the start). */
    fun heldNotHeard(held: com.earshot.app.playback.HeldEpisode) {
        viewModelScope.launch {
            repo.episodes.savePosition(held.id, held.resumeMs, System.currentTimeMillis())
            repo.queueFirst(held.id)
            com.earshot.app.playback.SleepHold.release(app, held.id)
            app.sync.request("not finished after sleep timer")
            say("Back at the front of the queue")
        }
    }

    fun heldLater(id: String) {
        heldAskLater = heldAskLater + id
    }

    fun cancelRestore() {
        restoreCandidate = null
        viewModelScope.launch(kotlinx.coroutines.Dispatchers.IO) { com.earshot.app.data.Backup.discardInspected(app) }
    }

    /**
     * Replaces everything on this phone with the chosen (already proven) backup and restarts the app.
     * Row 25 (A1): runs off the main thread; the current library is kept until the restored one opens.
     */
    fun confirmRestore() {
        restoreCandidate = null
        backupBusy = true
        viewModelScope.launch {
            try {
                com.earshot.app.data.Backup.restoreAndRestart(app)
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                say("Restore failed: ${e.message}")
            } finally {
                backupBusy = false
            }
        }
    }

    init {
        player.connect()
        // Row 39: who may see Settings > Labs, then a level memory suggestion if one is due (lab, monthly at most).
        viewModelScope.launch {
            com.earshot.app.data.labs.Labs.refreshOwner(app)
            checkLevelMemory()
        }
        // Row 26 (A4): a playback error the service couldn't get past, with Retry when it may help.
        viewModelScope.launch {
            player.issues.collect { issue ->
                _messages.trySend(
                    if (issue.canRetry) UiMessage(issue.text, "Retry") { player.retry() } else UiMessage(issue.text),
                )
            }
        }
        // Row 26 (A10): the server ended the session while the app is open: say so once.
        viewModelScope.launch {
            var last = app.sync.supabase.sessionEndedAt.value
            app.sync.supabase.sessionEndedAt.collect { at ->
                if (at > last) say("Your Earshot sign-in ended. Sign in again in Settings > Sync to keep syncing.")
                last = at
            }
        }
        // Row 25 (A1): a restored backup that didn't open was undone at start.
        if (com.earshot.app.data.LibrarySafety.takeRestoreRolledBack(app)) {
            say("The restore didn't finish, so your previous library was kept")
        }
        // Phase 13: the Latest tab became a smart playlist (made once per phone).
        viewModelScope.launch {
            val prefs = app.getSharedPreferences("settings", android.content.Context.MODE_PRIVATE)
            if (!prefs.getBoolean("latest_playlist_made", false)) {
                repo.ensureLatestPlaylist()
                prefs.edit { putBoolean("latest_playlist_made", true) }
                app.sync.request("latest playlist")
            }
            com.earshot.app.data.Settings.adoptSkipAdButtonDefault(app)
            app.sync.request("ad skip default")
        }
        if (com.earshot.app.data.Updates.due(app)) checkForUpdate(manual = false)
        if (com.earshot.app.data.Updates.whatsNewDue(app)) showWhatsNew(manual = false)
        // Previews left open when the app was last closed. Waits a moment so the player has loaded
        // its episode (which is kept), and skips any podcast page already open again.
        viewModelScope.launch {
            delay(5_000)
            val open = backStack.filterIsInstance<Screen.PodcastDetail>().map { it.podcastId }.toSet()
            repo.closeAllPreviews(keepId = nowPlaying.value.episodeId, except = open)
        }
    }

    // ---- Refresh ----
    var refreshing by mutableStateOf(false)
        private set

    fun refreshAll() {
        if (refreshing) return
        viewModelScope.launch {
            refreshing = true
            val n = repo.refreshAll()
            refreshing = false
            say(if (n > 0) "$n new episode${if (n == 1) "" else "s"}" else "No new episodes")
        }
    }

    fun refresh(podcastId: Long) {
        if (refreshing) return
        viewModelScope.launch {
            refreshing = true
            try {
                val n = repo.refresh(podcastId)
                say(if (n > 0) "$n new episode${if (n == 1) "" else "s"}" else "Up to date")
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                say("Refresh failed: ${e.message}")
            } finally {
                refreshing = false
            }
        }
    }

    // ---- Add podcasts ----
    var searchResults by mutableStateOf<List<SearchResult>>(emptyList())
        private set
    var searching by mutableStateOf(false)
        private set
    var subscribingUrl by mutableStateOf<String?>(null)
        private set
    /** Which directory gave the current results (shown under the search box). */
    var searchSource by mutableStateOf<SearchSource?>(null)
        private set
    /** Feed being loaded to open its page from search results. */
    var openingUrl by mutableStateOf<String?>(null)
        private set
    private var searchJob: Job? = null

    fun search(term: String) {
        if (term.isBlank()) return
        searchJob?.cancel()
        searchJob = viewModelScope.launch {
            searching = true
            try {
                val outcome = Directory.search(term)
                searchResults = outcome.results
                searchSource = outcome.source
                if (outcome.fellBack) say("Podcast Index didn't answer, so these results are from Apple")
                if (searchResults.isEmpty()) say("No podcasts found")
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                say("Search failed: ${e.message}")
            } finally {
                searching = false
            }
        }
    }

    fun subscribe(feedUrl: String, openAfter: Boolean) {
        if (subscribingUrl != null) return
        viewModelScope.launch {
            subscribingUrl = feedUrl
            try {
                val podcast = repo.subscribe(feedUrl)
                say("Subscribed to ${podcast.title}")
                if (openAfter) navigate(Screen.PodcastDetail(podcast.id))
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                say("Couldn't subscribe: ${e.message}")
            } finally {
                subscribingUrl = null
            }
        }
    }

    /**
     * Opens a search result's page without subscribing (a preview), or its normal page if it's
     * already in the library.
     */
    fun openPodcast(feedUrl: String) {
        if (openingUrl != null) return
        viewModelScope.launch {
            openingUrl = feedUrl
            try {
                val podcast = repo.preview(feedUrl)
                navigate(Screen.PodcastDetail(podcast.id))
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                say("Couldn't open that podcast: ${e.message}")
            } finally {
                openingUrl = null
            }
        }
    }

    // ---- OPML import (runs app-wide, so it survives leaving this screen) ----
    val importStatus: StateFlow<ImportStatus> = app.importer.status

    fun importOpml(uri: Uri) {
        if (!app.importer.start(uri)) say("An import is already running")
    }

    fun dismissImport() = app.importer.dismiss()

    fun unsubscribe(podcastId: Long) {
        viewModelScope.launch {
            repo.unsubscribe(podcastId, keepId = nowPlaying.value.episodeId)
            if (backStack.lastOrNull() == Screen.PodcastDetail(podcastId)) back()
            say("Unsubscribed")
        }
    }

    // ---- Audiobooks (phase 1) ----
    val books = app.db.podcasts().observeBooks().stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), emptyList())
    val booksScanning: StateFlow<Boolean> = app.books.scanning
    /** A book file Earshot had to leave out (encrypted by a work app), shown once in the Books tab. */
    val booksProblem: StateFlow<String?> = app.books.problem

    /** Audiobooks B4: chapter transcripts and what's made from them. */
    val bookText: BookTextModel by lazy {
        BookTextModel(
            app, viewModelScope, ::say,
            place = { item ->
                nowPlaying.value.takeIf { it.episodeId == item.episode.id }?.positionMs
                    ?: if (item.episode.played) item.episode.durationMs else item.episode.positionMs
            },
            playAt = { id, ms, cause -> playAt(id, ms, cause) },
        )
    }

    fun dismissBooksProblem() = app.books.clearProblem()
    var booksFolder by mutableStateOf(Settings.booksFolder(app))
        private set

    fun bookParts(podcastId: Long) = app.db.episodes().observeBookParts(podcastId)

    fun openBook(podcastId: Long) = navigate(Screen.BookDetail(podcastId))

    /** The folder picker's answer for "Watch an Audiobooks folder" (null stops watching). */
    fun setBooksFolder(uri: Uri?) {
        booksFolder = uri?.toString()
        viewModelScope.launch {
            val n = app.books.setWatchedFolder(uri)
            if (uri != null) say(if (n == 0) "Watching that folder. No new books in it yet" else "Added $n book${if (n == 1) "" else "s"}")
        }
    }

    fun checkBooksFolder(quiet: Boolean = true) {
        if (booksFolder == null) return
        viewModelScope.launch {
            val n = app.books.scanWatched()
            if (n > 0) say("Added $n book${if (n == 1) "" else "s"}") else if (!quiet) say("No new books in the folder")
        }
    }

    /** "Add book" with a folder: the whole folder is one book. */
    fun addBookFolder(uri: Uri) {
        viewModelScope.launch {
            val book = app.books.addFolder(uri)
            if (book == null) say("No audio files in that folder") else say("Added \u201C${book.title}\u201D")
        }
    }

    /** "Add book" with one file (an m4b, usually). */
    fun addBookFile(uri: Uri) {
        viewModelScope.launch {
            val book = app.books.addFile(uri)
            if (book == null) {
                if (app.books.problem.value == null) say("That file isn't audio Earshot can play")
            } else {
                say("Added \u201C${book.title}\u201D")
            }
        }
    }

    /** Play (or resume) a book from its first unfinished part. */
    fun playBook(podcastId: Long) {
        viewModelScope.launch {
            val part = app.books.startPart(podcastId) ?: return@launch
            player.play(part)
            showPlayer = true
        }
    }

    fun queueBook(podcastId: Long) {
        viewModelScope.launch {
            val part = app.books.queue(podcastId)
            say(if (part == null) "This book has no parts to queue" else "Added to the queue")
        }
    }

    fun setBookWhole(podcastId: Long, whole: Boolean) {
        viewModelScope.launch { app.books.setWhole(podcastId, whole) }
    }

    /** Takes a book out of Earshot (its files stay on the phone). Not while it's playing. */
    fun removeBook(podcastId: Long) {
        viewModelScope.launch {
            val playing = nowPlaying.value.episodeId?.let { repo.episodes.get(it) }?.podcastId == podcastId
            if (playing) {
                say("Stop playing this book first")
                return@launch
            }
            app.books.remove(podcastId)
            if (backStack.lastOrNull() == Screen.BookDetail(podcastId)) back()
            say("Removed from Earshot. The files are still on your phone")
        }
    }

    // ---- Episodes ----
    fun play(item: EpisodeWithPodcast) = player.play(item)

    /** The Play button on a "New episode" notification (phase 10): sync if needed, then play and show the player. */
    fun playFromNotification(episodeId: String) {
        viewModelScope.launch {
            var item = repo.episodes.getWithPodcast(episodeId)
            if (item == null) {
                app.sync.sync("play from notification")
                item = repo.episodes.getWithPodcast(episodeId)
            }
            if (item == null) {
                say("That episode isn't on this phone yet. Try again in a moment.")
                return@launch
            }
            player.play(item)
            showPlayer = true
        }
    }

    // ---- New-episode notifications (phase 10) ----
    var newEpisodeNotify by mutableStateOf(Settings.newEpisodeNotify(app))
        private set
    val pushConfigured get() = com.earshot.app.push.Push.configured

    fun updateNewEpisodeNotify(mode: String) {
        newEpisodeNotify = mode
        Settings.setNewEpisodeNotify(app, mode)
        com.earshot.app.push.Push.register(app)
    }

    fun download(item: EpisodeWithPodcast) {
        // Row 26 (A6): HLS playlists aren't downloaded; say so instead of failing. Row 28: a video asks first.
        com.earshot.app.playback.MediaSupport.of(item.episode.audioUrl, item.episode.mimeType)?.let {
            if (it == com.earshot.app.playback.MediaSupport.Kind.VIDEO) {
                videoDownloadAsk = item
                return
            }
            say(com.earshot.app.playback.MediaSupport.downloadRefusal(it))
            return
        }
        viewModelScope.launch { if (!repo.download(item.episode.id)) sayOverStorageCap() }
    }

    /** Row 28 (A6): a video episode waiting for "Download anyway" (the size question is showing). */
    var videoDownloadAsk by mutableStateOf<EpisodeWithPodcast?>(null)

    fun downloadVideoAnyway() {
        val item = videoDownloadAsk ?: return
        videoDownloadAsk = null
        Settings.allowVideoDownload(app, item.episode.id)
        viewModelScope.launch { if (!repo.download(item.episode.id)) sayOverStorageCap() }
    }

    /** Phase 17: a tapped Download over the storage limit. */
    private fun sayOverStorageCap() =
        say("Over your ${com.earshot.app.data.StorageCap.label(Settings.storageCapGb(app))} storage limit. Delete some downloads or raise the limit in Settings > Downloads.")

    fun deleteDownload(item: EpisodeWithPodcast) {
        viewModelScope.launch {
            repo.deleteDownload(item.episode.id)
            sayWithUndo("Download deleted") { if (!repo.download(item.episode.id)) sayOverStorageCap() } // Undo downloads it again
        }
    }

    fun setPlayed(item: EpisodeWithPodcast, played: Boolean) {
        undoable(listOf(item.episode.id), { if (played) "Marked played" else "Marked unplayed" }) {
            repo.setPlayed(item.episode.id, played)
            if (played) app.cleanupDownloads("marked played")
            1
        }
    }

    /** "Mark older/newer played" (phase 7b): one batch, then one sync and one download cleanup. */
    fun markPlayed(ids: List<String>) {
        if (ids.isEmpty()) return
        undoable(ids, { n -> "Marked $n episode${if (n == 1) "" else "s"} played" }) {
            val n = repo.markPlayed(ids)
            if (n > 0) app.cleanupDownloads("marked played")
            n
        }
    }

    /** Selected episodes, queued ones included (they leave the queue). */
    fun setManyPlayed(ids: List<String>) {
        if (ids.isEmpty()) return
        undoable(ids, { n -> "Marked $n episode${if (n == 1) "" else "s"} played" }) {
            for (id in ids) repo.setPlayed(id, true)
            app.cleanupDownloads("marked played")
            ids.size
        }
    }

    /** Selected episodes; videos and streams that can't be saved are left out (one alone asks or says why). */
    fun downloadMany(items: List<EpisodeWithPodcast>) {
        if (items.size == 1) return download(items.single())
        val audio = items.filter { com.earshot.app.playback.MediaSupport.of(it.episode.audioUrl, it.episode.mimeType) == null }
        viewModelScope.launch {
            var n = 0
            for (item in audio) {
                if (!repo.download(item.episode.id)) {
                    sayOverStorageCap()
                    return@launch
                }
                n++
            }
            val left = items.size - n
            say("Downloading $n episode${if (n == 1) "" else "s"}" + if (left > 0) ". $left can't be downloaded this way." else "")
        }
    }

    // ---- Inbox and queue ----
    fun queueNext(item: EpisodeWithPodcast) {
        viewModelScope.launch { repo.queueNext(item.episode.id) }
    }

    fun queueLast(item: EpisodeWithPodcast) {
        viewModelScope.launch { repo.queueLast(item.episode.id) }
    }

    /** Phase 13: Move to top (just below the playing episode when it's at the top) / Move to bottom. */
    fun moveToTop(item: EpisodeWithPodcast) {
        viewModelScope.launch {
            val head = repo.queueHead()?.episode?.id
            if (head != null && head != item.episode.id && head == nowPlaying.value.episodeId) repo.queueNext(item.episode.id)
            else repo.queueFirst(item.episode.id)
        }
    }

    fun moveToBottom(item: EpisodeWithPodcast) = queueLast(item)

    fun removeFromQueue(item: EpisodeWithPodcast) {
        undoable(listOf(item.episode.id), { "Removed from the queue" }) {
            repo.removeFromQueue(item.episode.id)
            1
        }
    }

    fun reorderQueue(ids: List<String>) {
        viewModelScope.launch { repo.reorderQueue(ids) }
    }

    fun archive(item: EpisodeWithPodcast) {
        undoable(listOf(item.episode.id), { "Archived" }) {
            repo.archive(item.episode.id)
            1
        }
    }

    /** Out of New Episodes until that morning; Undo puts it straight back. */
    fun snooze(item: EpisodeWithPodcast, choice: com.earshot.app.data.Snooze.Choice) {
        val until = com.earshot.app.data.Snooze.until(System.currentTimeMillis(), choice.days)
        undoable(listOf(item.episode.id), { "Snoozed until ${formatDate(until)}" }) {
            repo.snooze(item.episode.id, until)
            1
        }
    }

    fun wake(item: EpisodeWithPodcast) {
        viewModelScope.launch { repo.wake(item.episode.id) }
    }

    fun archiveInbox() {
        viewModelScope.launch {
            val ids = repo.episodes.getInbox().map { it.episode.id }
            undoable(ids, { n -> "Archived $n episode${if (n == 1) "" else "s"}" }) { repo.archiveInbox() }
        }
    }

    // ---- Settings ----
    /** "glow" or "classic" (Settings > Appearance). This phone only. */
    val appTheme: StateFlow<String> = Settings.appTheme(app)

    fun setAppTheme(value: String) = Settings.setAppTheme(app, value)

    // Phase 22: New Episodes swipes.
    val inboxSwipes: StateFlow<Pair<String, String>> = Settings.inboxSwipes(app)
    fun setInboxSwipes(right: String, left: String) = Settings.setInboxSwipes(app, right, left)

    // Phase 22: true black and text size.
    val trueBlack: StateFlow<Boolean> = Settings.trueBlack(app)
    fun setTrueBlack(on: Boolean) = Settings.setTrueBlack(app, on)
    val twoPanes: StateFlow<Boolean> = Settings.twoPanes(app)
    fun setTwoPanes(on: Boolean) = Settings.setTwoPanes(app, on)
    val wallpaperColors: StateFlow<Boolean> = Settings.wallpaperColors(app)
    fun setWallpaperColors(on: Boolean) = Settings.setWallpaperColors(app, on)
    val textSize: StateFlow<String> = Settings.textSize(app)
    fun setTextSize(value: String) = Settings.setTextSize(app, value)

    var autoDownloadQueued by mutableStateOf(Settings.autoDownloadQueued(app))
        private set

    fun updateAutoDownloadQueued(enabled: Boolean) {
        Settings.setAutoDownloadQueued(app, enabled)
        autoDownloadQueued = enabled
    }

    var deleteWhenFinished by mutableStateOf(Settings.deleteWhenFinished(app))
        private set
    var expireDays by mutableIntStateOf(Settings.expireDays(app))
        private set

    fun updateDeleteWhenFinished(enabled: Boolean) {
        Settings.setDeleteWhenFinished(app, enabled)
        deleteWhenFinished = enabled
        if (enabled) app.cleanupDownloads("setting changed")
    }

    /** Phase 14b: Settings > Downloads > Download over: Wi-Fi only (true) or any network (false). */
    var downloadWifiOnly by mutableStateOf(Settings.downloadWifiOnly(app))
        private set

    fun updateDownloadWifiOnly(wifiOnly: Boolean) {
        if (wifiOnly == downloadWifiOnly) return
        Settings.setDownloadWifiOnly(app, wifiOnly)
        downloadWifiOnly = wifiOnly
        viewModelScope.launch { repo.applyDownloadNetworkSetting() }
    }

    /** Phase 14b: bytes of streamed audio kept for rewinds and resume, for Settings. */
    suspend fun streamCacheBytes(): Long = repo.streamCacheBytes()

    /** Phase 14: downloaded episode count and bytes, for Settings. */
    suspend fun downloadsUsage(): Pair<Int, Long> = repo.downloadsUsage()

    /** Phase 14: Settings > Downloads > Delete all downloads. [done] runs afterwards (to refresh the size). */
    fun deleteAllDownloads(done: () -> Unit = {}) {
        viewModelScope.launch {
            val n = repo.deleteAllDownloads()
            say(if (n == 0) "No downloads to delete" else "Deleted all downloads ($n ${if (n == 1) "file" else "files"})")
            done()
        }
    }

    /** Phase 19 (B5): Settings > Playback > When the queue ends (a playlist id, or null to stop). */
    var queueEndPlaylistId by mutableStateOf(Settings.queueEndPlaylistId(app))
        private set

    fun updateQueueEndPlaylist(id: String?) {
        Settings.setQueueEndPlaylistId(app, id)
        queueEndPlaylistId = id
    }

    /** Phase 17: Settings > Playback > Automatic sleep timer. */
    var sleepSchedule by mutableStateOf(Settings.sleepSchedule(app))
        private set

    fun updateSleepSchedule(s: SleepSchedule) {
        Settings.setSleepSchedule(app, s)
        sleepSchedule = s
    }

    /** Phase 17: Settings > Downloads > Storage limit. */
    var storageCapGb by mutableIntStateOf(Settings.storageCapGb(app))
        private set

    fun updateStorageCapGb(gb: Int) {
        Settings.setStorageCapGb(app, gb)
        storageCapGb = gb
        app.cleanupDownloads("storage limit changed")
    }

    fun updateExpireDays(days: Int) {
        Settings.setExpireDays(app, days)
        expireDays = days
        app.cleanupDownloads("setting changed")
    }

    // ---- Playback settings (speed, Smart Speed, Voice Boost, skip lengths) ----
    val playbackDefaults: StateFlow<PlaybackDefaults> = Settings.playbackDefaults(app)
    val timeSaved: StateFlow<TimeSaved> = Settings.timeSaved(app)

    /** Podcast of the episode loaded in the player. */
    val currentPodcast: StateFlow<Podcast?> = currentEpisode
        .map { it?.episode?.podcastId }
        .distinctUntilChanged()
        .flatMapLatest { id -> if (id == null) flowOf(null) else repo.observePodcast(id) }
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), null)

    /** Settings that apply to the loaded episode right now. */
    // Phase 20 (C1): with per-output profiles on, the current output's settings sit on top of the defaults.
    val currentPrefs: StateFlow<PlaybackPrefs> = combine(currentPodcast, OutputProfiles.effectiveDefaults(app)) { p, d -> PlaybackPrefs.resolve(d, p) }
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), PlaybackPrefs.resolve(OutputProfiles.effectiveNow(app), null))

    fun updatePlaybackDefaults(change: (PlaybackDefaults) -> PlaybackDefaults) = Settings.updatePlaybackDefaults(app, change)

    fun updatePodcastPlayback(podcastId: Long, change: (Podcast) -> Podcast) {
        viewModelScope.launch { repo.updatePodcastPlayback(podcastId, change) }
    }

    fun Podcast.hasOwnAudio() = speed != null || smartSpeed != null || voiceBoost != null
    fun Podcast.hasOwnSkip() = skipBackMs != null || skipForwardMs != null

    /**
     * A speed / Smart Speed / Voice Boost change from the player. Goes to the loaded podcast if it
     * has its own audio settings, otherwise to the defaults.
     */
    fun changeAudio(change: (PlaybackPrefs) -> PlaybackPrefs) {
        val n = change(currentPrefs.value)
        val p = currentPodcast.value
        if (p != null && p.hasOwnAudio()) {
            updatePodcastPlayback(p.id) { it.copy(speed = n.speed, smartSpeed = n.smartSpeed, voiceBoost = n.voiceBoost) }
        } else {
            OutputProfiles.update(app) { it.copy(speed = n.speed, smartSpeed = n.smartSpeed, voiceBoost = n.voiceBoost) }
        }
    }

    /** "Just for this podcast" for audio: on keeps the current values as the podcast's own. */
    fun setAudioJustForPodcast(on: Boolean) {
        val p = currentPodcast.value ?: return
        val cur = currentPrefs.value
        updatePodcastPlayback(p.id) {
            if (on) it.copy(speed = cur.speed, smartSpeed = cur.smartSpeed, voiceBoost = cur.voiceBoost)
            else it.copy(speed = null, smartSpeed = null, voiceBoost = null)
        }
    }

    /** A skip length picked by long-pressing a skip button; same rule as [changeAudio]. */
    fun changeSkip(forward: Boolean, ms: Long) {
        val cur = currentPrefs.value
        val back = if (forward) cur.skipBackMs else ms
        val fwd = if (forward) ms else cur.skipForwardMs
        val p = currentPodcast.value
        if (p != null && p.hasOwnSkip()) {
            updatePodcastPlayback(p.id) { it.copy(skipBackMs = back, skipForwardMs = fwd) }
        } else {
            updatePlaybackDefaults { it.copy(skipBackMs = back, skipForwardMs = fwd) }
        }
    }

    fun setSkipJustForPodcast(on: Boolean) {
        val p = currentPodcast.value ?: return
        val cur = currentPrefs.value
        updatePodcastPlayback(p.id) {
            if (on) it.copy(skipBackMs = cur.skipBackMs, skipForwardMs = cur.skipForwardMs)
            else it.copy(skipBackMs = null, skipForwardMs = null)
        }
    }

    // ---- Automation (phase 7) ----
    val tidyDefaults: StateFlow<TidyDefaults> = Settings.tidyDefaults(app)

    fun updateTidyDefaults(change: (TidyDefaults) -> TidyDefaults) {
        Settings.updateTidyDefaults(app, change)
        viewModelScope.launch {
            val n = repo.tidyInbox()
            if (n > 0) say("Archived $n episode${if (n == 1) "" else "s"} from New Episodes")
        }
    }

    fun updateRules(podcastId: Long, change: (Podcast) -> Podcast) {
        viewModelScope.launch { repo.updateRules(podcastId, change) }
    }

    // ---- Smart playlists (phase 7) ----
    val playlists: StateFlow<List<Playlist>> = repo.observePlaylists()
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), emptyList())

    val playlistCounts: StateFlow<Map<String, Int>> = repo.observePlaylistCounts()
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), emptyMap())

    fun playlist(id: String): Flow<Playlist?> = repo.playlists.observe(id)

    fun playlistEpisodes(id: String): Flow<List<EpisodeWithPodcast>> = repo.observePlaylistEpisodes(id)

    fun createPlaylist(name: String, filters: PlaylistFilters) {
        viewModelScope.launch {
            val id = repo.createPlaylist(name, filters)
            navigate(Screen.PlaylistDetail(id))
        }
    }

    fun updatePlaylist(id: String, name: String, filters: PlaylistFilters) {
        viewModelScope.launch { repo.updatePlaylist(id, name, filters) }
    }

    fun deletePlaylist(id: String) {
        viewModelScope.launch {
            repo.deletePlaylist(id)
            if (backStack.lastOrNull() == Screen.PlaylistDetail(id)) back()
            sayWithUndo("Playlist deleted") { repo.restorePlaylist(id) }
        }
    }

    fun queueAll(items: List<EpisodeWithPodcast>) {
        viewModelScope.launch {
            val n = repo.queueAllLast(items.map { it.episode.id })
            say(if (n == 0) "All of these are already queued" else "Added $n episode${if (n == 1) "" else "s"} to the queue")
        }
    }

    // ---- Pins ----
    fun setPinned(podcastId: Long, pinned: Boolean) {
        viewModelScope.launch { repo.setPinned(podcastId, pinned) }
    }

    // ---- Sync account ----
    val syncConfigured get() = app.sync.supabase.configured
    val session = app.sync.supabase.session
    val syncStatus = app.sync.status
    var signingIn by mutableStateOf(false)
        private set
    var signInError by mutableStateOf<String?>(null)
        private set

    fun signIn(email: String, password: String) {
        if (signingIn) return
        viewModelScope.launch {
            signingIn = true
            signInError = null
            try {
                app.sync.supabase.signIn(email, password)
                app.sync.resetForNewAccount()
                say(if (app.sync.sync("sign-in")) "Signed in and synced" else "Signed in. Sync will retry shortly")
                com.earshot.app.push.Push.register(app)
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                signInError = e.message ?: "Couldn't sign in"
            } finally {
                signingIn = false
            }
        }
    }

    /** When the server ended the session by itself (Settings > Sync says so), or 0. */
    val sessionEndedAt = app.sync.supabase.sessionEndedAt
    var signingOut by mutableStateOf(false)
        private set

    /**
     * Row 26 (A20): first removes this phone's notification registration (best effort, a few seconds
     * at most), then signs out, so the old account's new-episode notifications stop coming here.
     */
    fun signOut() {
        if (signingOut) return
        signingOut = true
        viewModelScope.launch {
            try {
                com.earshot.app.push.Push.unregister(app)
            } finally {
                app.sync.supabase.signOut()
                signingOut = false
            }
        }
    }

    // ---- Row 30: change password (I3), delete account (I2), exports (H13) ----
    var accountBusy by mutableStateOf(false)
        private set
    var accountError by mutableStateOf<String?>(null)
        private set

    fun clearAccountError() {
        accountError = null
    }

    /** Checks the current password, then saves the new one. [onDone] runs only when it worked. */
    fun changePassword(current: String, next: String, again: String, onDone: () -> Unit) {
        if (accountBusy) return
        com.earshot.app.data.sync.AccountRules.passwordProblem(current, next, again)?.let {
            accountError = it
            return
        }
        viewModelScope.launch {
            accountBusy = true
            accountError = null
            try {
                app.sync.supabase.changePassword(current, next)
                say("Password changed. Use the new one on the web too.")
                onDone()
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                accountError = e.message ?: "Couldn't change the password"
            } finally {
                accountBusy = false
            }
        }
    }

    /**
     * Deletes the account and everything in it on the server (delete-account function), then signs out
     * here. The phone keeps its library unless [clearPhone], which empties it and restarts Earshot.
     */
    fun deleteAccount(typed: String, clearPhone: Boolean, onDone: () -> Unit) {
        if (accountBusy || !com.earshot.app.data.sync.AccountRules.deleteConfirmed(typed)) return
        viewModelScope.launch {
            accountBusy = true
            accountError = null
            try {
                val res = app.sync.supabase.function("delete-account", org.json.JSONObject().put("confirm", typed))
                if (!res.optBoolean("ok")) throw java.io.IOException(res.optString("error").ifBlank { "The server didn't confirm the delete" })
                app.sync.supabase.signOut()
                onDone()
                if (clearPhone) {
                    com.earshot.app.data.ClearPhone.clearAndRestart(app)
                } else {
                    say("Account deleted. This phone kept its library; you're signed out.")
                }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                accountError = when ((e as? com.earshot.app.data.sync.SupabaseException)?.status) {
                    404 -> "The delete-account function isn't set up on the server yet."
                    else -> e.message ?: "Couldn't delete the account"
                }
            } finally {
                accountBusy = false
            }
        }
    }

    /** Subscriptions (this phone's library, without the phone-only Articles show) as OPML. */
    fun exportOpml(uri: Uri) {
        viewModelScope.launch {
            try {
                val feeds = repo.podcasts.getAll()
                    .filter { !com.earshot.app.data.articles.Articles.isLocalFeed(it.feedUrl) }
                    .map { com.earshot.app.data.feed.OpmlFeed(it.title, it.feedUrl) }
                val text = com.earshot.app.data.export.Exports.opml(feeds, System.currentTimeMillis())
                writeText(uri, text, bom = false)
                say("Saved ${feeds.size} subscriptions")
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                say("Export failed: ${e.message}")
            }
        }
    }

    /** Listening history (phone, car and web, as synced to this phone) as CSV. */
    fun exportListensCsv(uri: Uri) {
        viewModelScope.launch {
            try {
                val listens = app.db.listens().observeAll().first()
                writeText(uri, com.earshot.app.data.export.Exports.listensCsv(listens), bom = true)
                say("Saved ${listens.size} listening stretches")
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                say("Export failed: ${e.message}")
            }
        }
    }

    /** UTF-8 text to a file the person chose; CSV gets a byte-order mark so Excel reads accents right. */
    private suspend fun writeText(uri: Uri, text: String, bom: Boolean) = withContext(Dispatchers.IO) {
        val out = app.contentResolver.openOutputStream(uri, "wt") ?: throw java.io.IOException("Couldn't open the file")
        out.use {
            if (bom) it.write(byteArrayOf(0xEF.toByte(), 0xBB.toByte(), 0xBF.toByte()))
            it.write(text.toByteArray(Charsets.UTF_8))
        }
    }

    fun syncNow() {
        viewModelScope.launch {
            say(if (app.sync.sync("Sync now")) "Synced" else "Sync failed: ${app.sync.status.value.error ?: "not signed in"}")
        }
    }

    // ---- Transcripts and bookmarks (phase 6) ----
    val transcripts = app.transcripts

    fun transcript(episodeId: String): Flow<LoadedTranscript?> = transcripts.observe(episodeId)

    /** Ids of episodes with a saved transcript. */
    val transcriptIds: StateFlow<Set<String>> = app.db.transcripts().observeIds()
        .combine(app.db.bookTexts().observeIds()) { episodes, books -> (episodes + books).toSet() }
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), emptySet())

    val transcribing: StateFlow<Map<String, TranscribeState>> = transcripts.transcribing

    val bookmarks: StateFlow<List<Bookmark>> = transcripts.observeBookmarks()
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), emptyList())

    fun bookmarksFor(episodeId: String): Flow<List<Bookmark>> = transcripts.observeBookmarks(episodeId)

    fun episode(id: String): Flow<EpisodeWithPodcast?> = repo.observeEpisode(id)

    val signedIn: Boolean get() = app.sync.canSync

    /** Bookmarks the playing moment. */
    fun bookmarkNow() {
        val id = nowPlaying.value.episodeId ?: return
        val pos = nowPlaying.value.positionMs
        viewModelScope.launch {
            val b = transcripts.addBookmark(id, pos)
            say(if (b != null) "Bookmarked at ${formatClock(b.positionMs)}" else "Couldn't bookmark this episode")
        }
    }

    /** Phase 13: a short title for a bookmark from its transcript passage (Gemini). */
    fun titleBookmark(b: Bookmark) {
        viewModelScope.launch {
            try {
                say("Making a title…")
                val t = transcripts.autoTitle(b, force = true)
                say(if (t == null) "No transcript text at this bookmark yet" else "Titled: $t")
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                say(e.message ?: "Couldn't make a title")
            }
        }
    }

    fun updateBookmark(b: Bookmark) {
        viewModelScope.launch { transcripts.updateBookmark(b) }
    }

    fun deleteBookmark(b: Bookmark) {
        viewModelScope.launch {
            transcripts.deleteBookmark(b)
            sayWithUndo("Bookmark deleted") { transcripts.updateBookmark(b.copy(deleted = false)) }
        }
    }

    /** Plays an episode from a moment, if it's still in the library. */
    // ---- Phase 20 (C5): "Continue here" when the web player or another phone is playing ----

    data class HandoffOffer(val holder: Handoff.Holder, val title: String, val podcastTitle: String)

    var handoffOffer by mutableStateOf<HandoffOffer?>(null)
        private set

    /** On opening the app: is another device playing (or did it just pause)? */
    fun checkHandoff() {
        if (!app.sync.canSync) return
        viewModelScope.launch {
            val h = Handoff.fetch(app, app.sync.supabase)
            val here = nowPlaying.value
            if (h == null || !Handoff.offer(h, Handoff.deviceId(app), System.currentTimeMillis()) ||
                (here.episodeId == h.episodeId && here.isPlaying)
            ) {
                handoffOffer = null
                return@launch
            }
            val item = repo.episodes.getWithPodcast(h.episodeId)
            handoffOffer = item?.let { HandoffOffer(h, it.episode.title, it.podcastTitle) }
        }
    }

    fun continueHere() {
        val o = handoffOffer ?: return
        handoffOffer = null
        playAt(o.holder.episodeId, o.holder.positionMs)
    }

    fun dismissHandoff() {
        handoffOffer = null
    }

    /** Row 34 (D2): a tap in Recently played resumes the episode from its saved place. */
    fun playFromHistory(episodeId: String) {
        viewModelScope.launch {
            val item = repo.episodes.getWithPodcast(episodeId)
            if (item == null) {
                say("That episode isn't in your library any more")
                return@launch
            }
            player.play(item)
        }
    }

    /** [cause]: why, for the jump record (row 34, B2) when the episode is already playing. */
    /** What the bookmark reel plays for [list], in that order: downloaded audio first, else the stream. */
    suspend fun reelClips(list: List<Bookmark>): List<ReelClip> = list.mapNotNull { b ->
        val e = repo.episodes.get(b.episodeId)
        val file = e?.localPath?.let { java.io.File(it) }?.takeIf { e.downloadState == com.earshot.app.data.db.DownloadState.DONE && it.exists() }
        val uri = file?.let { android.net.Uri.fromFile(it).toString() } ?: e?.audioUrl ?: b.audioUrl ?: return@mapNotNull null
        if (com.earshot.app.playback.MediaSupport.of(uri, e?.mimeType) == com.earshot.app.playback.MediaSupport.Kind.HLS) return@mapNotNull null
        ReelClip(b.id, b.title?.ifBlank { null } ?: b.episodeTitle, b.podcastTitle, uri, b.startMs, b.endMs)
    }

    fun playAt(episodeId: String, positionMs: Long, cause: String = com.earshot.app.data.history.JumpCause.SEEK) {
        viewModelScope.launch {
            val item = repo.episodes.getWithPodcast(episodeId)
            if (item == null) {
                say("That episode isn't in your library any more")
                return@launch
            }
            player.playAt(item, positionMs, cause)
        }
    }

    /** Fetches the feed's transcript now (when opening the transcript page). Errors are shown on the page. */
    var feedTranscriptError by mutableStateOf<String?>(null)
        private set
    var fetchingTranscript by mutableStateOf(false)
        private set

    fun fetchFeedTranscript(episodeId: String) {
        if (fetchingTranscript) return
        viewModelScope.launch {
            val e = repo.episodes.get(episodeId) ?: return@launch
            if (e.transcriptUrl == null) return@launch
            fetchingTranscript = true
            feedTranscriptError = null
            try {
                transcripts.ensureFeedTranscript(e)
            } catch (ex: CancellationException) {
                throw ex
            } catch (ex: Exception) {
                feedTranscriptError = ex.message ?: ex.toString()
            } finally {
                fetchingTranscript = false
            }
        }
    }

    fun transcribeWithGemini(episodeId: String) {
        // Audiobooks B4: a book is transcribed by the chapter, with the cost shown first.
        if (com.earshot.app.data.books.Books.isBook(episodeId)) {
            viewModelScope.launch { repo.episodes.get(episodeId)?.let { navigate(Screen.BookChapters(it.podcastId)) } }
            return
        }
        if (!app.sync.canSync) {
            say("Sign in first (Settings > Sync): transcribing goes through your Supabase project")
            return
        }
        transcripts.requestTranscription(episodeId)
        say("Transcribing with Deepgram. This takes about a minute; you can leave the app")
    }

    fun cancelTranscription(episodeId: String) = transcripts.cancelTranscription(episodeId)

    // Search across transcripts
    var transcriptQuery by mutableStateOf("")
    var transcriptResults by mutableStateOf<List<TranscriptHit>>(emptyList())
        private set
    var searchingTranscripts by mutableStateOf(false)
        private set
    private var transcriptSearchJob: Job? = null

    fun searchTranscripts(query: String) {
        transcriptQuery = query
        transcriptSearchJob?.cancel()
        if (query.isBlank()) {
            transcriptResults = emptyList()
            return
        }
        transcriptSearchJob = viewModelScope.launch {
            delay(250) // typing
            searchingTranscripts = true
            try {
                transcriptResults = transcripts.search(query)
            } finally {
                searchingTranscripts = false
            }
        }
    }

    // Markdown export: MainActivity hands these to the share sheet.
    private val _shares = Channel<ShareRequest>(Channel.BUFFERED)
    val shares: Flow<ShareRequest> = _shares.receiveAsFlow()

    private fun share(result: Pair<String, String>?, missing: String) {
        if (result == null) say(missing) else _shares.trySend(ShareRequest(result.first, result.second))
    }

    fun exportEpisodeBookmarks(episodeId: String) {
        viewModelScope.launch { share(transcripts.exportEpisodeBookmarks(episodeId), "Nothing to export") }
    }

    fun exportTranscript(episodeId: String) {
        viewModelScope.launch { share(transcripts.exportTranscript(episodeId), "This episode has no transcript yet") }
    }

    fun exportAllBookmarks() {
        viewModelScope.launch {
            if (transcripts.allBookmarks().isEmpty()) say("No bookmarks yet") else share(transcripts.exportAllBookmarks(), "")
        }
    }

    // ---- Row 33 (E1, E2): Names and terms, word fixes ----
    val podcastTerms = app.podcastTerms

    /** The show's saved list and fixes (null until one is saved; then [podcastTerms].showTerms fills in). */
    fun podcastTermsRow(feedUrl: String) = podcastTerms.observe(feedUrl)

    fun saveTerms(podcastId: Long, terms: List<String>) {
        viewModelScope.launch {
            val p = app.db.podcasts().get(podcastId) ?: return@launch
            podcastTerms.setTerms(p, terms)
            say("Names and terms saved")
        }
    }

    fun resetTerms(podcastId: Long) {
        viewModelScope.launch {
            val p = app.db.podcasts().get(podcastId) ?: return@launch
            podcastTerms.resetTerms(p)
        }
    }

    /** "Correct to…": fixes [from] everywhere in the show's transcripts (shown, not rewritten). */
    fun addWordFix(podcastId: Long, from: String, to: String) {
        viewModelScope.launch {
            val p = app.db.podcasts().get(podcastId) ?: return@launch
            podcastTerms.addFix(p, from, to)
            say("\"$from\" now shows as \"$to\" in ${p.title}")
        }
    }

    fun removeWordFix(podcastId: Long, from: String) {
        viewModelScope.launch {
            val p = app.db.podcasts().get(podcastId) ?: return@launch
            podcastTerms.removeFix(p, from)
        }
    }

    /** Phase 19: through the service, so a timed transcript lets it land on a sentence start. */
    fun skipBack() = player.skipBackSnapped()
    /** Phase 14: during a found ad (Found ads = Show a Skip ad button), forward skips the ad, as in the car. */
    fun skipForward() {
        if (currentAd.value != null) skipAd() else player.skipBy(currentPrefs.value.skipForwardMs)
    }

    // ---- Row 36: triage and library extras ----

    /** D8: Queue or Archive in an episode's details moves on to the next New Episode. */
    val autoAdvance: StateFlow<Boolean> = Settings.autoAdvance(app)
    fun setAutoAdvance(on: Boolean) = Settings.setAutoAdvance(app, on)

    /** D13: the quiet "why it's here" line. */
    val whyHereOn: StateFlow<Boolean> = Settings.whyHere(app)
    fun setWhyHere(on: Boolean) = Settings.setWhyHere(app, on)

    /** D6: New Episodes by date or by show, and its quick filters. */
    val inboxView: StateFlow<Settings.InboxView> = Settings.inboxView(app)
    fun setInboxView(v: Settings.InboxView) = Settings.setInboxView(app, v)

    /** D7: when New Episodes was last left; read once when it opens, so the line stays put while she's there. */
    fun inboxLastLooked(): Long = Settings.inboxLastLooked(app)
    fun markInboxLooked() = Settings.setInboxLastLooked(app, System.currentTimeMillis())

    /** D9: the podcast page's chip, remembered per podcast. */
    fun podcastFilter(feedUrl: String) = com.earshot.app.data.Triage.PageFilter.of(Settings.podcastFilter(app, feedUrl))
    fun setPodcastFilter(feedUrl: String, f: com.earshot.app.data.Triage.PageFilter) = Settings.setPodcastFilter(app, feedUrl, f.key)

    /** D10: star or unstar. */
    fun setStarred(item: EpisodeWithPodcast, starred: Boolean) {
        viewModelScope.launch {
            repo.setStarred(item.episode.id, starred)
            app.sync.request("star")
            say(if (starred) "Starred: kept in New Episodes and its download is kept" else "Star removed")
        }
    }

    /** D16: the pinned shows in the order given (also the car's Podcasts order). */
    fun setPinnedOrder(ids: List<Long>) {
        viewModelScope.launch { repo.setPinnedOrder(ids) }
    }

    /** What the rules need about one episode. */
    private fun com.earshot.app.data.db.TriageRow.toTriage() = com.earshot.app.data.TriageEp(
        id = id,
        show = podcastId.toString(),
        title = title,
        pubDate = pubDate,
        durationMs = if (feedDurationMs > 0) feedDurationMs else durationMs,
        positionMs = positionMs,
        played = played,
        lastPlayedAt = lastPlayedAt,
        inInbox = inInbox,
        queued = queued,
        changedAt = changedAt,
        starred = starred,
    )

    /**
     * D11, D12, D13: what New Episodes rows say beyond the basics (part, rerun, "why it's here"),
     * worked out off the main thread from every episode of the shows in New Episodes.
     */
    val inboxNotes: StateFlow<Map<String, EpisodeNotes>> = repo.observeInboxShowRows()
        .mapLatest { rows ->
            kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.Default) {
                val out = HashMap<String, EpisodeNotes>()
                for (group in rows.map { it.toTriage() }.groupBy { it.show }.values) {
                    val parts = com.earshot.app.data.Triage.partInfos(group)
                    val byId = group.associateBy { it.id }
                    for (e in group.filter { it.inInbox }) {
                        val part = parts[e.id]
                        val rerun = com.earshot.app.data.Triage.rerun(e, group)
                        val original = rerun?.originalId?.let { byId[it] }
                        out[e.id] = EpisodeNotes(
                            part = part,
                            partButton = part?.queueLabel(com.earshot.app.data.Triage.partNumbers(part.earlierUnplayed, group)),
                            rerun = rerun != null,
                            rerunNote = original?.takeIf { com.earshot.app.data.Triage.playedOriginal(it) }
                                ?.let { "You played the original on ${formatDate(it.lastPlayedAt)}" },
                            why = com.earshot.app.data.Triage.whyHere(e, group),
                        )
                    }
                }
                out as Map<String, EpisodeNotes>
            }
        }
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), emptyMap())

    /** D12: "Queue part 1 first": the earlier unplayed parts go just before this one (or all to the end). */
    fun queueEarlierPartsFirst(item: EpisodeWithPodcast, earlier: List<String>) {
        if (earlier.isEmpty()) return
        val ids = earlier + item.episode.id
        undoable(ids, { n -> "Queued ${earlier.size} earlier part${if (earlier.size == 1) "" else "s"} first" }) {
            val order = com.earshot.app.data.Triage.queueEarlierFirst(repo.queueIdsNow(), item.episode.id, earlier)
            repo.setQueueOrder(order, newlyQueued = ids)
            ids.size
        }
    }

    /** D5: a one-shot sort of the queue, with Undo (puts the old order back). */
    fun sortQueue(sort: com.earshot.app.data.Triage.QueueSort, keepTop: Int) {
        viewModelScope.launch {
            val queue = repo.episodes.getQueue()
            if (queue.size < 2) return@launch
            val before = queue.map { it.episode.id }
            val titles = library.value.associate { it.podcast.id to it.podcast.title }
            val items = queue.map {
                com.earshot.app.data.TriageEp(
                    id = it.episode.id,
                    show = it.episode.podcastId.toString(),
                    showTitle = titles[it.episode.podcastId] ?: it.podcastTitle,
                    pubDate = it.episode.pubDate,
                    durationMs = it.episode.durationMs,
                    positionMs = it.episode.positionMs,
                )
            }
            val after = com.earshot.app.data.Triage.sortQueue(items, sort, keepTop)
            if (after == before) {
                say("The queue is already in that order")
                return@launch
            }
            repo.reorderQueue(after)
            sayWithUndo("Queue sorted: ${sort.label.lowercase()}") { repo.reorderQueue(before) }
        }
    }

    /** D6: queue every listed New Episode (end of the queue, newest last), with Undo. */
    fun queueAllLast(ids: List<String>) {
        if (ids.isEmpty()) return
        undoable(ids, { n -> "Queued $n episode${if (n == 1) "" else "s"}" }) {
            for (id in ids) repo.queueLast(id)
            ids.size
        }
    }

    /** D6: archive these New Episodes (a show's "Archive all", or "Keep newest"), with Undo. */
    fun archiveMany(ids: List<String>) {
        if (ids.isEmpty()) return
        undoable(ids, { n -> "Archived $n episode${if (n == 1) "" else "s"}" }) {
            for (id in ids) repo.archive(id)
            ids.size
        }
    }

    /** D14: loose ends she let go (not offered again; nothing else changes). */
    val looseEndsLetGo: StateFlow<Set<String>> = Settings.looseEndsLetGo(app)

    fun letGo(item: EpisodeWithPodcast) {
        val before = looseEndsLetGo.value
        Settings.setLooseEndsLetGo(app, before + item.episode.id)
        sayWithUndo("Let go. It stays in Continue listening.") { Settings.setLooseEndsLetGo(app, looseEndsLetGo.value - item.episode.id) }
    }
}

/** Row 36: what a New Episodes row says beyond the basics (D11, D12, D13). */
data class EpisodeNotes(
    val part: com.earshot.app.data.Triage.PartInfo? = null,
    /** "Queue part 1 first", when an earlier part is unplayed. */
    val partButton: String? = null,
    val rerun: Boolean = false,
    /** "You played the original on Mar 3". */
    val rerunNote: String? = null,
    /** "You finished 9 of the last 10 from this show". */
    val why: String? = null,
) {
    /** The small labels on the row. */
    val chips: List<String> get() = listOfNotNull(part?.label, "Rerun".takeIf { rerun })
}

/** Phase 16: a snackbar message, optionally with one action (Undo). */
class UiMessage(val text: String, val actionLabel: String? = null, val onAction: (() -> Unit)? = null)
