package com.earshot.app.playback

import androidx.core.net.toUri
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.net.Uri
import android.os.Bundle
import android.os.SystemClock
import android.text.format.DateFormat
import android.util.Log
import android.widget.Toast
import androidx.annotation.OptIn
import androidx.media3.common.AudioAttributes
import android.media.AudioDeviceCallback
import android.media.AudioDeviceInfo
import android.media.AudioManager
import androidx.media3.common.C
import androidx.media3.common.MediaItem
import androidx.media3.common.MediaMetadata
import androidx.media3.common.PlaybackException
import androidx.media3.common.Player
import androidx.media3.common.util.UnstableApi
import androidx.media3.datasource.HttpDataSource
import com.earshot.app.data.books.Books
import com.earshot.app.data.books.ChapterEndWatch
import androidx.media3.exoplayer.DefaultRenderersFactory
import androidx.media3.exoplayer.ExoPlayer
import androidx.media3.exoplayer.audio.AudioSink
import androidx.media3.exoplayer.audio.DefaultAudioSink
import androidx.media3.exoplayer.source.DefaultMediaSourceFactory
import androidx.media3.session.DefaultMediaNotificationProvider
import androidx.media3.session.LibraryResult
import androidx.media3.session.MediaConstants
import androidx.media3.session.MediaLibraryService
import androidx.media3.session.MediaSession
import androidx.media3.session.MediaSession.MediaItemsWithStartPosition
import androidx.media3.session.SessionCommand
import androidx.media3.session.SessionError
import androidx.media3.session.SessionResult
import com.earshot.app.EarshotApp
import com.earshot.app.R
import com.earshot.app.data.AdTrim
import com.earshot.app.data.ai.AdSkip
import com.earshot.app.data.ai.Highlight
import com.earshot.app.data.ai.HighlightsDone
import com.earshot.app.data.ai.HighlightsPlan
import com.earshot.app.data.ai.HighlightsPlay
import com.earshot.app.data.ai.MutedTopics
import com.earshot.app.data.ai.AdSpan
import com.earshot.app.data.history.JumpCause
import com.earshot.app.data.ai.AiKinds
import com.earshot.app.data.ai.EpisodeAiStore
import com.earshot.app.data.PlaybackPrefs
import com.earshot.app.data.feed.SkippedChapters
import com.earshot.app.data.PlaylistJson
import com.earshot.app.data.Handoff
import com.earshot.app.data.Settings
import com.earshot.app.data.SleepSchedule
import com.earshot.app.data.VoiceMatch
import com.earshot.app.data.db.EpisodeWithPodcast
import com.earshot.app.ui.MainActivity
import com.google.common.collect.ImmutableList
import com.google.common.util.concurrent.Futures
import com.google.common.util.concurrent.ListenableFuture
import com.google.common.util.concurrent.SettableFuture
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.drop
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.flatMapLatest
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.flow.flowOn
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlin.math.abs

private const val TAG = "Earshot"

/** Apps that send voice requests: the Google app (Assistant and Gemini), Android Auto and the car assistant. */
private val VOICE_CONTROLLERS = setOf(
    "com.google.android.googlequicksearchbox",
    "com.google.android.projection.gearhead",
    "com.google.android.carassistant",
)

/**
 * Owns the ExoPlayer and the media session. The app, the notification, lock screen, headset buttons
 * and Android Auto all talk to this session.
 *
 * The queue lives in the database. The player holds a copy of it (the playing episode first, then
 * the rest of the queue) so Android Auto can show the whole queue, but it never moves on by itself:
 * it pauses at the end of each episode, which is then marked played (leaving the queue), and the
 * next queued episode is loaded at its saved position. Whatever is played goes to the top of the
 * queue. Play position is saved every few seconds.
 */
@OptIn(UnstableApi::class)
@kotlin.OptIn(ExperimentalCoroutinesApi::class)
class PlaybackService : MediaLibraryService() {
    private var session: MediaLibrarySession? = null
    private lateinit var player: ExoPlayer
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main)
    private var saveJob: Job? = null
    private val app get() = application as EarshotApp
    private val repo get() = app.repository
    private val listening by lazy { ListeningLog(app) }
    private val jumpLog by lazy { JumpLog(app) } // row 34 (B2)

    override fun onCreate() {
        super.onCreate()
        // Audiobooks phase 1: book covers are Earshot's own files; Android Auto may read them.
        try {
            grantUriPermission(
                "com.google.android.projection.gearhead",
                com.earshot.app.data.books.BookLibrary.coverFolderUri(this),
                android.content.Intent.FLAG_GRANT_READ_URI_PERMISSION or android.content.Intent.FLAG_GRANT_PREFIX_URI_PERMISSION,
            )
        } catch (e: Exception) {
            Log.w(TAG, "Couldn't share book covers with Android Auto", e)
        }
        // Phase 20 (C1): follow where the sound goes, for per-output profiles.
        audioManager.registerAudioDeviceCallback(deviceCallback, android.os.Handler(android.os.Looper.getMainLooper()))
        // Our own audio chain, for Smart Speed and Voice Boost.
        val renderers = object : DefaultRenderersFactory(this) {
            override fun buildAudioSink(
                context: Context,
                enableFloatOutput: Boolean,
                enableAudioOutputPlaybackParams: Boolean,
            ): AudioSink = DefaultAudioSink.Builder(context)
                .setEnableFloatOutput(enableFloatOutput)
                .setEnableAudioOutputPlaybackParameters(enableAudioOutputPlaybackParams)
                .setAudioProcessorChain(audio)
                .build()
        }
        // Phase 14b: about 10 minutes buffered ahead when streaming, and a disk cache of streamed audio.
        player = ExoPlayer.Builder(this, renderers)
            .setMediaSourceFactory(DefaultMediaSourceFactory(StreamCache.dataSourceFactory(this)))
            .setLoadControl(StreamCache.loadControl())
            .setAudioAttributes(
                AudioAttributes.Builder()
                    .setUsage(C.USAGE_MEDIA)
                    .setContentType(C.AUDIO_CONTENT_TYPE_SPEECH)
                    .build(),
                /* handleAudioFocus = */ true,
            )
            .setHandleAudioBecomingNoisy(true) // pause when headphones unplug
            .setWakeMode(C.WAKE_MODE_NETWORK)
            .build()
        player.setPauseAtEndOfMediaItems(true)
        player.addListener(listener)
        app.appScope.launch(Dispatchers.IO) { runCatching { StreamCache.dropStale(applicationContext) } }
        listening.finishOrphans()
        jumpLog.trim()
        // Row 25 (A17): a sleep timer running when Android stopped the app comes back with its time left.
        app.player.restoreSleepTimer()
        skipPlayer = SkipLengthPlayer(player)
        skipPlayer.onJump = ::jumpTo
        skipPlayer.onNext = ::smartNext
        skipPlayer.snapBack = { raw, from -> snapToSentence(raw, from) }
        // Row 26 (A4): the lock screen and the car show a plain sentence, not "Source error".
        skipPlayer.friendlyError = { e -> PlaybackErrors.message(errorKind(e)) }
        prefs = PlaybackPrefs.resolve(Settings.playbackDefaults(this).value, null)
        player.setPlaybackSpeed(prefs.speed)
        audio.strength = prefs.smartSpeedStrength // row 28 (B11), before the first audio is configured

        val openApp = PendingIntent.getActivity(
            this,
            0,
            Intent(this, MainActivity::class.java),
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT,
        )
        session = MediaLibrarySession.Builder(this, skipPlayer, LibraryCallback())
            .setSessionActivity(openApp)
            .setMediaButtonPreferences(buttons())
            .build()
        setMediaNotificationProvider(
            DefaultMediaNotificationProvider.Builder(this).build().apply { setSmallIcon(R.drawable.ic_notification) },
        )

        // Apply the loaded episode's settings (its podcast's, else the defaults) whenever the
        // episode or either set of settings changes.
        scope.launch {
            loadedEpisodeId
                .flatMapLatest { id -> if (id == null) flowOf(null) else repo.episodes.observeWithPodcast(id) }
                .map { it?.episode?.podcastId }
                .distinctUntilChanged()
                .flatMapLatest { pid -> if (pid == null) flowOf(null) else repo.podcasts.observe(pid) }
                .combine(OutputProfiles.effectiveDefaults(this@PlaybackService)) { podcast, defaults -> // phase 20: per output
                    PlaybackPrefs.resolve(defaults, podcast)
                }
                .distinctUntilChanged()
                .collect(::applyPrefs)
        }

        // Keep the player's copy of the queue up to date, without interrupting the playing episode.
        scope.launch {
            repo.observeQueue().collect {
                syncPlaylist(it)
                updateQueueTitle(it)
            }
        }

        // Android Auto caches browse lists: tell it when one changes. The database reports every
        // write (including the position saves every few seconds), so compare a signature that leaves
        // out the play position and only notify when it really changed.
        scope.launch {
            repo.observeQueue().map { list -> list.map(::signature) }.distinctUntilChanged().drop(1)
                .collect { session?.notifyChildrenChanged(EpisodeMedia.QUEUE, it.size, null) }
        }
        scope.launch {
            // Phase 13: Continue listening (its row in the Queue tab, and its list).
            repo.episodes.observeContinue(CONTINUE_LIMIT).map { list -> list.map { it.episode.id to it.episode.title } }.distinctUntilChanged().drop(1)
                .collect {
                    session?.notifyChildrenChanged(EpisodeMedia.CONTINUE, it.size, null)
                    session?.notifyChildrenChanged(EpisodeMedia.QUEUE, repo.episodes.getQueue().size + 4, null)
                }
        }
        scope.launch {
            repo.observeInbox().map { list -> list.map(::signature) }.distinctUntilChanged().drop(1)
                .collect { session?.notifyChildrenChanged(EpisodeMedia.INBOX, it.size, null) }
        }
        scope.launch {
            repo.observeLibrary()
                .map { list -> list.map { Triple(it.podcast.id, it.podcast.title + "|" + it.podcast.pinned, it.podcast.imageUrl) } }
                .distinctUntilChanged().drop(1)
                .collect { session?.notifyChildrenChanged(EpisodeMedia.PODCASTS, it.size, null) }
        }
        scope.launch {
            // Each podcast's episode list (only the podcasts whose episodes changed), from the newest episodes.
            var last: Map<Long, List<EpisodeSignature>>? = null
            repo.observeLatest()
                .map { list -> list.groupBy({ it.episode.podcastId }, ::signature) }
                .distinctUntilChanged()
                .collect { byPodcast ->
                    val before = last
                    last = byPodcast
                    if (before == null) return@collect
                    val s = session ?: return@collect
                    for (id in byPodcast.keys + before.keys) {
                        if (byPodcast[id] != before[id]) {
                            s.notifyChildrenChanged(EpisodeMedia.PODCAST_PREFIX + id, byPodcast[id]?.size ?: 0, null)
                        }
                    }
                }
        }

        scope.launch {
            // Playlists tab (phase 7): the list of playlists, and each playlist's episodes.
            var last: Map<String, List<String>>? = null
            combine(repo.observePlaylists(), repo.episodes.observePlaylistRows()) { list, rows ->
                val byId = rows.associateBy { it.id }
                list.associate { p ->
                    // What the car shows for each episode, minus the exact play position.
                    p.id to (listOf(p.name) + repo.selectPlaylistIds(PlaylistJson.parse(p.filtersJson), rows).map { id ->
                        byId[id]?.let { "$id|${it.played}|${it.positionMs > 0}|${it.downloadState}|${it.title}|${progressStep(it.positionMs, it.durationMs)}" } ?: id
                    })
                }
            }
                .flowOn(Dispatchers.Default)
                .distinctUntilChanged()
                .collect { now ->
                    val before = last
                    last = now
                    if (before == null) return@collect
                    val s = session ?: return@collect
                    if (now.keys.toList() != before.keys.toList() || now.any { (id, v) -> before[id]?.firstOrNull() != v.first() }) {
                        s.notifyChildrenChanged(EpisodeMedia.PLAYLISTS, now.size, null)
                    }
                    for ((id, v) in now) if (before[id] != v) s.notifyChildrenChanged(EpisodeMedia.PLAYLIST_PREFIX + id, v.size - 1, null)
                }
        }
        scope.launch {
            // The "More from <podcast>" row at the top of the Queue tab follows the loaded episode.
            loadedEpisodeId.map { id -> id?.let { repo.episodes.get(it)?.podcastId } }.distinctUntilChanged().drop(1)
                .collect { session?.notifyChildrenChanged(EpisodeMedia.QUEUE, repo.episodes.getQueue().size + 2, null) }
        }

        // Phase 10: chapters to skip and ads to trim follow the loaded episode.
        scope.launch {
            loadedEpisodeId
                .flatMapLatest { id -> if (id == null) flowOf(null) else repo.episodes.observeWithPodcast(id) }
                .collect { ep ->
                    loaded = ep
                    val id = ep?.episode?.id
                    if (id != chaptersFor) {
                        chaptersFor = id
                        chapters = emptyList()
                        chapterJob?.cancel()
                        if (ep != null) chapterJob = scope.launch { setChapters(app.chapters.load(ep.episode)) } else setChapters(emptyList())
                    }
                }
        }
        // Phase 11: chapters generated (here or on another device) replace the empty list.
        scope.launch {
            app.chapters.changes.drop(1).collect {
                val ep = loaded ?: return@collect
                chapterJob?.cancel()
                chapterJob = scope.launch { setChapters(app.chapters.load(ep.episode)) }
            }
        }
        // Phase 11: ads found in the transcript, for automatic skipping.
        scope.launch {
            loadedEpisodeId
                .flatMapLatest<String?, Pair<String?, List<AdSpan>>> { id ->
                    if (id == null) flowOf(null to emptyList())
                    else app.db.episodeAi().observe(id).combine(com.earshot.app.data.labs.AdQuestions.markedAds(app)) { rows, marked ->
                        // Phase 14: Find ads wins; without it, the ad breaks in generated chapters.
                        val found = rows.firstOrNull { it.kind == AiKinds.ADS }?.let { EpisodeAiStore.parseAds(it.dataJson) }
                            ?: rows.firstOrNull { it.kind == AiKinds.CHAPTERS }?.let { r ->
                                AdSkip.fromChapters(EpisodeAiStore.parseChapters(r.dataJson).map { it.startMs to it.title })
                            }
                        // Row 39 (J2): ads she confirmed after a skip count as found ads too.
                        id to (com.earshot.app.data.labs.AdQuestions.merge(found, marked.filter { it.episodeId == id }) ?: emptyList())
                    }
                }
                .collect { (id, list) ->
                    if (id != adsFor) {
                        adsFor = id
                        adsSkipped = emptySet()
                    }
                    ads = list
                }
        }
        // Phase 19 (A5): the show's usual intro in the loaded episode, for the Skip intro button.
        scope.launch {
            loadedEpisodeId.combine(Settings.skipIntro(this@PlaybackService)) { id, on -> id to on }
                .flatMapLatest<Pair<String?, Boolean>, Pair<String?, List<AdSpan>>> { (id, on) ->
                    if (id == null || !on || Books.isBook(id)) flowOf(id to emptyList()) else app.transcripts.observeIntro(id).map { id to it }
                }
                .collect { (id, spans) ->
                    introFor = id
                    intro = spans
                }
        }
        // Phase 19 (A6): where the muted topics come up in the loaded episode, for the Skip topic button.
        scope.launch {
            loadedEpisodeId
                .flatMapLatest<String?, Pair<String?, List<AdSpan>>> { id ->
                    if (id == null) flowOf(null to emptyList())
                    else app.db.episodeAi().observe(id).combine(Settings.mutedTopics(this@PlaybackService)) { rows, muted ->
                        id to MutedTopics.active(rows.firstOrNull { it.kind == AiKinds.TOPICS }?.let { EpisodeAiStore.parseTopics(it.dataJson) }, muted)
                    }
                }
                .collect { (id, spans) ->
                    topicsFor = id
                    topics = spans
                }
        }
        // Phase 19: sentence starts of the loaded episode's timed transcript (skip back, Say that again).
        scope.launch {
            loadedEpisodeId
                .flatMapLatest<String?, Pair<String?, LongArray>> { id ->
                    if (id == null) flowOf(null to LongArray(0))
                    else app.transcripts.observe(id).map { t -> id to (if (t != null && t.timed) SentenceSnap.starts(t.segments) else LongArray(0)) }
                }
                .collect { (id, starts) ->
                    sentencesFor = id
                    sentenceStarts = starts
                }
        }
        // Row 28 (A18): the audio length the loaded episode's transcript was made from, and where its speech ends.
        scope.launch {
            loadedEpisodeId
                .flatMapLatest<String?, Triple<String?, Long, Long>> { id ->
                    if (id == null) flowOf(Triple(null, 0L, 0L))
                    else app.transcripts.observe(id).map { t ->
                        Triple(id, t?.audioDurationMs ?: 0L, if (t != null && t.timed) t.segments.maxOfOrNull { it.endMs } ?: 0L else 0L)
                    }
                }
                .collect { (id, madeFrom, lastEnd) ->
                    transcriptFor = id
                    transcriptMadeFromMs = madeFrom
                    transcriptLastEndMs = lastEnd
                }
        }
        // Phase 24 (lab): the loaded episode's speaker-labelled segments, for per-speaker controls.
        scope.launch {
            loadedEpisodeId
                .flatMapLatest<String?, Pair<String?, List<com.earshot.app.data.transcript.Segment>>> { id ->
                    if (id == null) flowOf(null to emptyList())
                    else app.transcripts.observe(id).map { t -> id to (if (t != null && t.timed) t.segments.filter { it.speaker != null } else emptyList()) }
                }
                .collect { (id, segs) ->
                    labFor = id
                    labSegments = segs
                }
        }
        scope.launch {
            while (isActive) {
                delay(200)
                applySpeakerLab()
            }
        }
        // Row 37 C9: the loaded episode's artwork colour, for the car's play button and progress bar.
        scope.launch {
            loadedEpisodeId.collect { id ->
                if (!CarRows.ACCENT_FROM_ART) return@collect
                val url = id?.let { repo.episodes.getWithPodcast(it) }?.artworkUrl
                val rgb = url?.let { CarAccent.artRgb(this@PlaybackService, it) }
                accent = if (id != null && rgb != null) id to rgb else null
                updateCarAccent()
            }
        }
        // Phase 20 (C4): Finish by, checked when it's set and every 15 s while playing.
        scope.launch { app.player.finishBy.collect { checkFinishBy() } }
        // Phase 20 (C5): a push says another device took playback; check now instead of within 10 s.
        scope.launch { Handoff.nudges.collect { if (player.playWhenReady) handoffReport(claim = false) } }
        scope.launch {
            var ticks = 0
            while (isActive) {
                delay(500)
                if (player.isPlaying && !checkHighlights()) checkSkips()
                if (player.isPlaying) checkChapterEnd() // audiobooks phase 1
                checkSayAgain()
                if (++ticks % (FinishByMath.CHECK_MS / 500).toInt() == 0 && player.isPlaying) checkFinishBy()
                if (ticks % (Handoff.REPORT_MS / 500).toInt() == 0 && player.isPlaying) handoffReport(claim = false)
                updateChapterArt()
                updateCarAccent()
                updateAdButton()
            }
        }

        saveJob = scope.launch {
            var tick = 0
            while (isActive) {
                delay(1_000)
                trackTimeSaved()
                if (++tick % 5 == 0) {
                    flushTimeSaved()
                    if (player.isPlaying) savePosition()
                }
            }
        }
    }

    // ---- Playback settings: speed, Smart Speed, Voice Boost, skip lengths ----

    private val audio = SmartAudioChain()
    private lateinit var skipPlayer: SkipLengthPlayer
    private lateinit var prefs: PlaybackPrefs
    private val loadedEpisodeId = MutableStateFlow<String?>(null)

    private fun applyPrefs(p: PlaybackPrefs) {
        val old = prefs
        prefs = p
        Log.i(TAG, "Playback settings: $p")
        sayAgainFor = null // phase 19: a speed change ends "Say that again"
        if (player.playbackParameters.speed != p.speed) player.setPlaybackSpeed(p.speed)
        checkFinishBy() // phase 20: Finish by works from the new speed
        if (player.skipSilenceEnabled != p.smartSpeed) player.skipSilenceEnabled = p.smartSpeed
        // Row 28 (B11): a new strength takes effect when the player reconfigures its audio, which a quick
        // Smart Speed off-and-on asks for (drained first, so there is no gap or fade).
        if (audio.strength != p.smartSpeedStrength) {
            audio.strength = p.smartSpeedStrength
            if (p.smartSpeed) {
                player.skipSilenceEnabled = false
                player.skipSilenceEnabled = true
            }
        }
        audio.voiceBoost.enabled = p.voiceBoost
        skipPlayer.backMs = p.skipBackMs
        skipPlayer.forwardMs = p.skipForwardMs
        if (old.skipBackMs != p.skipBackMs || old.skipForwardMs != p.skipForwardMs) {
            refreshButtons()
        }
        if (old.speed != p.speed) {
            updateQueueTitle(lastQueue) // row 37 C3: the title's hours are at this speed
            // The speed list and its row at the top of the Queue tab show the current speed.
            session?.notifyChildrenChanged(EpisodeMedia.SPEED, Settings.SPEED_CHOICES.size, null)
            scope.launch { session?.notifyChildrenChanged(EpisodeMedia.QUEUE, repo.episodes.getQueue().size + 1, null) }
        }
    }

    // ---- Skipped chapters and ad trim (phase 10) ----

    private var loaded: EpisodeWithPodcast? = null
    private var chaptersFor: String? = null
    private var chapters: List<com.earshot.app.data.feed.Chapter> = emptyList()

    /** New chapters for the loaded episode: the car's Queue tab shows (or hides) its Chapters row. */
    private fun setChapters(list: List<com.earshot.app.data.feed.Chapter>) {
        val changed = list.size != chapters.size || list.map { it.startMs } != chapters.map { it.startMs }
        chapters = list
        if (!changed) return
        val s = session ?: return
        s.notifyChildrenChanged(EpisodeMedia.CHAPTERS, list.size, null)
        scope.launch { s.notifyChildrenChanged(EpisodeMedia.QUEUE, repo.episodes.getQueue().size + 3, null) }
    }

    /**
     * Phase 16: the lock screen, notification and car show the playing chapter's own picture (Podcasting
     * 2.0 chapters can have one), and the episode's artwork again in chapters without one. Only the
     * metadata changes, so playback isn't interrupted.
     */
    private fun updateChapterArt() {
        val ep = loaded ?: return
        val item = player.currentMediaItem ?: return
        if (item.mediaId != ep.episode.id || chaptersFor != ep.episode.id) return
        val want = (chapters.getOrNull(currentChapterIndex())?.imageUrl?.takeIf { it.startsWith("http") } ?: ep.artworkUrl)?.toUri()
        if (item.mediaMetadata.artworkUri == want) return
        if (chapters.none { it.imageUrl != null } && want == ep.artworkUrl?.toUri()) return
        val index = player.currentMediaItemIndex.takeIf { it >= 0 } ?: return
        val updated = item.buildUpon()
            .setMediaMetadata(item.mediaMetadata.buildUpon().setArtworkUri(want).setArtworkData(null, null).build())
            .build()
        runCatching { player.replaceMediaItem(index, updated) }
            .onFailure { Log.w(TAG, "Chapter art: couldn't update the artwork", it) }
    }

    /** Row 37 C9: (episode id, artwork colour) for the loaded episode, once read. */
    private var accent: Pair<String, Int>? = null

    /** Puts the accent colours on the playing item (metadata only, so playback isn't interrupted). */
    private fun updateCarAccent() {
        val (id, rgb) = accent ?: return
        val item = player.currentMediaItem ?: return
        if (item.mediaId != id) return
        val index = player.currentMediaItemIndex.takeIf { it >= 0 } ?: return
        val updated = CarAccent.withAccent(item, rgb) ?: return
        runCatching { player.replaceMediaItem(index, updated) }
            .onFailure { Log.w(TAG, "Car accent: couldn't update the metadata", it) }
    }

    /** The chapter playing now (by title), for the Chapters row. */
    private fun currentChapterIndex(): Int {
        val pos = player.currentPosition
        return chapters.indexOfLast { it.startMs <= pos }
    }
    private var chapterJob: Job? = null
    private var skippedJson: String? = null
    private var skipped: Set<Long> = emptySet()
    private var adsFor: String? = null
    private var ads: List<AdSpan> = emptyList()
    /** Ads (by start) already skipped while this episode is loaded; going back into one plays it. */
    private var adsSkipped: Set<Long> = emptySet()
    /** Episode whose ad trim result was already shown, so the notice appears once per episode. */
    private var adTrimReportedFor: String? = null

    /** Says what ad trim did, once per episode, so it's clear whether it acted. */
    private fun reportAdTrim(id: String, text: String) {
        if (adTrimReportedFor == id) return
        adTrimReportedFor = id
        Log.i(TAG, "Ad trim: $text")
        Toast.makeText(applicationContext, text, Toast.LENGTH_LONG).show()
    }

    private fun mmss(ms: Long): String = "%d:%02d".format(ms / 60_000, ms / 1000 % 60)

    /**
     * Runs twice a second while playing. Jumps over unticked chapters (carrying on past any that
     * follow), skips ads stitched onto the start, and finishes the episode where ads stitched onto
     * the end begin. Works the same from the app, the notification and Android Auto.
     */
    private fun checkSkips() {
        val ep = loaded ?: return
        val id = player.currentMediaItem?.mediaId ?: return
        if (ep.episode.id != id || player.playbackState != Player.STATE_READY) return
        val pos = player.currentPosition
        val duration = player.duration.takeIf { it > 0 } ?: return
        val extra = when (ep.podcastAdTrim) {
            AdTrim.START, AdTrim.END -> AdTrim.extraMs(ep.episode.feedDurationMs, duration)
            else -> 0L
        }
        if (ep.podcastAdTrim == AdTrim.START || ep.podcastAdTrim == AdTrim.END) {
            when {
                ep.episode.feedDurationMs <= 0 -> reportAdTrim(id, "Ad trim: the feed doesn't give this episode's length yet. Refresh the podcast and try again.")
                extra == 0L -> reportAdTrim(id, "Ad trim: no inserted ads found (file ${mmss(duration)}, feed says ${mmss(ep.episode.feedDurationMs)})")
                ep.podcastAdTrim == AdTrim.END -> reportAdTrim(id, "Ad trim: will skip the last ${mmss(extra)} (inserted ads)")
            }
        }
        if (extra > 0 && ep.podcastAdTrim == AdTrim.START && pos < extra - 1_000) {
            Log.i(TAG, "Ad trim: skipping the first ${extra / 1000} s")
            seekFor(JumpCause.AD, extra)
            adTrimReportedFor = null
            reportAdTrim(id, "Skipped ${mmss(extra)} of inserted ads at the start")
            return
        }
        val endAt = if (extra > 0 && ep.podcastAdTrim == AdTrim.END) duration - extra else duration
        if (endAt < duration && pos >= endAt) {
            Log.i(TAG, "Ad trim: the last ${extra / 1000} s are ads, finishing \"${ep.episode.title}\"")
            finishCurrent(id, playNext = true, atEnd = false)
            return
        }
        if (ep.episode.skippedChapters != skippedJson) {
            skippedJson = ep.episode.skippedChapters
            skipped = SkippedChapters.parse(skippedJson)
        }
        if (ads.isNotEmpty() && adsFor == id && adMode(id) == AdSkip.AUTO) {
            val to = AdSkip.skipTarget(ads, pos, adsSkipped)
            if (to != null) {
                adsSkipped = adsSkipped + ads.filter { it.startMs in pos - 1..to }.map { it.startMs } +
                    listOfNotNull(AdSkip.current(ads, pos)?.startMs)
                if (to >= endAt - 500) {
                    Log.i(TAG, "Found ad runs to the end: finishing \"${ep.episode.title}\"")
                    finishCurrent(id, playNext = true, atEnd = false)
                } else {
                    Log.i(TAG, "Skipping ad: $pos -> $to ms")
                    seekFor(JumpCause.AD, to)
                }
                return
            }
        }
        val target = SkippedChapters.skipTarget(chapters, skipped + chapterRuleSkips(ep.episode.podcastId), pos, duration) ?: return
        if (target >= endAt - 500) {
            Log.i(TAG, "Skipped chapters run to the end: finishing \"${ep.episode.title}\"")
            finishCurrent(id, playNext = true, atEnd = false)
        } else {
            Log.i(TAG, "Skipping chapter: $pos -> $target ms")
            seekFor(JumpCause.CHAPTER_SKIP, target)
        }
    }

    // ---- Audiobooks phase 1: the end of a chapter inside a file ----

    private val chapterWatch = ChapterEndWatch()
    private var chapterSwitching = false
    private var chapterCheckedAt = 0L

    /**
     * Called every half second while playing. When playback runs on into the next chapter of a file
     * with chapters: "Sleep: end of chapter" pauses; a book on "one chapter at a time" keeps its
     * place, goes to the end of the queue and the next queued item plays (only when something else
     * is queued; otherwise the book simply carries on).
     */
    private fun checkChapterEnd() {
        val ep = loaded ?: return
        val id = player.currentMediaItem?.mediaId ?: return
        if (ep.episode.id != id || chaptersFor != id || player.playbackState != Player.STATE_READY) return
        val sleepAtChapter = app.player.sleepTimer.value == SleepTimer.EndOfChapter
        val book = Books.isBook(id)
        if (!sleepAtChapter && !book) {
            chapterWatch.reset()
            return
        }
        val starts = chapters.map { it.startMs }
        // Checks are about half a second apart, but a late one (screen off, a busy phone) must not
        // look like a jump: allow what could have played since the last check, plus 3 s.
        val nowMs = SystemClock.elapsedRealtime()
        val sinceMs = if (chapterCheckedAt == 0L) 500L else (nowMs - chapterCheckedAt).coerceIn(0L, 60_000L)
        chapterCheckedAt = nowMs
        val maxStep = (sinceMs * player.playbackParameters.speed.coerceAtLeast(1f)).toLong() + 3_000L
        if (!chapterWatch.crossed(id, starts, player.currentPosition, maxStepMs = maxStep)) return
        if (sleepAtChapter) {
            Log.i(TAG, "Sleep timer: end of chapter")
            player.pause()
            app.player.endOfChapterReached()
            return
        }
        if (chapterSwitching) return
        chapterSwitching = true
        scope.launch {
            try {
                if (!app.books.oneChapterAtATime(ep.episode.podcastId)) return@launch
                if (repo.queueIdsNow().none { it != id }) return@launch
                if (player.currentMediaItem?.mediaId != id) return@launch
                repo.episodes.savePosition(id, player.currentPosition, System.currentTimeMillis())
                repo.queueLast(id)
                val next = repo.queueHead()?.takeIf { it.episode.id != id } ?: return@launch
                Log.i(TAG, "Book chapter done: \"${next.episode.title}\" takes its turn")
                load(next, EpisodeMedia.startPosition(next), play = player.playWhenReady)
            } finally {
                chapterSwitching = false
            }
        }
    }

    // Phase 19 (B4): chapters the show's rule skips ("always skip chapters named ...").
    private var ruleFor = -1L
    private var ruleVersion = -1
    private var ruleChapters: List<com.earshot.app.data.feed.Chapter>? = null
    private var ruleSkips: Set<Long> = emptySet()

    private fun chapterRuleSkips(podcastId: Long): Set<Long> {
        val version = com.earshot.app.data.ChapterRules.version.value
        if (podcastId != ruleFor || version != ruleVersion || chapters !== ruleChapters) {
            ruleFor = podcastId
            ruleVersion = version
            ruleChapters = chapters
            ruleSkips = com.earshot.app.data.ChapterRules.matching(chapters, com.earshot.app.data.ChapterRules.words(app, podcastId))
        }
        return ruleSkips
    }

    // ---- Phase 19 (A7): the highlights preview ----

    /** The preview of [id], if that is what's playing. Its place isn't saved and it can't finish the episode. */
    private fun previewOf(id: String?): HighlightsPlay? = app.player.highlights.value?.takeIf { id != null && it.episodeId == id }

    /** Plays only [ranges] of episode [id], back to back. The episode's saved place, queue and played state stay as they are. */
    private fun startHighlights(id: String, ranges: List<Highlight>) {
        if (ranges.isEmpty() || Books.isBook(id)) return
        val current = player.currentMediaItem?.mediaId
        val position = player.currentPosition
        val ended = player.playbackState == Player.STATE_ENDED
        scope.launch {
            val ep = repo.episodes.getWithPodcast(id) ?: return@launch
            val running = previewOf(current)
            Log.i(TAG, "Highlights: ${ranges.size} passages of \"${ep.episode.title}\"")
            if (current == id && !ended) {
                savePosition() // does nothing when a preview is already playing
                app.player.setHighlights(HighlightsPlay(id, ep.episode.title, ranges, running?.returnMs ?: position, running?.previousId))
                listening.finish()
                seekFor(JumpCause.HIGHLIGHT, ranges.first().startMs)
                if (player.playbackState == Player.STATE_IDLE) player.prepare()
                player.play()
                return@launch
            }
            if (current != null && !ended && running == null) repo.leaveEpisode(current, position)
            val place = EpisodeMedia.startPosition(ep)
            app.player.setHighlights(HighlightsPlay(id, ep.episode.title, ranges, place, running?.previousId ?: current))
            finishingId = null
            switchingToPreview = true // until the switch, what's still loaded isn't saved: its place was, just above
            try {
                load(ep, ranges.first().startMs, play = true)
            } finally {
                switchingToPreview = false
            }
        }
    }

    private var switchingToPreview = false

    /** Episode [id] was chosen to play properly: a preview of it is over, and it carries on from its own place. */
    private fun dropPreviewOf(id: String) {
        if (previewOf(id) != null) app.player.setHighlights(null)
    }

    /** Twice a second while playing: moves on to the next passage. True while a preview is what's playing. */
    private fun checkHighlights(): Boolean {
        val h = previewOf(player.currentMediaItem?.mediaId) ?: return false
        if (player.playbackState != Player.STATE_READY) return true
        val to = HighlightsPlan.step(h.ranges, player.currentPosition) ?: return true
        if (to == HighlightsPlan.DONE) {
            endHighlights(h, finished = true)
        } else {
            seekFor(JumpCause.HIGHLIGHT, to)
        }
        return true
    }

    /** Pauses, puts the episode back at its own place, and brings back (paused) what was loaded before the preview. */
    private fun endHighlights(h: HighlightsPlay, finished: Boolean) {
        Log.i(TAG, "Highlights: ${if (finished) "played" else "stopped"}, back to ${h.returnMs} ms")
        player.pause()
        player.setPauseAtEndOfMediaItems(true)
        seekFor(JumpCause.HIGHLIGHT, h.returnMs)
        loadedAt = h.episodeId to h.returnMs // nothing to save: the place never moved
        pausedAt = 0L
        app.player.setHighlights(null)
        if (finished) app.player.reportHighlightsDone(HighlightsDone(h.episodeId, h.title))
        val previous = h.previousId?.takeIf { it != h.episodeId } ?: return
        scope.launch {
            val ep = repo.episodes.getWithPodcast(previous)?.takeIf { !it.episode.played } ?: return@launch
            if (player.currentMediaItem?.mediaId != h.episodeId || player.playWhenReady) return@launch // she moved on already
            load(ep, resumeStart(ep), play = false)
        }
    }

    // ---- Rewind after a pause or interruption (phase 13) ----

    private var pausedAt = 0L
    private var pausedId: String? = null
    private var pausedByInterruption = false

    // ---- Phase 20 (C2): the after-drive card ----

    /** When the current drive began (Android Auto connected), or 0 when not driving. */
    private var driveSince = 0L
    private var driveBookmarks = 0
    private val driveFinished = mutableListOf<String>()
    private var driveEndJob: Job? = null

    // ---- Handoff between phone and web (phase 20, C5) ----

    /** When the last claim was sent: a report sent before it may still name the old holder. */
    private var lastClaimSentAt = 0L

    private fun handoffReport(claim: Boolean) {
        if (!app.sync.canSync) return
        val id = player.currentMediaItem?.mediaId ?: return
        val pos = previewOf(id)?.returnMs ?: player.currentPosition // phase 19: never a preview's passage
        val playing = player.playWhenReady
        val sentAt = SystemClock.elapsedRealtime()
        if (claim) lastClaimSentAt = sentAt
        scope.launch {
            val h = Handoff.report(app, app.sync.supabase, id, pos, playing, claim) ?: return@launch
            if (sentAt < lastClaimSentAt) return@launch
            if (h.device != Handoff.deviceId(app) && player.playWhenReady && player.currentMediaItem?.mediaId == id) {
                Log.i(TAG, "Handoff: playing on ${Handoff.label(h)} now, pausing here")
                player.pause()
            }
        }
    }

    // ---- Per-output profiles (phase 20, C1) ----

    private val audioManager by lazy { getSystemService(AudioManager::class.java) }

    private val deviceCallback = object : AudioDeviceCallback() {
        override fun onAudioDevicesAdded(addedDevices: Array<out AudioDeviceInfo>?) = updateOutput()
        override fun onAudioDevicesRemoved(removedDevices: Array<out AudioDeviceInfo>?) = updateOutput()
    }

    private fun updateOutput(car: Boolean = inCar()) {
        val devices = audioManager.getDevices(AudioManager.GET_DEVICES_OUTPUTS)
            .map { OutputProfiles.Device(it.type, it.productName?.toString().orEmpty()) }
        val before = OutputProfiles.current.value
        OutputProfiles.setCurrent(this, devices, car)
        val now = OutputProfiles.current.value
        if (now != before) Log.i(TAG, "Output: ${before.label} -> ${now.label}")
    }

    private fun carConnected() {
        driveEndJob?.cancel()
        if (driveSince == 0L) {
            driveSince = System.currentTimeMillis()
            driveBookmarks = 0
            driveFinished.clear()
            Log.i(TAG, "Drive started (Android Auto connected)")
        }
    }

    /** Android Auto reconnects now and then mid-drive, so the drive only ends after 2 minutes without it. */
    private fun carMaybeGone() {
        driveEndJob?.cancel()
        driveEndJob = scope.launch {
            delay(120_000)
            if (!inCar()) endDrive()
        }
    }

    private fun endDrive() {
        if (driveSince == 0L) return
        val minutes = (System.currentTimeMillis() - driveSince) / 60_000
        driveSince = 0L
        Log.i(TAG, "Drive ended after $minutes min: $driveBookmarks bookmarks, ${driveFinished.size} finished")
        AfterDrive.notify(app, driveBookmarks, driveFinished.toList())
    }

    // ---- Phase 19: sentence starts, "Say that again, slower" ----

    private var sentencesFor: String? = null
    private var sentenceStarts: LongArray = LongArray(0)

    private fun startsForCurrent(): LongArray =
        if (sentencesFor != null && sentencesFor == player.currentMediaItem?.mediaId) sentenceStarts else LongArray(0)

    /** A skip back's target moved to a sentence start, when the playing episode has a timed transcript. */
    private fun snapToSentence(rawTargetMs: Long, fromMs: Long, maxExtraMs: Long = SentenceSnap.MAX_EXTRA_MS): Long =
        SentenceSnap.snapBack(startsForCurrent(), rawTargetMs, fromMs, maxExtraMs)

    /** While "Say that again" plays: the episode, and where it goes back to the listener's speed. */
    private var sayAgainFor: String? = null
    private var sayAgainUntil = 0L

    private fun sayAgain() {
        val id = player.currentMediaItem?.mediaId ?: return
        val pos = if (sayAgainFor == id) sayAgainUntil else player.currentPosition // a second tap keeps the first end
        val from = SentenceSnap.againFrom(startsForCurrent(), pos)
        Log.i(TAG, "Say that again: $pos -> $from ms at ${SAY_AGAIN_SPEED}x")
        sayAgainFor = id
        sayAgainUntil = pos
        player.setPlaybackSpeed(SAY_AGAIN_SPEED)
        seekFor(JumpCause.SAY_AGAIN, from)
        if (!player.playWhenReady) player.play()
    }

    private fun checkSayAgain() {
        val id = sayAgainFor ?: return
        if (player.currentMediaItem?.mediaId != id || player.currentPosition >= sayAgainUntil) endSayAgain()
    }

    private fun endSayAgain() {
        if (sayAgainFor == null) return
        sayAgainFor = null
        Log.i(TAG, "Say that again: back to ${prefs.speed}x")
        player.setPlaybackSpeed(prefs.speed)
        checkFinishBy()
    }

    // ---- Per-speaker controls (phase 24, lab) ----

    private var labFor: String? = null
    private var labSegments: List<com.earshot.app.data.transcript.Segment> = emptyList()
    private var labAdjustFor: String? = null
    private var labAdjustVersion = -1
    private var labAdjust: Map<String, SpeakerLab.Adjust> = emptyMap()
    /** The speed factor the lab has applied on top of the speed playing, and the speed it set. */
    private var labFactor = 1f
    private var labSetSpeed = 0f

    /** Every 200 ms: gives whoever is speaking their level and speed (see SpeakerLab). */
    private fun applySpeakerLab() {
        val id = player.currentMediaItem?.mediaId
        val version = SpeakerLab.version.value
        if (id != labAdjustFor || version != labAdjustVersion) {
            labAdjustFor = id
            labAdjustVersion = version
            labAdjust = if (id != null && SpeakerLab.enabled(app)) SpeakerLab.adjustments(app, id) else emptyMap()
        }
        val active = labAdjust.isNotEmpty() && id == labFor && labSegments.isNotEmpty()
        if (active && !player.isPlaying) return // keep the current speaker's settings while paused
        val speaker = if (active) SpeakerLab.speakerAt(labSegments, player.currentPosition) else null

        val volume = if (!active) 1f else {
            val (byVoice, others) = SpeakerLab.volumes(labAdjust)
            speaker?.let { byVoice[it] } ?: others
        }
        if (abs(player.volume - volume) > 0.01f) player.volume = volume

        val cur = player.playbackParameters.speed
        // Someone else set the speed since (a speed change, Finish by): that's the new base.
        if (labFactor != 1f && abs(cur - labSetSpeed) > 0.001f) labFactor = 1f
        val factor = if (!active || sayAgainFor != null) 1f else speaker?.let { labAdjust[it]?.speed } ?: 1f
        if (abs(factor - labFactor) > 0.001f) {
            val target = (cur / labFactor * factor).coerceIn(0.5f, 4f)
            labFactor = factor
            labSetSpeed = target
            player.setPlaybackSpeed(target)
        }
    }

    // ---- Finish by (phase 20, C4) ----

    /** True while Finish by has the speed above the listener's own. */
    private var finishBoosting = false

    private fun checkFinishBy() {
        val f = app.player.finishBy.value
        if (f != null && previewOf(player.currentMediaItem?.mediaId) != null) { // phase 19: waits for the preview to end
            if (finishBoosting) {
                finishBoosting = false
                if (sayAgainFor == null) player.setPlaybackSpeed(prefs.speed)
            }
            return
        }
        if (f == null) {
            if (finishBoosting) {
                finishBoosting = false
                if (sayAgainFor == null) player.setPlaybackSpeed(prefs.speed)
                Log.i(TAG, "Finish by: off, back to ${prefs.speed}x")
            }
            return
        }
        if (sayAgainFor != null) return // the slow replay finishes first
        val now = System.currentTimeMillis()
        if (player.currentMediaItem?.mediaId != f.episodeId || now >= f.deadlineMs) {
            app.player.setFinishBy(null) // collected: puts the speed back
            return
        }
        val duration = player.duration.takeIf { it != C.TIME_UNSET && it > 0 } ?: return
        val target = FinishByMath.speedFor(duration - player.currentPosition, now, f.deadlineMs, prefs.speed, f.maxSpeed)
        finishBoosting = true
        if (abs(player.playbackParameters.speed - target) >= 0.01f) {
            Log.i(TAG, "Finish by: ${target}x (own speed ${prefs.speed}x, up to ${f.maxSpeed}x)")
            player.setPlaybackSpeed(target)
        }
    }

    private fun rewindAfterPause() {
        val at = pausedAt
        pausedAt = 0L
        if (at == 0L || !Settings.resumeRewind(app).value) return
        if (player.currentMediaItem?.mediaId != pausedId) return
        val back = ResumeRewind.amountMs(SystemClock.elapsedRealtime() - at, pausedByInterruption, book = Books.isBook(pausedId))
        if (back <= 0) return
        val from = player.currentPosition
        // Phase 19: to a sentence start when there's one within 3 s more.
        val to = snapToSentence((from - back).coerceAtLeast(0), from, maxExtraMs = 3_000)
        Log.i(TAG, "Resume rewind: back ${back / 1000} s after ${(SystemClock.elapsedRealtime() - at) / 1000} s" + if (pausedByInterruption) " (interrupted)" else "")
        seekFor(JumpCause.RESUME, to)
        pausedAt = 0L // the seek above isn't a listener's choice; nothing more to do
    }

    /** Where a freshly loaded episode starts: its saved place, backed up a little after a long break. */
    private fun resumeStart(ep: EpisodeWithPodcast): Long {
        val saved = EpisodeMedia.startPosition(ep)
        val start = if (!Settings.resumeRewind(app).value || saved <= 0 || ep.episode.lastPlayedAt <= 0) saved
        else ResumeRewind.startFor(saved, System.currentTimeMillis() - ep.episode.lastPlayedAt, book = Books.isBook(ep.episode.id))
        loadedAt = ep.episode.id to start
        return start
    }

    /**
     * Where [resumeStart] put the loaded episode. Opening the app loads the top of the queue, paused and
     * already backed up. Until it plays or is moved there is nothing to save: saving that place (on closing
     * the app, or on an error while offline) would lose a few seconds each time without any listening.
     */
    private var loadedAt: Pair<String, Long>? = null

    private fun stillWhereLoaded(id: String, positionMs: Long): Boolean = loadedAt == id to positionMs

    // ---- Playing-screen buttons: skip back / forward, Mark played ----

    /** True for a few seconds after a bookmark from the car or notification (filled icon). */
    private var bookmarkFlash = false
    private var bookmarkFlashJob: Job? = null

    // ---- Row 28 (A18): ad times from another copy of the audio ----

    private var transcriptFor: String? = null
    private var transcriptMadeFromMs = 0L
    private var transcriptLastEndMs = 0L
    private var timingsReportedFor: String? = null

    /**
     * The ad mode for [id]: her setting, except that Automatic becomes the Skip ad button when this
     * copy of the audio isn't the length the transcript was made from (the ads may sit elsewhere).
     */
    private fun adMode(id: String): String {
        val mode = Settings.adSkip(app).value
        if (mode != AdSkip.AUTO || transcriptFor != id) return mode
        val played = player.duration.takeIf { it != C.TIME_UNSET && it > 0 } ?: return mode
        if (!com.earshot.app.data.transcript.TranscriptMatch.timingsOff(transcriptMadeFromMs, transcriptLastEndMs, played)) return mode
        if (timingsReportedFor != id) {
            timingsReportedFor = id
            Log.i(TAG, "Ad times: transcript made from ${transcriptMadeFromMs} ms (speech to ${transcriptLastEndMs} ms), this copy $played ms: Skip ad button instead")
            Toast.makeText(applicationContext, com.earshot.app.data.transcript.TranscriptMatch.NOTE, Toast.LENGTH_LONG).show()
        }
        return AdSkip.BUTTON
    }

    /** Row 34 (B2): a seek of the service's own, noted in the jump record with its [cause]. */
    private fun seekFor(cause: String, toMs: Long) {
        JumpHints.service(cause)
        player.seekTo(toMs)
    }

    private fun buttons() = PlayerButtons.all(prefs.skipBackMs, prefs.skipForwardMs, bookmarkFlash, skipLabel = adNow?.action)

    // Phase 19: the usual intro and the muted topics of the loaded episode.
    private var introFor: String? = null
    private var intro: List<AdSpan> = emptyList()
    private var topicsFor: String? = null
    private var topics: List<AdSpan> = emptyList()

    /** Everything with a Skip button in episode [id]; found ads only when [showAds]. */
    private fun skipSpans(id: String, showAds: Boolean): List<AdSpan> = AdSkip.withButtons(
        ads = if (adsFor == id) ads else emptyList(),
        showAds = showAds,
        intro = if (introFor == id) intro else emptyList(),
        topics = if (topicsFor == id) topics else emptyList(),
    )

    /**
     * What has a Skip button now (the car shows it in place of forward), else null: a found ad when ads are on
     * Manual (phase 13), the usual intro or a muted topic (phase 19).
     */
    private var adNow: AdSpan? = null

    private fun updateAdButton() {
        val id = player.currentMediaItem?.mediaId
        val ad = if (id != null && player.playbackState == Player.STATE_READY && previewOf(id) == null) {
            AdSkip.current(skipSpans(id, showAds = adsFor == id && ads.isNotEmpty() && adMode(id) == AdSkip.BUTTON), player.currentPosition)
        } else {
            null
        }
        if (ad != adNow) {
            Log.i(TAG, "${(ad ?: adNow)?.action} button ${if (ad != null) "on (${ad.startMs}-${ad.endMs} ms)" else "off"} at ${player.currentPosition} ms")
            adNow = ad
            refreshButtons()
        }
    }

    /** Skip ad, intro or topic from the car or notification: past it (and any of the same kind straight after it). */
    private fun skipAdNow() {
        val id = player.currentMediaItem?.mediaId ?: return
        val spans = skipSpans(id, showAds = adMode(id) == AdSkip.BUTTON)
        val to = AdSkip.skipTarget(spans, player.currentPosition) ?: return
        val duration = player.duration
        Log.i(TAG, "${AdSkip.current(spans, player.currentPosition)?.action} (button): ${player.currentPosition} -> $to ms")
        if (duration > 0 && to >= duration - 500) finishCurrent(id, playNext = true, atEnd = false) else seekFor(JumpCause.AD, to)
        updateAdButton()
    }

    /**
     * Phase 17: steering-wheel / earbud Next during a found ad (any ad mode but Off): to just before the
     * ad ends, or the end of the episode when the ad runs to the end. False when no ad is playing, so
     * Next skips by time as before. Phase 19: the usual intro and muted topics too.
     */
    private fun smartNext(): Boolean {
        val id = player.currentMediaItem?.mediaId ?: return false
        if (previewOf(id) != null) return false
        val spans = skipSpans(id, showAds = Settings.adSkip(app).value != AdSkip.OFF)
        val pos = player.currentPosition
        val to = AdSkip.nextTarget(spans, pos) ?: return false
        val duration = player.duration
        Log.i(TAG, "Smart Next: ${AdSkip.current(spans, pos)?.action} at $pos ms, jumping to ${if (to >= AdSkip.TO_END) "the end" else "$to ms"}")
        if (to >= AdSkip.TO_END || (duration > 0 && to >= duration - 500)) finishCurrent(id, playNext = true, atEnd = false) else seekFor(JumpCause.AD, to)
        updateAdButton()
        return true
    }

    /** Phase 17: sets the scheduled sleep timer when play is pressed in its window and no timer is running. */
    private fun autoSleepTimer() {
        val schedule = Settings.sleepSchedule(app)
        if (!schedule.inWindow(java.time.LocalDateTime.now())) return
        if (app.player.sleepTimer.value != SleepTimer.Off) return
        Log.i(TAG, "Automatic sleep timer: ${SleepSchedule.minutesLabel(schedule.minutes)}")
        val id = player.currentMediaItem?.mediaId
        val pos = player.currentPosition.coerceAtLeast(0)
        if (schedule.minutes == 0) app.player.sleepAtEndOfEpisode(id, pos) else app.player.setSleepTimer(schedule.minutes, id, pos)
    }

    /** Bookmarks the playing moment (Bookmark button in Android Auto or the notification). */
    private fun bookmarkNow() {
        val id = player.currentMediaItem?.mediaId ?: return
        val position = player.currentPosition
        scope.launch {
            val b = app.transcripts.addBookmark(id, position) ?: return@launch
            Log.i(TAG, "Bookmarked ${b.episodeTitle} at ${b.positionMs} ms")
            if (driveSince > 0) driveBookmarks++ // phase 20: for the after-drive card
            bookmarkFlash = true
            refreshButtons()
            bookmarkFlashJob?.cancel()
            bookmarkFlashJob = scope.launch {
                delay(3_000)
                bookmarkFlash = false
                refreshButtons()
            }
        }
    }

    private fun refreshButtons() {
        session?.setMediaButtonPreferences(buttons())
    }

    /** Sets the speed, saved where the app would save it. */
    private fun setSpeed(speed: Float) {
        val id = player.currentMediaItem?.mediaId
        scope.launch {
            val podcast = id?.let { repo.episodes.getWithPodcast(it) }?.episode?.podcastId?.let { repo.podcasts.get(it) }
            // Same rule as the app: a podcast with its own audio settings keeps the change to itself.
            if (podcast != null && (podcast.speed != null || podcast.smartSpeed != null || podcast.voiceBoost != null)) {
                repo.updatePodcastPlayback(podcast.id) { it.copy(speed = speed) }
            } else {
                OutputProfiles.update(this@PlaybackService) { it.copy(speed = speed) } // phase 20: per output when on
            }
        }
    }

    // ---- Time saved by speed and Smart Speed ----

    private var lastTickAt = 0L
    private var lastSkippedFrames = 0L
    private var pendingEpisodeId: String? = null
    private var pendingSpeedMs = 0.0
    private var pendingSmartMs = 0.0

    /**
     * Called every second. Listening for t seconds at speed s covers t*s of the episode, saving
     * t*(s-1). Smart Speed's skipped silence (in episode time) would have taken skipped/s to hear.
     */
    private fun trackTimeSaved() {
        val now = SystemClock.elapsedRealtime()
        val frames = audio.getSkippedOutputFrameCount()
        // The count restarts from zero when the audio is flushed (seeks, new episode).
        val newFrames = if (frames >= lastSkippedFrames) frames - lastSkippedFrames else frames
        lastSkippedFrames = frames
        val elapsed = if (lastTickAt == 0L) 0L else now - lastTickAt
        lastTickAt = now
        val id = player.currentMediaItem?.mediaId
        if (!player.isPlaying || id == null || elapsed <= 0 || elapsed > 5_000) return
        // Phase 19: a preview stays out of the listening history, so its passages never look like how far she got.
        if (previewOf(id) != null) return
        if (id != pendingEpisodeId) {
            flushTimeSaved()
            pendingEpisodeId = id
        }
        val speed = player.playbackParameters.speed
        listening.tick(id, player.currentPosition, elapsed, speed, inCar())
        if (sayAgainFor == null) pendingSpeedMs += elapsed * (speed - 1.0) // phase 19: the slow replay isn't "lost" time
        val rate = player.audioFormat?.sampleRate ?: 0
        if (newFrames > 0 && rate > 0) pendingSmartMs += newFrames * 1000.0 / rate / speed
    }

    private fun flushTimeSaved() {
        val id = pendingEpisodeId ?: return
        val speedMs = pendingSpeedMs.toLong()
        val smartMs = pendingSmartMs.toLong()
        if (speedMs == 0L && smartMs == 0L) return
        pendingSpeedMs -= speedMs
        pendingSmartMs -= smartMs
        Settings.addTimeSaved(this, speedMs, smartMs)
        // Phase 15: the episode's share rides along with the next position save (one database write
        // every 5 s instead of three, since every write makes every open list re-query).
        if (unsavedTimeSavedId != null && unsavedTimeSavedId != id) writeTimeSaved()
        unsavedTimeSavedId = id
        unsavedTimeSavedMs += speedMs + smartMs
        if (!player.isPlaying) writeTimeSaved()
    }

    private var unsavedTimeSavedId: String? = null
    private var unsavedTimeSavedMs = 0L

    /** Writes the episode's time saved not yet written with a position save. */
    private fun writeTimeSaved() {
        val id = unsavedTimeSavedId ?: return
        val ms = unsavedTimeSavedMs
        unsavedTimeSavedId = null
        unsavedTimeSavedMs = 0L
        if (ms == 0L) return
        val dao = repo.episodes
        app.appScope.launch { dao.addTimeSaved(id, ms) }
    }

    override fun onGetSession(controllerInfo: MediaSession.ControllerInfo): MediaLibrarySession? = session

    /** True while Android Auto is connected (for the listening history's "car"). */
    private fun inCar(): Boolean =
        session?.connectedControllers?.any { it.packageName == ANDROID_AUTO_PACKAGE } == true

    // ---- Row 26 (A4): playback errors are caught, retried, then explained ----

    /** Episode the retries below count for, and how many automatic retries it has had. */
    private var errorEpisodeId: String? = null
    private var errorRetries = 0
    private var retryJob: Job? = null
    /** When playback last started (elapsed realtime), to tell a stream that played a while from one failing at once. */
    private var playingSince = 0L

    private fun isOnline(): Boolean {
        val cm = getSystemService(android.net.ConnectivityManager::class.java) ?: return true
        val caps = cm.getNetworkCapabilities(cm.activeNetwork) ?: return false
        return caps.hasCapability(android.net.NetworkCapabilities.NET_CAPABILITY_INTERNET)
    }

    private fun errorKind(e: PlaybackException): PlaybackErrors.Kind {
        val unsupported = player.currentMediaItem?.mediaMetadata?.extras?.getBoolean(EpisodeMedia.EXTRA_UNSUPPORTED) == true
        val status = (e.cause as? HttpDataSource.InvalidResponseCodeException)?.responseCode
        return PlaybackErrors.classify(e.errorCode, status, unsupported, isOnline())
    }

    /**
     * The player stopped on an error (it is now idle, keeping its place). A dropped connection or a busy
     * server is retried twice from the same place (after 3 s, then 8 s); after that, or for any other
     * error, she gets one sentence with the next step: a toast, a message with Retry in the app, and
     * the same sentence on the lock screen and in the car (see [SkipLengthPlayer.friendlyError]).
     * Pressing play again (phone, car or earbuds) prepares the player and tries again.
     */
    private fun onPlaybackError(error: PlaybackException) {
        val id = player.currentMediaItem?.mediaId
        val now = SystemClock.elapsedRealtime()
        // A different episode, or one that had been playing a good while: start counting again.
        if (id != errorEpisodeId || (playingSince > 0 && now - playingSince > RETRY_RESET_MS)) {
            errorEpisodeId = id
            errorRetries = 0
        }
        playingSince = 0L
        val kind = errorKind(error)
        Log.w(TAG, "Playback error ${error.errorCodeName} ($kind) on $id, retries so far $errorRetries", error)
        scope.launch { savePosition() }
        if (PlaybackErrors.shouldRetry(kind, errorRetries)) {
            val wait = PlaybackErrors.retryDelayMs(errorRetries)
            errorRetries++
            retryJob?.cancel()
            retryJob = scope.launch {
                delay(wait)
                if (player.playerError != null && player.currentMediaItem?.mediaId == id) {
                    Log.i(TAG, "Playback: retry $errorRetries of ${PlaybackErrors.MAX_RETRIES}")
                    player.prepare()
                }
            }
            return
        }
        val text = PlaybackErrors.message(kind)
        // Row 28 (A4, second step): in the car, after the retries, carry on with the next downloaded episode.
        if (inCar() && id != null) {
            scope.launch {
                val queue = repo.episodes.getQueue()
                val nextId = PlaybackErrors.nextDownloaded(queue.map { it.episode.id to isDownloaded(it) }, id)
                val next = queue.firstOrNull { it.episode.id == nextId }
                if (next == null) {
                    showPlaybackError(text, kind)
                    return@launch
                }
                Log.i(TAG, "Playback error in the car: moving on to downloaded \"${next.episode.title}\"")
                val moved = PlaybackErrors.movedOnMessage(next.episode.title)
                Toast.makeText(applicationContext, moved, Toast.LENGTH_LONG).show()
                app.player.reportIssue(PlaybackIssue(moved, canRetry = false))
                repo.logActivity(com.earshot.app.data.ActivityLog.Kind.CAR_MOVED_ON, moved, ids = listOf(next.episode.id))
                errorRetries = 0
                repo.queueFirst(next.episode.id)
                load(next, EpisodeMedia.startPosition(next), play = true)
            }
            reportPlaybackError(error, kind, id)
            return
        }
        showPlaybackError(text, kind)
        reportPlaybackError(error, kind, id)
    }

    // ---- Row 35 (B5): the muted-playback guard ----

    private val mutedGuard = MutedGuard()
    private var volumeJob: Job? = null

    /** While playing (not in the car, setting on), checks the media volume once a second. */
    private fun watchVolume(isPlaying: Boolean) {
        volumeJob?.cancel()
        volumeJob = null
        mutedGuard.reset()
        if (!isPlaying || !Settings.mutedGuard(app).value) return
        volumeJob = scope.launch {
            while (true) {
                delay(1_000)
                if (!player.isPlaying || inCar()) {
                    mutedGuard.reset()
                    continue
                }
                val muted = runCatching {
                    audioManager.getStreamVolume(AudioManager.STREAM_MUSIC) == 0 || audioManager.isStreamMute(AudioManager.STREAM_MUSIC)
                }.getOrDefault(false)
                val id = player.currentMediaItem?.mediaId
                val back = mutedGuard.sample(SystemClock.elapsedRealtime(), muted, id, player.currentPosition) ?: continue
                mutedPause(id ?: continue, back)
                break
            }
        }
    }

    /** Pauses, goes back to where the sound stopped and says why (notification, banner, activity log). */
    private suspend fun mutedPause(id: String, backMs: Long) {
        volumeJob = null // pausing below stops the watch; this coroutine must not cancel itself
        val title = player.currentMediaItem?.mediaMetadata?.title?.toString().orEmpty()
        Log.i(TAG, "Muted guard: volume at zero, pausing \"$title\" and going back to $backMs ms")
        player.pause()
        seekFor(JumpCause.RESUME, backMs) // row 34 jump record: Earshot's own rewind
        pausedAt = 0L // the rewind after a pause would move it again
        val text = MutedGuard.message(title, backMs)
        app.player.reportIssue(PlaybackIssue(text, canRetry = false))
        MutedNotice.notify(applicationContext, text)
        repo.logActivity(com.earshot.app.data.ActivityLog.Kind.MUTED_PAUSED, text, ids = listOf(id))
    }

    private fun isDownloaded(e: EpisodeWithPodcast): Boolean =
        e.episode.downloadState == com.earshot.app.data.db.DownloadState.DONE && e.episode.localPath?.let { java.io.File(it).exists() } == true

    private fun showPlaybackError(text: String, kind: PlaybackErrors.Kind) {
        Toast.makeText(applicationContext, text, Toast.LENGTH_LONG).show()
        val canRetry = kind == PlaybackErrors.Kind.NETWORK || kind == PlaybackErrors.Kind.SERVER || kind == PlaybackErrors.Kind.OTHER
        app.player.reportIssue(PlaybackIssue(text, canRetry))
    }

    private fun reportPlaybackError(error: PlaybackException, kind: PlaybackErrors.Kind, id: String?) {
        // Not every dead zone: only errors worth a look go to her own problem reports.
        if (kind != PlaybackErrors.Kind.NETWORK && kind != PlaybackErrors.Kind.SERVER) {
            val title = player.currentMediaItem?.mediaMetadata?.title?.toString().orEmpty()
            val trace = Log.getStackTraceString(error)
            app.appScope.launch(Dispatchers.IO) {
                runCatching {
                    val row = com.earshot.app.data.CrashReports.report(
                        app, "report", "Playback error: ${error.errorCodeName} ($kind)", trace, "",
                        "Episode: $title ($id)", System.currentTimeMillis(),
                    )
                    com.earshot.app.data.CrashReports.saveProblemReport(app, row)
                }
            }
        }
    }

    private val listener = object : Player.Listener {
        override fun onPlayerError(error: PlaybackException) = onPlaybackError(error)

        override fun onIsPlayingChanged(isPlaying: Boolean) {
            if (isPlaying && playingSince == 0L) playingSince = SystemClock.elapsedRealtime()
            watchVolume(isPlaying) // row 35 (B5)
            levelSession(isPlaying) // row 39 (J5, lab)
            if (!isPlaying) {
                listening.finish()
                scope.launch { savePosition() }
                // Phase 13: remember a real pause or interruption (not buffering or the end) for the rewind.
                if (player.playbackState == Player.STATE_READY) {
                    pausedAt = SystemClock.elapsedRealtime()
                    pausedId = player.currentMediaItem?.mediaId
                    pausedByInterruption = player.playWhenReady && player.playbackSuppressionReason != Player.PLAYBACK_SUPPRESSION_REASON_NONE
                }
            } else {
                rewindAfterPause()
            }
        }

        override fun onPositionDiscontinuity(oldPosition: Player.PositionInfo, newPosition: Player.PositionInfo, reason: Int) {
            // A seek or skip while paused means the listener chose where to carry on: don't rewind from there.
            if (!player.isPlaying) pausedAt = 0L
            // Row 34 (B2): every seek within the playing episode goes into the jump record.
            if (reason == Player.DISCONTINUITY_REASON_SEEK && oldPosition.mediaItemIndex == newPosition.mediaItemIndex) {
                val id = newPosition.mediaItem?.mediaId
                if (!id.isNullOrEmpty() && id == oldPosition.mediaItem?.mediaId) {
                    jumpLog.onSeek(id, oldPosition.positionMs, newPosition.positionMs, inCar())
                }
            }
        }

        override fun onEvents(player: Player, events: Player.Events) {
            updateProtected()
            loadedEpisodeId.value = player.currentMediaItem?.mediaId
        }

        override fun onMediaItemTransition(mediaItem: MediaItem?, reason: Int) {
            pausedAt = 0L
            // Phase 19: something else was loaded, so a preview is over.
            app.player.highlights.value?.let { if (mediaItem?.mediaId != it.episodeId) app.player.setHighlights(null) }
            // The previous episode is no longer loaded, so a finished one can now lose its download.
            updateProtected()
            app.cleanupDownloads("moved to next episode")
        }

        override fun onPlayWhenReadyChanged(playWhenReady: Boolean, reason: Int) {
            // Row 26 (A4): her own press of play or pause cancels a pending retry and resets the count.
            if (reason == Player.PLAY_WHEN_READY_CHANGE_REASON_USER_REQUEST) {
                retryJob?.cancel()
                errorRetries = 0
            }
            // Phase 17: the automatic sleep timer, on a press of play (not buffering or focus coming back).
            if (playWhenReady && reason == Player.PLAY_WHEN_READY_CHANGE_REASON_USER_REQUEST) autoSleepTimer()
            // Phase 20 (C5): starting to play here takes playback from the web or another phone.
            if (reason == Player.PLAY_WHEN_READY_CHANGE_REASON_USER_REQUEST) handoffReport(claim = playWhenReady)
            // Paused by setPauseAtEndOfMediaItems: the episode has played to the end.
            if (reason != Player.PLAY_WHEN_READY_CHANGE_REASON_END_OF_MEDIA_ITEM) return
            val id = player.currentMediaItem?.mediaId ?: return
            previewOf(id)?.let { return endHighlights(it, finished = true) } // phase 19: a preview never finishes the episode
            finishCurrent(id, playNext = true, atEnd = true)
        }

        override fun onPlaybackStateChanged(playbackState: Int) {
            if (playbackState != Player.STATE_ENDED) return
            player.setPauseAtEndOfMediaItems(true)
            updateProtected()
            val id = player.currentMediaItem?.mediaId ?: return
            previewOf(id)?.let { return endHighlights(it, finished = true) }
            finishCurrent(id, playNext = true, atEnd = true)
            // The ended episode is no longer protected, so its download can go now if it was played.
            app.cleanupDownloads("episode ended")
        }
    }

    // ---- Moving through the queue ----

    private var finishingId: String? = null
    private var finishingAt = 0L

    /**
     * The episode [id] is done: it played to the end ([atEnd]) or was marked played. Mark it played
     * (which takes it out of the queue) and load the next queued episode at its saved position,
     * playing if [playNext] and no "end of episode" sleep timer is set.
     */
    private fun finishCurrent(id: String, playNext: Boolean, atEnd: Boolean) {
        val now = SystemClock.elapsedRealtime()
        if (finishingId == id && now - finishingAt < 10_000) return // the pause and the end both report it
        finishingId = id
        finishingAt = now
        previewOf(id)?.let { // Mark played during a preview: no passage may be saved as its place
            seekFor(JumpCause.HIGHLIGHT, it.returnMs)
            loadedAt = id to it.returnMs
            app.player.setHighlights(null)
        }
        // Read now: the app side also resets the sleep timer when it sees the end.
        val timer = app.player.sleepTimer.value
        // Audiobooks phase 1: "end of chapter" stops here too (a file without chapters ends its only chapter).
        val stopHere = timer == SleepTimer.EndOfEpisode || timer == SleepTimer.EndOfChapter
        // Row 25 (A17): an episode that plays to its end under a running sleep timer was probably slept
        // through. It leaves the queue but isn't marked played or archived (and keeps its download)
        // until she answers "Did you hear the end?" in the app.
        val hold = SleepHold.shouldHold(atEnd, timer)
        val resumeMs = if (hold) SleepHold.resumePosition(id, SleepHold.savedTimer(app)) else 0L
        val meta = player.currentMediaItem?.takeIf { it.mediaId == id }?.mediaMetadata
        if (stopHere) app.player.setSleepTimer(null)
        scope.launch {
            if (hold) {
                Log.i(TAG, "Ended under the sleep timer, held for confirmation: $id")
                repo.removeFromQueue(id)
                repo.episodes.savePosition(id, resumeMs, System.currentTimeMillis())
                SleepHold.hold(app, HeldEpisode(id, meta?.title?.toString().orEmpty(), meta?.artist?.toString().orEmpty(), resumeMs))
            } else {
                repo.setPlayed(id, true) // also leaves the queue
                afterFinished(id) // row 39: the ad question (lab) and the Listened tick
            }
            repo.dripNext(id) // phase 20 (B3): a serial's next episode joins the front of the queue
            app.books.afterPartFinished(id) // audiobooks phase 1: the book's next part joins the queue
            if (driveSince > 0) player.currentMediaItem?.takeIf { it.mediaId == id }?.mediaMetadata?.title?.toString()?.let { driveFinished += it }
            if (player.currentMediaItem?.mediaId == id) {
                // Phase 19 (B5): an empty queue can carry on from a chosen playlist.
                val next = repo.queueHead() ?: repo.continueFromPlaylist(id)
                if (next != null) {
                    Log.i(TAG, "Up next: ${next.episode.title}")
                    load(next, EpisodeMedia.startPosition(next), play = playNext && !stopHere)
                } else if (atEnd && player.playbackState != Player.STATE_ENDED) {
                    // Nothing left: let the finished episode end, as it did before the player held the queue.
                    val i = player.currentMediaItemIndex
                    if (i + 1 < player.mediaItemCount) player.removeMediaItems(i + 1, player.mediaItemCount)
                    if (i > 0) player.removeMediaItems(0, i)
                    player.setPauseAtEndOfMediaItems(false)
                    player.play()
                } else if (!atEnd) {
                    player.pause()
                }
            }
            updateProtected()
            app.cleanupDownloads("episode finished")
        }
    }

    /**
     * Row 39, after episode [id] finished (never while it plays): J2 (lab) looks for one skip to ask about, and
     * I7 ticks it in its sender's Sent list when it was sent to her and she opted in.
     */
    private fun afterFinished(id: String) {
        app.appScope.launch {
            try {
                if (com.earshot.app.data.labs.Labs.on(app, com.earshot.app.data.labs.Labs.AD_QUESTIONS)) askAboutSkips(id)
            } catch (e: kotlinx.coroutines.CancellationException) {
                throw e
            } catch (e: Exception) {
                Log.w(TAG, "Ad question: couldn't look at the skips", e)
            }
            com.earshot.app.data.social.FinishedTick.sweep(app)
        }
    }

    private suspend fun askAboutSkips(id: String) {
        val q = com.earshot.app.data.labs.AdQuestions
        if (q.alreadyAsked(app, id)) return
        val ep = repo.episodes.getWithPodcast(id) ?: return
        val jumps = app.db.jumps().forEpisode(id).map { com.earshot.app.data.history.JumpEntry(it.at, it.fromMs, it.toMs, it.cause) }
        val ads = app.ai.observe(id).first().ads.orEmpty() // found and marked
        val span = q.pick(jumps, ads, q.answered(app, id)) ?: return
        val podcastId = ep.episode.podcastId
        val hint = q.hintText(ep.podcastTitle, q.markedAds(app).value.filter { it.podcastId == podcastId })
        q.ask(app, com.earshot.app.data.labs.AdQuestion(id, podcastId, ep.episode.title, ep.podcastTitle, span.first, span.second, hint))
        Log.i(TAG, "Ad question: asking about ${span.first}..${span.second} in ${ep.episode.title}")
    }

    // ---- Row 39 (J5, lab): level memory ----

    private var levelSince = 0L

    /** A stretch of playing of 5 minutes or more is one session: its levels are recorded when it ends. */
    private fun levelSession(isPlaying: Boolean) {
        val now = SystemClock.elapsedRealtime()
        if (isPlaying) {
            if (levelSince == 0L) levelSince = now
            return
        }
        val since = levelSince
        levelSince = 0L
        if (since == 0L || now - since < com.earshot.app.data.labs.LevelMemory.MIN_SESSION_MS) return
        if (!com.earshot.app.data.labs.Labs.on(app, com.earshot.app.data.labs.Labs.LEVEL_MEMORY) || !::prefs.isInitialized) return
        val podcastId = loaded?.episode?.podcastId ?: return
        val p = prefs
        val output = OutputProfiles.current.value
        val car = output == Output.CAR
        val volume = if (car) 0 else runCatching { audioManager.getStreamVolume(AudioManager.STREAM_MUSIC) }.getOrDefault(0)
        val max = if (car) 0 else runCatching { audioManager.getStreamMaxVolume(AudioManager.STREAM_MUSIC) }.getOrDefault(0)
        app.appScope.launch {
            try {
                val podcast = repo.podcasts.get(podcastId)
                val own = podcast != null && (podcast.speed != null || podcast.smartSpeed != null || podcast.voiceBoost != null)
                com.earshot.app.data.labs.LevelMemory.record(
                    app,
                    com.earshot.app.data.labs.LevelSample(System.currentTimeMillis(), output, podcastId, own, p.speed, p.smartSpeed, p.voiceBoost, volume, max),
                )
            } catch (e: Exception) {
                Log.w(TAG, "Level memory: couldn't record a session", e)
            }
        }
    }

    /** The playlist for [ep]: it first, then the rest of the queue. */
    private suspend fun playlist(ep: EpisodeWithPodcast): List<MediaItem> =
        listOf(EpisodeMedia.item(ep)) + repo.episodes.getQueue().filter { it.episode.id != ep.episode.id }.map { EpisodeMedia.item(it) }

    private suspend fun load(ep: EpisodeWithPodcast, startMs: Long, play: Boolean) {
        val items = playlist(ep)
        player.setPauseAtEndOfMediaItems(true)
        player.setMediaItems(items, 0, startMs)
        player.prepare()
        if (play) player.play()
    }

    /** Another queued episode was picked (in Android Auto's queue): save this one's place and switch. */
    private fun jumpTo(index: Int) {
        if (index !in 0 until player.mediaItemCount) return
        val target = player.getMediaItemAt(index).mediaId
        val prevId = player.currentMediaItem?.mediaId
        val prevPos = player.currentPosition
        val prevEnded = player.playbackState == Player.STATE_ENDED
        val prevPreview = previewOf(prevId) != null // phase 19: its place never moved
        scope.launch {
            if (prevId != null && prevId != target && !prevEnded && !prevPreview) {
                repo.leaveEpisode(prevId, prevPos) // row 35 (B4): may count it as finished
            }
            val ep = repo.episodes.getWithPodcast(target) ?: return@launch
            repo.queueFirst(target)
            dropPreviewOf(target)
            load(ep, EpisodeMedia.startPosition(ep), play = true)
        }
    }

    /** Brings the player's copy of the queue in line with the database, leaving the playing episode alone. */
    private fun syncPlaylist(queue: List<EpisodeWithPodcast>) {
        val count = player.mediaItemCount
        if (count == 0) return
        val index = player.currentMediaItemIndex
        val current = player.currentMediaItem?.mediaId ?: return
        val rest = queue.filter { it.episode.id != current }
        val have = (0 until count).filter { it != index }.map { player.getMediaItemAt(it).mediaId }
        if (index == 0 && have == rest.map { it.episode.id }) return
        if (index > 0) player.removeMediaItems(0, index)
        player.replaceMediaItems(1, player.mediaItemCount, rest.map { EpisodeMedia.item(it) })
    }

    // ---- Row 37 C3: the car's queue title ----

    private var lastQueue: List<EpisodeWithPodcast> = emptyList()

    /**
     * "Queue · 12 · 7 h 40 at 1.5×": Media3 hands the playlist metadata's title to the car as the
     * queue title (MediaSessionLegacyStub.onPlaylistMetadataChanged -> setQueueTitle). Only set when
     * the text changes, so the 5 s position saves don't keep re-sending it.
     */
    private fun updateQueueTitle(queue: List<EpisodeWithPodcast>) {
        lastQueue = queue
        if (!CarRows.QUEUE_TITLE) return
        val remaining = queue.sumOf { CarRows.remainingMs(it.episode.durationMs, it.episode.positionMs, it.episode.played) }
        val title = CarRows.queueTitle(queue.size, remaining, prefs.speed)
        if (player.playlistMetadata.title?.toString() == title) return
        player.playlistMetadata = MediaMetadata.Builder().setTitle(title).build()
    }

    /**
     * What Android Auto shows for an episode, minus the exact play position. Row 37 (C6b, C2): plus
     * the 5% step it is in, so the row's progress bar and "42 min left" move while it plays (also on
     * an episode's first play) without re-sending the list on every 5 s position save.
     */
    private data class EpisodeSignature(val id: String, val played: Boolean, val started: Boolean, val download: Int, val title: String, val step: Int)

    private fun signature(e: EpisodeWithPodcast) =
        EpisodeSignature(e.episode.id, e.episode.played, e.episode.positionMs > 0, e.episode.downloadState, e.episode.title, progressStep(e.episode.positionMs, e.episode.durationMs))

    private fun progressStep(positionMs: Long, durationMs: Long): Int =
        if (CarRows.LIVE_PROGRESS) CarRows.progressStep(positionMs, durationMs) else 0

    /** The loaded episode keeps its download until it has ended or the player moves on. */
    private fun updateProtected() {
        protectedEpisodeId = if (player.playbackState == Player.STATE_ENDED) null else player.currentMediaItem?.mediaId
    }

    private suspend fun savePosition() {
        val id = player.currentMediaItem?.mediaId ?: return
        if (player.playbackState == Player.STATE_ENDED) return
        if (switchingToPreview || previewOf(id) != null) return // phase 19: a preview leaves the place alone
        val dao = repo.episodes
        val position = player.currentPosition
        val duration = player.duration
        if (stillWhereLoaded(id, position)) return
        if (unsavedTimeSavedId == id) {
            val ms = unsavedTimeSavedMs
            unsavedTimeSavedId = null
            unsavedTimeSavedMs = 0L
            dao.savePositionAndTimeSaved(id, position, System.currentTimeMillis(), ms)
        } else {
            dao.savePosition(id, position, System.currentTimeMillis())
        }
        // Only writes when the duration differs (an update that changes no row doesn't wake the lists).
        if (duration > 0) dao.setDuration(id, duration)
    }

    /** Runs [block] in the service scope and hands back its result as a future, for session callbacks. */
    private fun <T> future(block: suspend () -> T): ListenableFuture<T> {
        val f = SettableFuture.create<T>()
        scope.launch {
            try {
                f.set(block())
            } catch (e: CancellationException) {
                f.cancel(false)
                throw e
            } catch (e: Exception) {
                Log.w(TAG, "Media session request failed", e)
                f.setException(e)
            }
        }
        return f
    }

    private inner class LibraryCallback : MediaLibrarySession.Callback {
        /**
         * Every "play this episode" (from the app or from Android Auto) arrives here with just the
         * episode id. Load it from the database, put it at the top of the queue, and resume where
         * it was left off.
         */
        override fun onSetMediaItems(
            mediaSession: MediaSession,
            controller: MediaSession.ControllerInfo,
            mediaItems: MutableList<MediaItem>,
            startIndex: Int,
            startPositionMs: Long,
        ): ListenableFuture<MediaItemsWithStartPosition> {
            val requested = mediaItems.getOrNull(startIndex.coerceAtLeast(0)) ?: mediaItems.firstOrNull()
                ?: return Futures.immediateFailedFuture(IllegalArgumentException("Nothing to play"))
            // A speed picked from the speed list: set it and carry on with what's loaded.
            if (requested.mediaId.startsWith(EpisodeMedia.SPEED_PREFIX)) {
                return speedPicked(requested.mediaId.removePrefix(EpisodeMedia.SPEED_PREFIX).toFloatOrNull())
            }
            // A chapter picked from the chapters list: jump there in what's loaded.
            if (requested.mediaId.startsWith(EpisodeMedia.CHAPTER_PREFIX)) {
                return chapterPicked(requested.mediaId.removePrefix(EpisodeMedia.CHAPTER_PREFIX).toLongOrNull())
            }
            // "Hey Google, play ... on Earshot" arrives with a search query and no id.
            val query = requested.requestMetadata.searchQuery
                ?.takeIf { requested.mediaId.isEmpty() }
            if (query != null) Log.i(TAG, "Voice: search from ${controller.packageName}: \"$query\" extras=${requested.requestMetadata.extras}")
            // Save where we were in the current episode before it's replaced.
            val prevId = player.currentMediaItem?.mediaId
            val prevPos = player.currentPosition
            val prevEnded = player.playbackState == Player.STATE_ENDED
            val prevPreview = previewOf(prevId) != null // phase 19: its place never moved
            return future {
                val ep = if (query != null) {
                    voiceSearch(query) ?: run {
                        Log.i(TAG, "Voice: nothing found for \"$query\"")
                        throw IllegalArgumentException("Nothing found for \"$query\"")
                    }
                } else {
                    repo.episodes.getWithPodcast(requested.mediaId)
                        ?: throw IllegalArgumentException("Unknown episode ${requested.mediaId}")
                }
                if (prevId != null && prevId != ep.episode.id && !prevEnded && !prevPreview) {
                    repo.leaveEpisode(prevId, prevPos) // row 35 (B4): may count it as finished
                }
                repo.queueFirst(ep.episode.id)
                val start = if (startPositionMs != C.TIME_UNSET && startPositionMs > 0) startPositionMs else resumeStart(ep)
                player.setPauseAtEndOfMediaItems(true)
                finishingId = null
                val items = playlist(ep)
                dropPreviewOf(ep.episode.id)
                MediaItemsWithStartPosition(items, 0, start)
            }
        }

        override fun onDisconnected(session: MediaSession, controller: MediaSession.ControllerInfo) {
            if (controller.packageName == ANDROID_AUTO_PACKAGE) {
                carMaybeGone() // phase 20: after-drive card
                updateOutput(car = false)
            }
        }

        override fun onConnectAsync(
            session: MediaSession,
            controller: MediaSession.ControllerInfo,
        ): ListenableFuture<MediaSession.ConnectionResult> {
            if (controller.packageName == ANDROID_AUTO_PACKAGE) {
                carConnected() // phase 20
                updateOutput(car = true)
            }
            // Start from Media3's defaults for this controller (full control when trusted, read-only
            // otherwise) and add the Mark played and Bookmark buttons. Android Auto shows the
            // buttons the media notification's controller has, and taps are checked against its
            // own controller, so every controller gets them. They only mark played or bookmark.
            val defaults = MediaSession.ConnectionResult.AcceptedResultBuilder(session, controller).build()
            val builder = MediaSession.ConnectionResult.AcceptedResultBuilder(session, controller)
                .setAvailableSessionCommands(
                    defaults.availableSessionCommands.buildUpon()
                        .add(PlayerButtons.markPlayedCommand)
                        .add(PlayerButtons.bookmarkCommand)
                        .add(PlayerButtons.skipAdCommand)
                        .add(PlayerButtons.aiSweepCommand)
                        .add(PlayerButtons.sayAgainCommand)
                        .apply { if (controller.packageName == packageName) add(PlayerButtons.highlightsCommand) }
                        .build(),
                )
            // Voice "play X on Earshot" in Android Auto comes from the Google app as a play-from-search.
            // Media3 drops it without a word if that controller can't set media items, so give the
            // Google voice and car apps full player control.
            if (controller.packageName in VOICE_CONTROLLERS) {
                builder.setAvailablePlayerCommands(
                    defaults.availablePlayerCommands.buildUpon().addAllCommands().build(),
                )
            }
            val result = builder.build()
            Log.i(
                TAG,
                "Controller ${controller.packageName} v${controller.controllerVersion} trusted=${controller.isTrusted} " +
                    "setItem=${result.availablePlayerCommands.contains(Player.COMMAND_SET_MEDIA_ITEM)}",
            )
            return Futures.immediateFuture(result)
        }

        /**
         * Row 34 (B2): a headset, earbud or steering-wheel button. Only noted, for the jump record's
         * cause; returning false leaves the handling to Media3 as before.
         */
        override fun onMediaButtonEvent(
            session: MediaSession,
            controllerInfo: MediaSession.ControllerInfo,
            intent: Intent,
        ): Boolean {
            JumpHints.mediaButton()
            return false
        }

        @Deprecated("Still called by Media3 1.11; used only to log voice commands.")
        override fun onPlayerCommandRequest(
            session: MediaSession,
            controller: MediaSession.ControllerInfo,
            playerCommand: Int,
        ): Int {
            if (controller.packageName in VOICE_CONTROLLERS) {
                Log.i(TAG, "Voice: command $playerCommand from ${controller.packageName}")
            }
            return SessionResult.RESULT_SUCCESS
        }

        override fun onCustomCommand(
            session: MediaSession,
            controller: MediaSession.ControllerInfo,
            customCommand: SessionCommand,
            args: Bundle,
        ): ListenableFuture<SessionResult> {
            when (customCommand.customAction) {
                PlayerButtons.MARK_PLAYED -> player.currentMediaItem?.mediaId?.let {
                    finishCurrent(it, playNext = player.playWhenReady, atEnd = false)
                }
                PlayerButtons.BOOKMARK -> bookmarkNow()
                PlayerButtons.SKIP_AD -> skipAdNow()
                PlayerButtons.SAY_AGAIN -> sayAgain()
                PlayerButtons.HIGHLIGHTS -> {
                    val id = args.getString(PlayerButtons.ARG_EPISODE)
                    val starts = args.getLongArray(PlayerButtons.ARG_STARTS) ?: LongArray(0)
                    val ends = args.getLongArray(PlayerButtons.ARG_ENDS) ?: LongArray(0)
                    val labels = args.getStringArray(PlayerButtons.ARG_LABELS)
                    if (id != null) {
                        startHighlights(id, starts.indices.filter { it < ends.size }.map { Highlight(starts[it], ends[it], labels?.getOrNull(it).orEmpty()) })
                    } else {
                        app.player.highlights.value?.let { endHighlights(it, finished = false) }
                    }
                }
                PlayerButtons.AI_SWEEP -> player.currentMediaItem?.mediaId?.let {
                    Log.i(TAG, "AI sweep requested for $it")
                    com.earshot.app.work.AiSweepWorker.enqueue(app, it)
                }
                else -> return Futures.immediateFuture(SessionResult(SessionError.ERROR_NOT_SUPPORTED))
            }
            return Futures.immediateFuture(SessionResult(SessionResult.RESULT_SUCCESS))
        }

        override fun onAddMediaItems(
            mediaSession: MediaSession,
            controller: MediaSession.ControllerInfo,
            mediaItems: MutableList<MediaItem>,
        ): ListenableFuture<MutableList<MediaItem>> = future {
            mediaItems.filter { it.mediaId.isEmpty() }.forEach {
                Log.i(TAG, "Voice: add-items search from ${controller.packageName} ignored: \"${it.requestMetadata.searchQuery}\"")
            }
            mediaItems.mapNotNull { repo.episodes.getWithPodcast(it.mediaId)?.let(EpisodeMedia::item) }.toMutableList()
        }

        /** "Resume" from Bluetooth, the car, or the system media controls when the app isn't running. */
        override fun onPlaybackResumption(
            mediaSession: MediaSession,
            controller: MediaSession.ControllerInfo,
            isForPlayback: Boolean,
        ): ListenableFuture<MediaItemsWithStartPosition> = future {
            val head = repo.queueHead() ?: throw IllegalStateException("Queue is empty")
            player.setPauseAtEndOfMediaItems(true)
            MediaItemsWithStartPosition(playlist(head), 0, resumeStart(head))
        }

        // ---- Browse tree for Android Auto: Queue, Inbox, Latest, Podcasts (4 tabs) ----

        override fun onGetLibraryRoot(
            session: MediaLibrarySession,
            browser: MediaSession.ControllerInfo,
            params: LibraryParams?,
        ): ListenableFuture<LibraryResult<MediaItem>> {
            logRootHints(browser, params)
            // Defaults for the whole tree: episodes as lists, folders (podcasts) as an artwork grid.
            val extras = Bundle().apply {
                putInt(MediaConstants.EXTRAS_KEY_CONTENT_STYLE_PLAYABLE, MediaConstants.EXTRAS_VALUE_CONTENT_STYLE_LIST_ITEM)
                putInt(MediaConstants.EXTRAS_KEY_CONTENT_STYLE_BROWSABLE, MediaConstants.EXTRAS_VALUE_CONTENT_STYLE_GRID_ITEM)
            }
            val rootParams = LibraryParams.Builder()
                .setOffline(params?.isOffline == true)
                .setRecent(params?.isRecent == true)
                .setSuggested(params?.isSuggested == true)
                .setExtras(extras)
                .build()
            return Futures.immediateFuture(LibraryResult.ofItem(EpisodeMedia.folder(EpisodeMedia.ROOT, "Earshot"), rootParams))
        }

        override fun onGetItem(
            session: MediaLibrarySession,
            browser: MediaSession.ControllerInfo,
            mediaId: String,
        ): ListenableFuture<LibraryResult<MediaItem>> = future {
            // Folders must resolve too: Media3 only accepts a browser's subscription to a list
            // (which is how Android Auto hears about changes) if onGetItem returns it as browsable.
            val folder = when {
                mediaId == EpisodeMedia.ROOT -> EpisodeMedia.folder(EpisodeMedia.ROOT, "Earshot")
                mediaId == EpisodeMedia.SPEED -> EpisodeMedia.speedFolder(prefs.speed, iconUri(PlayerButtons.speedIcon(prefs.speed)))
                mediaId == EpisodeMedia.CONTINUE -> continueRow() ?: EpisodeMedia.continueFolder(0, null, iconUri(R.drawable.ic_tab_latest))
                mediaId.startsWith(EpisodeMedia.SPEED_PREFIX) ->
                    mediaId.removePrefix(EpisodeMedia.SPEED_PREFIX).toFloatOrNull()?.let { speedChoiceItem(it) }
                mediaId.startsWith(EpisodeMedia.PODCAST_PREFIX) ->
                    mediaId.removePrefix(EpisodeMedia.PODCAST_PREFIX).toLongOrNull()
                        ?.let { repo.podcasts.get(it) }?.let(EpisodeMedia::podcastFolder)
                mediaId.startsWith(EpisodeMedia.MORE_FROM_PREFIX) ->
                    mediaId.removePrefix(EpisodeMedia.MORE_FROM_PREFIX).toLongOrNull()
                        ?.let { repo.podcasts.get(it) }?.let(EpisodeMedia::moreFromFolder)
                mediaId.startsWith(EpisodeMedia.PLAYLIST_PREFIX) ->
                    repo.playlists.get(mediaId.removePrefix(EpisodeMedia.PLAYLIST_PREFIX))
                        ?.takeIf { !it.deleted }?.let { EpisodeMedia.playlistFolder(it, iconUri(R.drawable.ic_tab_playlists)) }
                else -> tabs().firstOrNull { it.mediaId == mediaId }
            }
            val item = folder ?: repo.episodes.getWithPodcast(mediaId)?.let(EpisodeMedia::item)
            if (item != null) LibraryResult.ofItem(item, null)
            else LibraryResult.ofError(SessionError.ERROR_BAD_VALUE)
        }

        override fun onGetChildren(
            session: MediaLibrarySession,
            browser: MediaSession.ControllerInfo,
            parentId: String,
            page: Int,
            pageSize: Int,
            params: LibraryParams?,
        ): ListenableFuture<LibraryResult<ImmutableList<MediaItem>>> = future {
            val dao = repo.episodes
            val limit = restrictedLimit(browser, parentId, params)
            val items: List<MediaItem> = when {
                parentId == EpisodeMedia.ROOT -> limitTabs(tabs())
                parentId == EpisodeMedia.QUEUE ->
                    queueRows(
                        utility = listOf(EpisodeMedia.speedFolder(prefs.speed, iconUri(PlayerButtons.speedIcon(prefs.speed)))) +
                            listOfNotNull(chaptersRow()) +
                            listOfNotNull(moreFromLoaded()) +
                            listOfNotNull(continueRow()),
                        episodes = dao.getQueue().map { EpisodeMedia.item(it, row = true) },
                        limit = limit,
                    )
                parentId == EpisodeMedia.CONTINUE -> dao.getContinue(CONTINUE_LIMIT).map { EpisodeMedia.item(it, row = true) }
                parentId == EpisodeMedia.SPEED -> Settings.SPEED_CHOICES.map { speedChoiceItem(it) }
                parentId == EpisodeMedia.CHAPTERS -> {
                    val current = currentChapterIndex()
                    val icon = iconUri(R.drawable.ic_car_chapters)
                    chapters.mapIndexed { i, c ->
                        EpisodeMedia.chapterChoice(c.startMs, c.title.ifBlank { "Chapter ${i + 1}" }, i == current, icon)
                    }
                }
                parentId == EpisodeMedia.INBOX -> EpisodeMedia.itemsByDate(dao.getInbox())
                parentId == EpisodeMedia.PODCASTS -> podcastsTab()
                parentId.startsWith(EpisodeMedia.PODCAST_PREFIX) -> {
                    val id = parentId.removePrefix(EpisodeMedia.PODCAST_PREFIX).toLongOrNull()
                    val book = id?.let { repo.podcasts.get(it) }?.let { Books.isBookFeed(it.feedUrl) } == true
                    when {
                        id == null -> emptyList()
                        // Audiobooks phase 1: a book's parts in listening order.
                        book -> dao.getBookParts(id).map { EpisodeMedia.item(it, row = true) }
                        else -> dao.getForPodcast(id, 100).map { EpisodeMedia.item(it, row = true) }
                    }
                }
                parentId.startsWith(EpisodeMedia.MORE_FROM_PREFIX) -> {
                    val id = parentId.removePrefix(EpisodeMedia.MORE_FROM_PREFIX).toLongOrNull()
                    if (id == null) emptyList() else dao.getForPodcast(id, 100).map { EpisodeMedia.item(it, row = true) }
                }
                parentId == EpisodeMedia.PLAYLISTS ->
                    repo.playlists.getAll().map { EpisodeMedia.playlistFolder(it, iconUri(R.drawable.ic_tab_playlists)) }
                parentId.startsWith(EpisodeMedia.PLAYLIST_PREFIX) -> {
                    val p = repo.playlists.get(parentId.removePrefix(EpisodeMedia.PLAYLIST_PREFIX))
                    if (p == null || p.deleted) emptyList()
                    else repo.playlistEpisodes(PlaylistJson.parse(p.filtersJson)).map { EpisodeMedia.item(it, row = true) }
                }
                else -> return@future LibraryResult.ofError(SessionError.ERROR_BAD_VALUE)
            }
            LibraryResult.ofItemList(pageOf(items, page, pageSize), params)
        }

        // ---- Search (the car's search button, typed or spoken) ----

        override fun onSearch(
            session: MediaLibrarySession,
            browser: MediaSession.ControllerInfo,
            query: String,
            params: LibraryParams?,
        ): ListenableFuture<LibraryResult<Void>> = future {
            val count = search(query).size
            session.notifySearchResultChanged(browser, query, count, params)
            LibraryResult.ofVoid()
        }

        override fun onGetSearchResult(
            session: MediaLibrarySession,
            browser: MediaSession.ControllerInfo,
            query: String,
            page: Int,
            pageSize: Int,
            params: LibraryParams?,
        ): ListenableFuture<LibraryResult<ImmutableList<MediaItem>>> = future {
            restrictedLimit(browser, "search", params)
            LibraryResult.ofItemList(pageOf(search(query), page, pageSize), params)
        }
    }

    /** "More from <podcast>": the loaded episode's podcast, at the top of the car's Queue tab. */
    private suspend fun moreFromLoaded(): MediaItem? {
        val id = player.currentMediaItem?.mediaId ?: return null
        val podcastId = repo.episodes.get(id)?.podcastId ?: return null
        return repo.podcasts.get(podcastId)?.let(EpisodeMedia::moreFromFolder)
    }

    /** "Continue listening (n)" in the Queue tab (phase 13), when there are started episodes not queued. */
    private suspend fun continueRow(): MediaItem? {
        val list = repo.episodes.getContinue(CONTINUE_LIMIT)
        if (list.isEmpty()) return null
        return EpisodeMedia.continueFolder(list.size, list.first().episode.title, iconUri(R.drawable.ic_tab_latest))
    }

    /** "Chapters (n)" at the top of the Queue tab, when the loaded episode has chapters. */
    private fun chaptersRow(): MediaItem? {
        if (chapters.isEmpty() || player.currentMediaItem == null) return null
        val current = chapters.getOrNull(currentChapterIndex())?.title?.takeIf { it.isNotBlank() }
        return EpisodeMedia.chaptersFolder(chapters.size, current, iconUri(R.drawable.ic_car_chapters))
    }

    /**
     * Like a speed: Android Auto plays whatever is tapped, so a chapter arrives as a request to play
     * it. Hand back what's loaded, at the chapter's start, so it carries on from there.
     */
    private fun chapterPicked(startMs: Long?): ListenableFuture<MediaItemsWithStartPosition> {
        val count = player.mediaItemCount
        if (startMs == null || count == 0 || player.playbackState == Player.STATE_ENDED) {
            return Futures.immediateFailedFuture(IllegalStateException("No episode loaded for that chapter"))
        }
        val items = (0 until count).map { player.getMediaItemAt(it) }
        app.player.keepFromHighlights() // phase 19: choosing a chapter ends a preview, as in the app
        skipPlayer.keepLoadedOnce = true // phase 14b: seek instead of reloading the episode
        return Futures.immediateFuture(MediaItemsWithStartPosition(items, player.currentMediaItemIndex, startMs))
    }

    private fun speedChoiceItem(speed: Float): MediaItem =
        EpisodeMedia.speedChoice(speed, abs(speed - prefs.speed) < 0.01f, iconUri(PlayerButtons.speedIcon(speed)))

    /**
     * Android Auto plays whatever is tapped in a list, so a speed from the speed list arrives as a
     * request to play it. Set the speed, then hand back what was already loaded, at the same spot,
     * so it carries on (Android Auto then shows the playing screen with the new speed).
     */
    private fun speedPicked(speed: Float?): ListenableFuture<MediaItemsWithStartPosition> {
        if (speed != null) setSpeed(speed)
        val count = player.mediaItemCount
        if (count > 0 && player.playbackState != Player.STATE_ENDED) {
            val items = (0 until count).map { player.getMediaItemAt(it) }
            skipPlayer.keepLoadedOnce = true // phase 14b: carry on without reloading (no pause)
            return Futures.immediateFuture(MediaItemsWithStartPosition(items, player.currentMediaItemIndex, player.currentPosition))
        }
        return future {
            val head = repo.queueHead() ?: throw IllegalStateException("Speed set; nothing to play")
            player.setPauseAtEndOfMediaItems(true)
            MediaItemsWithStartPosition(playlist(head), 0, EpisodeMedia.startPosition(head))
        }
    }

    // ---- Row 37 C4: the car's list limits ----

    /** The car's root hints, as last logged (so a reconnect with the same hints doesn't log again). */
    private var loggedRootHints: String? = null
    /** Root children the car shows (Media3's EXTRAS_KEY_ROOT_CHILDREN_LIMIT), null when not sent. */
    private var rootChildrenLimit: Int? = null
    /** "<package> <list>" -> the restricted limit last logged for it. */
    private val loggedListLimits = HashMap<String, String>()

    private fun Bundle.intOrNull(key: String): Int? = if (containsKey(key)) getInt(key) else null

    /** Logs what the car says about its lists when it connects (INFO, so it shows in a bug report). */
    private fun logRootHints(browser: MediaSession.ControllerInfo, params: LibraryParams?) {
        val hints = params?.extras ?: Bundle.EMPTY
        rootChildrenLimit = hints.intOrNull(MediaConstants.EXTRAS_KEY_ROOT_CHILDREN_LIMIT)
        val text = "root children ${CarRows.limitText(rootChildrenLimit)}" +
            ", queue while driving ${CarRows.limitText(hints.intOrNull(CarRows.KEY_ROOT_HINT_MAX_QUEUE_ITEMS_WHILE_RESTRICTED))}" +
            ", media API ${CarRows.limitText(hints.intOrNull(CarRows.KEY_ROOT_HINT_MEDIA_SESSION_API))}" +
            ", host ${hints.getString(CarRows.KEY_ROOT_HINT_MEDIA_HOST_VERSION) ?: "not sent"}" +
            ", all hints ${hints.keySet().sorted()}"
        val key = "${browser.packageName}: $text"
        if (key != loggedRootHints) {
            loggedRootHints = key
            Log.i(TAG, "Car limits: ${browser.packageName} $text")
        }
    }

    /**
     * The most rows of [list] the car shows while driving (MediaBrowserExtras'
     * KEY_HINT_VIEW_MAX_ITEMS_WHILE_RESTRICTED in the request's options), logged when it changes.
     * Null when the car doesn't say, or with C4 switched off.
     */
    private fun restrictedLimit(browser: MediaSession.ControllerInfo, list: String, params: LibraryParams?): Int? {
        val limit = params?.extras?.intOrNull(CarRows.KEY_HINT_VIEW_MAX_ITEMS_WHILE_RESTRICTED)
        val name = when {
            list.startsWith(EpisodeMedia.PODCAST_PREFIX) -> "podcast"
            list.startsWith(EpisodeMedia.PLAYLIST_PREFIX) -> "playlist"
            list.startsWith(EpisodeMedia.MORE_FROM_PREFIX) -> "morefrom"
            else -> list
        }
        val key = "${browser.packageName} $name"
        val text = CarRows.limitText(limit)
        if (loggedListLimits.put(key, text) != text) Log.i(TAG, "Car limits: $key list, $text rows while driving")
        return if (CarRows.RESPECT_LIMITS) limit else null
    }

    /** The Queue tab: the next episodes stay within what the car shows while driving. */
    private fun queueRows(utility: List<MediaItem>, episodes: List<MediaItem>, limit: Int?): List<MediaItem> =
        CarRows.firstRowsFirst(utility, episodes, limit)

    /** The tabs, cut to what the car shows at its top (Queue first, so it always stays). */
    private fun limitTabs(tabs: List<MediaItem>): List<MediaItem> {
        val limit = rootChildrenLimit
        if (!CarRows.RESPECT_LIMITS || limit == null || limit <= 0 || limit >= tabs.size) return tabs
        Log.i(TAG, "Car limits: the car shows $limit tabs; leaving out ${tabs.drop(limit).map { it.mediaMetadata.title }}")
        return tabs.take(limit)
    }

    private fun pageOf(items: List<MediaItem>, page: Int, pageSize: Int): ImmutableList<MediaItem> {
        val from = (page.toLong() * pageSize).coerceAtMost(items.size.toLong()).toInt()
        val to = (from + pageSize).coerceAtMost(items.size)
        return ImmutableList.copyOf(items.subList(from, to))
    }

    /**
     * The four tabs at the top of Android Auto (the most it shows), with their icons. Phase 7:
     * Playlists took the Latest tab's place in the car (Latest stays on the phone and web).
     */
    private fun tabs(): List<MediaItem> {
        val list = MediaConstants.EXTRAS_VALUE_CONTENT_STYLE_LIST_ITEM
        val grid = MediaConstants.EXTRAS_VALUE_CONTENT_STYLE_GRID_ITEM
        return listOf(
            EpisodeMedia.folder(EpisodeMedia.QUEUE, "Queue", icon = iconUri(R.drawable.ic_tab_queue), childStyle = list),
            EpisodeMedia.folder(EpisodeMedia.INBOX, "New Episodes", icon = iconUri(R.drawable.ic_tab_new), childStyle = list),
            EpisodeMedia.folder(EpisodeMedia.PLAYLISTS, "Playlists", icon = iconUri(R.drawable.ic_tab_playlists), childStyle = list),
            EpisodeMedia.folder(
                EpisodeMedia.PODCASTS,
                "Podcasts",
                MediaMetadata.MEDIA_TYPE_FOLDER_PODCASTS,
                icon = iconUri(R.drawable.ic_tab_podcasts),
                childStyle = grid,
            ),
        )
    }

    /**
     * The Podcasts tab. Audiobooks phase 1 (the car shows at most four tabs, so books go here): books first
     * under a "Books" heading, then the shows under "Podcasts". Without books it's the shows alone.
     */
    private suspend fun podcastsTab(): List<MediaItem> {
        val shows = repo.podcasts.getAll()
        val books = repo.podcasts.getBooks()
        if (books.isEmpty()) return shows.map { EpisodeMedia.podcastFolder(it) }
        return books.map { EpisodeMedia.podcastFolder(it, group = "Books") } + shows.map { EpisodeMedia.podcastFolder(it, group = "Podcasts") }
    }

    private fun iconUri(res: Int): Uri = "android.resource://$packageName/$res".toUri()

    private fun likePattern(query: String): String =
        "%" + query.trim().replace("\\", "\\\\").replace("%", "\\%").replace("_", "\\_") + "%"

    /**
     * Matching podcasts (as folders) first, then matching episodes, newest first. Row 37 C6: under
     * "Podcasts" and "Episodes" headings (group titles; Android Auto documents them for search
     * results at developer.android.com/training/cars/media/create-media-browser/browsable-search).
     */
    private suspend fun search(query: String): List<MediaItem> {
        if (query.isBlank()) return emptyList()
        val pattern = likePattern(query)
        val podcastHeading = if (CarRows.SEARCH_HEADINGS) "Podcasts" else null
        val episodeHeading = if (CarRows.SEARCH_HEADINGS) "Episodes" else null
        val podcasts = repo.podcasts.search(pattern).map { EpisodeMedia.podcastFolder(it, podcastHeading) }
        val episodes = repo.episodes.search(pattern, 50).map { EpisodeMedia.item(it, episodeHeading, row = true) }
        return podcasts + episodes
    }

    /**
     * What "play [query]" should start (phase 10, see data/VoiceMatch.kt):
     *  - nothing, "podcasts", "Earshot": carry on with the loaded episode, else the top of the queue;
     *  - "the latest <show>": that show's newest unplayed episode;
     *  - a show's name (spelled loosely): its newest unplayed episode (an unfollowed show she still
     *    has episodes of: the one part way through);
     *  - otherwise the newest episode whose title matches (exactly, then loosely).
     */
    private suspend fun voiceSearch(query: String): EpisodeWithPodcast? {
        val intent = VoiceMatch.parse(query)
        Log.i(TAG, "Voice: \"$query\" -> $intent")
        suspend fun newestOf(show: String): EpisodeWithPodcast? {
            VoiceMatch.best(show, repo.podcasts.getAll()) { it.title }?.let { podcast ->
                val episodes = repo.episodes.getForPodcast(podcast.id, 50)
                return episodes.firstOrNull { !it.episode.played } ?: episodes.firstOrNull()
            }
            // A show she unfollowed but still has episodes of (Continue listening): the one she was
            // part way through, else its newest unplayed. A show name beats an episode-title match.
            val podcast = VoiceMatch.best(show, repo.podcasts.getUnfollowedWithEpisodes()) { it.title } ?: return null
            val episodes = repo.episodes.getForPodcast(podcast.id, 50)
            return episodes.firstOrNull { !it.episode.played && it.episode.positionMs > 0 }
                ?: episodes.firstOrNull { !it.episode.played } ?: episodes.firstOrNull()
        }
        return when (intent) {
            VoiceMatch.Intent.Resume -> {
                val loaded = player.currentMediaItem?.mediaId?.takeIf { player.playbackState != Player.STATE_ENDED }
                loaded?.let { repo.episodes.getWithPodcast(it) } ?: repo.queueHead()
            }
            is VoiceMatch.Intent.Latest -> newestOf(intent.show) ?: anyMatch(query)
            is VoiceMatch.Intent.Any -> newestOf(intent.text) ?: anyMatch(intent.text)
        }
    }

    /** An episode by title: a plain "contains" match first, then a loose one over recent episodes. */
    private suspend fun anyMatch(text: String): EpisodeWithPodcast? {
        repo.episodes.search(likePattern(text), 1).firstOrNull()?.let { return it }
        val recent = repo.episodes.getQueue() + repo.episodes.getLatest(300)
        return VoiceMatch.best(text, recent, min = 0.7) { it.episode.title }
    }

    override fun onTaskRemoved(rootIntent: Intent?) {
        val p = session?.player
        if (p == null || !p.playWhenReady || p.mediaItemCount == 0) stopSelf()
    }

    override fun onDestroy() {
        audioManager.unregisterAudioDeviceCallback(deviceCallback)
        // Final position save, then download cleanup (nothing is loaded any more). Uses the app scope
        // because this service's scope is about to be cancelled.
        val saveId = player.currentMediaItem?.mediaId?.takeIf { player.playbackState != Player.STATE_ENDED && previewOf(it) == null }
        app.player.setHighlights(null)
        val position = player.currentPosition
        val dao = repo.episodes
        player.removeListener(listener)
        protectedEpisodeId = null
        trackTimeSaved()
        flushTimeSaved()
        writeTimeSaved()
        listening.finish()
        app.appScope.launch {
            if (saveId != null && !stillWhereLoaded(saveId, position)) dao.savePosition(saveId, position, System.currentTimeMillis())
            app.cleanupDownloads("playback session ended")
        }
        saveJob?.cancel()
        scope.cancel()
        session?.run {
            player.release()
            release()
        }
        session = null
        super.onDestroy()
    }

    companion object {
        private const val CONTINUE_LIMIT = 20
        /** Phase 19: "Say that again, slower". */
        private const val SAY_AGAIN_SPEED = 0.8f
        private const val ANDROID_AUTO_PACKAGE = "com.google.android.projection.gearhead"
        /** Row 26 (A4): after this long playing, a new error gets fresh retries. */
        private const val RETRY_RESET_MS = 60_000L

        /**
         * Id of the episode loaded in the player, unless it has played to the end. Download cleanup
         * never deletes this one. Null when nothing is loaded or the service isn't running.
         */
        @Volatile
        var protectedEpisodeId: String? = null
            private set
    }
}
