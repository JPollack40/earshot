package com.earshot.app.playback

import android.content.ComponentName
import androidx.core.content.ContextCompat
import androidx.media3.common.MediaItem
import androidx.media3.common.Player
import androidx.media3.session.MediaController
import androidx.media3.session.SessionToken
import com.earshot.app.EarshotApp
import com.earshot.app.data.Settings
import com.earshot.app.data.ai.Highlight
import com.earshot.app.data.ai.HighlightsDone
import com.earshot.app.data.ai.HighlightsPlay
import com.earshot.app.data.db.EpisodeWithPodcast
import com.earshot.app.data.history.JumpCause
import com.google.common.util.concurrent.ListenableFuture
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharedFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asSharedFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch

data class NowPlaying(
    val episodeId: String? = null,
    val title: String = "",
    val podcastTitle: String = "",
    val artworkUrl: String? = null,
    val isPlaying: Boolean = false,
    val isBuffering: Boolean = false,
    val positionMs: Long = 0,
    val durationMs: Long = 0,
    val speed: Float = 1f,
)

/** Row 26 (A4): playback stopped on an error. [canRetry] offers a Retry button in the app. */
data class PlaybackIssue(val text: String, val canRetry: Boolean)

/** After a big jump, where "Back to mm:ss" returns to (phase 10). Shown until [untilMs] (wall clock). */
data class JumpBack(val episodeId: String, val fromMs: Long, val untilMs: Long)

sealed interface SleepTimer {
    data object Off : SleepTimer
    data class At(val endsAtMs: Long) : SleepTimer
    data object EndOfEpisode : SleepTimer
    /** Audiobooks phase 1: pause where the chapter ends (the end of the file when it has no chapters). */
    data object EndOfChapter : SleepTimer
}

/**
 * App-wide handle on the playback service. Lives as long as the process (owned by EarshotApp),
 * so the UI can come and go while audio keeps playing.
 */
class PlayerConnection(private val app: EarshotApp) {
    private var controller: MediaController? = null
    private var future: ListenableFuture<MediaController>? = null
    private val pending = mutableListOf<(MediaController) -> Unit>()

    private val _state = MutableStateFlow(NowPlaying(speed = Settings.playbackDefaults(app).value.speed))
    val state: StateFlow<NowPlaying> = _state.asStateFlow()

    private val _sleep = MutableStateFlow<SleepTimer>(SleepTimer.Off)
    val sleepTimer: StateFlow<SleepTimer> = _sleep.asStateFlow()
    private var sleepJob: Job? = null
    private var tickJob: Job? = null

    // Phase 20 (C4): Finish by. The service reads it and nudges the speed.
    private val _finishBy = MutableStateFlow<FinishBy?>(null)
    val finishBy: StateFlow<FinishBy?> = _finishBy.asStateFlow()

    fun setFinishBy(f: FinishBy?) {
        _finishBy.value = f
    }

    // Row 26 (A4): the service reports a playback error it couldn't recover from; the app shows it
    // with Retry (the service also shows a toast and the car shows it as an error).
    private val _issues = MutableSharedFlow<PlaybackIssue>(extraBufferCapacity = 4)
    val issues: SharedFlow<PlaybackIssue> = _issues.asSharedFlow()

    /** Called by the service. */
    fun reportIssue(issue: PlaybackIssue) {
        _issues.tryEmit(issue)
    }

    /** Retry after an error: prepares again from the same place and plays. */
    fun retry() = withController { c ->
        if (c.playbackState == Player.STATE_IDLE) c.prepare()
        c.play()
    }

    // ---- Phase 19 (A7): the highlights preview. The service runs it; the app shows and stops it. ----

    private val _highlights = MutableStateFlow<HighlightsPlay?>(null)
    /** The preview playing now, or null. */
    val highlights: StateFlow<HighlightsPlay?> = _highlights.asStateFlow()

    private val _highlightsDone = MutableStateFlow<HighlightsDone?>(null)
    /** A preview that just played to its end, until the app has asked what to do with the episode. */
    val highlightsDone: StateFlow<HighlightsDone?> = _highlightsDone.asStateFlow()

    /** Called by the service. */
    fun setHighlights(h: HighlightsPlay?) {
        _highlights.value = h
        if (h != null) _highlightsDone.value = null
    }

    /** Called by the service. */
    fun reportHighlightsDone(d: HighlightsDone) {
        _highlightsDone.value = d
    }

    fun clearHighlightsDone() {
        _highlightsDone.value = null
    }

    fun playHighlights(episodeId: String, ranges: List<Highlight>) = withController {
        it.sendCustomCommand(
            PlayerButtons.highlightsCommand,
            android.os.Bundle().apply {
                putString(PlayerButtons.ARG_EPISODE, episodeId)
                putLongArray(PlayerButtons.ARG_STARTS, ranges.map { r -> r.startMs }.toLongArray())
                putLongArray(PlayerButtons.ARG_ENDS, ranges.map { r -> r.endMs }.toLongArray())
                putStringArray(PlayerButtons.ARG_LABELS, ranges.map { r -> r.label }.toTypedArray())
            },
        )
    }

    /** Stops the preview: the episode goes back to its saved place, and what was loaded before comes back, paused. */
    fun stopHighlights() = withController { it.sendCustomCommand(PlayerButtons.highlightsCommand, android.os.Bundle.EMPTY) }

    /**
     * Ends the preview but plays on from here as normal listening: the place is saved again and the episode joins
     * the queue. Also what choosing a moment yourself (seek bar, chapter, transcript line) does.
     */
    fun keepFromHighlights() {
        val h = _highlights.value ?: return
        _highlights.value = null
        app.appScope.launch { app.repository.queueFirst(h.episodeId) }
    }

    private val _jumpBack = MutableStateFlow<JumpBack?>(null)
    val jumpBack: StateFlow<JumpBack?> = _jumpBack.asStateFlow()
    private var jumpJob: Job? = null

    /**
     * A jump of 30 s or more within the playing episode (chapter, transcript line, bookmark,
     * scrubber) offers a way back for a few seconds. Skip buttons don't count.
     */
    private fun noteJump(c: MediaController, targetMs: Long) {
        val id = c.currentMediaItem?.mediaId ?: return
        // Phase 19: from a preview, "Back to" is the episode's own place, not the passage that was playing.
        val from = _highlights.value?.takeIf { it.episodeId == id }?.returnMs ?: c.currentPosition
        if (kotlin.math.abs(targetMs - from) < JUMP_MIN_MS) return
        val j = JumpBack(id, from, System.currentTimeMillis() + JUMP_SHOW_MS)
        _jumpBack.value = j
        jumpJob?.cancel()
        jumpJob = app.appScope.launch {
            delay(JUMP_SHOW_MS)
            if (_jumpBack.value == j) _jumpBack.value = null
        }
    }

    /** "Back to mm:ss": returns to where the last big jump started. */
    fun undoJump() {
        val j = _jumpBack.value ?: return
        _jumpBack.value = null
        withController { c ->
            if (c.currentMediaItem?.mediaId == j.episodeId) {
                JumpHints.app(JumpCause.BACK)
                c.seekTo(j.fromMs)
            }
        }
    }

    fun dismissJump() {
        _jumpBack.value = null
    }

    fun connect() {
        if (controller != null || future != null) return
        val token = SessionToken(app, ComponentName(app, PlaybackService::class.java))
        val f = MediaController.Builder(app, token)
            .setListener(object : MediaController.Listener {
                override fun onDisconnected(controller: MediaController) {
                    this@PlayerConnection.controller = null
                    future = null
                    tickJob?.cancel()
                }
            })
            .buildAsync()
        future = f
        f.addListener({
            val c = try {
                f.get()
            } catch (e: Exception) {
                future = null
                return@addListener
            }
            controller = c
            c.addListener(listener)
            updateState()
            val queued = pending.toList()
            pending.clear()
            queued.forEach { it(c) }
            loadQueueHead(c)
            startTicker()
        }, ContextCompat.getMainExecutor(app))
    }

    private fun withController(block: (MediaController) -> Unit) {
        val c = controller
        if (c != null) {
            block(c)
        } else {
            pending += block
            connect()
        }
    }

    private fun startTicker() {
        tickJob?.cancel()
        tickJob = app.appScope.launch {
            while (true) {
                delay(500)
                if (controller?.isPlaying == true) updateState()
            }
        }
    }

    private val listener = object : Player.Listener {
        override fun onEvents(player: Player, events: Player.Events) {
            updateState()
        }

        override fun onPlaybackStateChanged(playbackState: Int) {
            // The service checks this flag before starting the next queued episode.
            if (playbackState == Player.STATE_ENDED && (_sleep.value == SleepTimer.EndOfEpisode || _sleep.value == SleepTimer.EndOfChapter)) {
                _sleep.value = SleepTimer.Off
                SleepHold.saveTimer(app, null)
            }
        }
    }

    private fun updateState() {
        val c = controller ?: return
        val md = c.mediaMetadata
        _state.value = NowPlaying(
            episodeId = c.currentMediaItem?.mediaId,
            title = md.title?.toString().orEmpty(),
            podcastTitle = md.artist?.toString().orEmpty(),
            artworkUrl = md.artworkUri?.toString(),
            isPlaying = c.isPlaying,
            isBuffering = c.playbackState == Player.STATE_BUFFERING,
            positionMs = c.currentPosition.coerceAtLeast(0),
            durationMs = c.duration.takeIf { it > 0 } ?: 0,
            speed = c.playbackParameters.speed,
        )
    }

    // ---- Commands ----

    /**
     * Plays an episode. Only the id is sent: the service looks the episode up, moves it to the top
     * of the queue and resumes from the saved position (the same path Android Auto uses).
     */
    fun play(item: EpisodeWithPodcast) {
        val id = item.episode.id
        withController { c ->
            // Same episode still loaded: just resume. After it has ended, load it again instead,
            // because its download may have been deleted when it finished.
            if (c.currentMediaItem?.mediaId == id && c.playbackState != Player.STATE_ENDED) {
                app.appScope.launch { app.repository.queueFirst(id) }
                // Phase 19: playing the episode whose highlights are on ends the preview, back at its own place.
                _highlights.value?.takeIf { it.episodeId == id }?.let {
                    _highlights.value = null
                    JumpHints.app(JumpCause.HIGHLIGHT)
                    c.seekTo(it.returnMs)
                }
                c.play()
                return@withController
            }
            c.setMediaItem(MediaItem.Builder().setMediaId(id).build())
            c.prepare()
            c.play()
        }
    }

    /**
     * Phase 15: "Hey Google, play <show> on Earshot" on the phone (MEDIA_PLAY_FROM_SEARCH). Hands the
     * words to the service, which picks the episode the same way as a voice request in the car.
     * A blank query resumes what's loaded.
     */
    fun playFromSearch(query: String?) {
        withController { c ->
            if (query.isNullOrBlank()) {
                if (c.mediaItemCount > 0) {
                    c.play()
                } else {
                    app.appScope.launch { app.repository.queueHead()?.let { play(it) } }
                }
                return@withController
            }
            c.setMediaItem(
                MediaItem.Builder()
                    .setRequestMetadata(MediaItem.RequestMetadata.Builder().setSearchQuery(query).build())
                    .build(),
            )
            c.prepare()
            c.play()
        }
    }

    /**
     * Plays an episode from [positionMs] (a transcript line, a bookmark or a search result). If it's
     * already loaded it just seeks there.
     */
    fun playAt(item: EpisodeWithPodcast, positionMs: Long, cause: String = JumpCause.SEEK) {
        val id = item.episode.id
        withController { c ->
            if (c.currentMediaItem?.mediaId == id && c.playbackState != Player.STATE_ENDED) {
                noteJump(c, positionMs)
                keepFromHighlights()
                JumpHints.app(cause) // row 34 (B2)
                c.seekTo(positionMs)
                c.play()
                return@withController
            }
            c.setMediaItem(MediaItem.Builder().setMediaId(id).build(), positionMs.coerceAtLeast(1))
            c.prepare()
            c.play()
        }
    }

    /** At app start, show the top of the queue in the mini player, paused, ready to resume. */
    private fun loadQueueHead(c: MediaController) {
        if (c.mediaItemCount > 0) return
        app.appScope.launch {
            val head = app.repository.queueHead() ?: return@launch
            if (c.mediaItemCount > 0) return@launch
            c.setMediaItem(MediaItem.Builder().setMediaId(head.episode.id).build())
            c.prepare()
        }
    }

    fun togglePlay() = withController { if (it.isPlaying) it.pause() else it.play() }

    /** Skips by an exact length (the app knows the current podcast's skip lengths). */
    fun skipBy(deltaMs: Long, cause: String = JumpCause.SKIP) = withController { c ->
        val target = (c.currentPosition + deltaMs).coerceAtLeast(0)
        val d = c.duration
        JumpHints.app(cause) // row 34 (B2)
        c.seekTo(if (d > 0) target.coerceAtMost(d) else target)
    }

    /** Phase 19: skip back through the service, which lands it on a sentence start when it can. */
    fun skipBackSnapped() = withController { it.seekBack() }

    /** Phase 19: "Say that again, slower": the last sentence again at 0.8x, then back to speed. */
    fun sayAgain() = withController { it.sendCustomCommand(PlayerButtons.sayAgainCommand, android.os.Bundle.EMPTY) }

    /** [cause]: why, for the jump record (row 34, B2): the seek bar unless the caller says otherwise. */
    fun seekTo(positionMs: Long, cause: String = JumpCause.SEEK) = withController {
        noteJump(it, positionMs)
        keepFromHighlights()
        JumpHints.app(cause)
        it.seekTo(positionMs)
    }

    /**
     * Sets (or with null, clears) a sleep timer of [minutes]. [fromEpisodeId] / [fromPositionMs] say
     * what was playing and where, so an episode that ends under the timer can go back there (row 25).
     * Row 25 (A17): the end time is saved, so the timer comes back if Android restarts the app.
     */
    fun setSleepTimer(minutes: Int?, fromEpisodeId: String? = _state.value.episodeId, fromPositionMs: Long = _state.value.positionMs) {
        sleepJob?.cancel()
        if (minutes == null) {
            _sleep.value = SleepTimer.Off
            SleepHold.saveTimer(app, null)
            return
        }
        val now = System.currentTimeMillis()
        val endsAt = now + minutes * 60_000L
        SleepHold.saveTimer(app, SavedSleepTimer(SavedSleepTimer.KIND_AT, endsAt, now, fromEpisodeId, fromPositionMs))
        runTimerUntil(endsAt)
    }

    private fun runTimerUntil(endsAt: Long) {
        sleepJob?.cancel()
        _sleep.value = SleepTimer.At(endsAt)
        sleepJob = app.appScope.launch {
            delay((endsAt - System.currentTimeMillis()).coerceAtLeast(0))
            withController { it.pause() } // phase 17: also when only the car or the service is connected
            _sleep.value = SleepTimer.Off
            SleepHold.saveTimer(app, null)
        }
    }

    fun sleepAtEndOfEpisode(fromEpisodeId: String? = _state.value.episodeId, fromPositionMs: Long = _state.value.positionMs) {
        sleepJob?.cancel()
        _sleep.value = SleepTimer.EndOfEpisode
        SleepHold.saveTimer(
            app,
            SavedSleepTimer(SavedSleepTimer.KIND_END_OF_EPISODE, 0, System.currentTimeMillis(), fromEpisodeId, fromPositionMs),
        )
    }

    /** Audiobooks phase 1: pause at the end of the chapter playing (the service watches for it). */
    fun sleepAtEndOfChapter(fromEpisodeId: String? = _state.value.episodeId, fromPositionMs: Long = _state.value.positionMs) {
        sleepJob?.cancel()
        _sleep.value = SleepTimer.EndOfChapter
        SleepHold.saveTimer(
            app,
            SavedSleepTimer(SavedSleepTimer.KIND_END_OF_CHAPTER, 0, System.currentTimeMillis(), fromEpisodeId, fromPositionMs),
        )
    }

    /** Audiobooks phase 1: the service paused at a chapter end, so the timer is done. */
    fun endOfChapterReached() {
        if (_sleep.value != SleepTimer.EndOfChapter) return
        _sleep.value = SleepTimer.Off
        SleepHold.saveTimer(app, null)
    }

    private var sleepRestored = false

    /**
     * Row 25 (A17): brings back a sleep timer saved before Android stopped the app, with the time it
     * had left. Runs once per process (from here and from the playback service's start).
     */
    @Synchronized
    fun restoreSleepTimer() {
        if (sleepRestored) return
        sleepRestored = true
        if (_sleep.value != SleepTimer.Off) return
        val saved = SleepHold.savedTimer(app)
        when (val t = SavedSleepTimer.restore(saved, System.currentTimeMillis())) {
            is SleepTimer.At -> {
                android.util.Log.i("PlayerConnection", "Sleep timer restored: ${(t.endsAtMs - System.currentTimeMillis()) / 1000} s left")
                runTimerUntil(t.endsAtMs)
            }
            SleepTimer.EndOfEpisode -> {
                android.util.Log.i("PlayerConnection", "Sleep timer restored: end of episode")
                _sleep.value = SleepTimer.EndOfEpisode
            }
            SleepTimer.EndOfChapter -> {
                android.util.Log.i("PlayerConnection", "Sleep timer restored: end of chapter")
                _sleep.value = SleepTimer.EndOfChapter
            }
            SleepTimer.Off -> if (saved != null) SleepHold.saveTimer(app, null)
        }
    }

    init {
        restoreSleepTimer()
    }

    private companion object {
        const val JUMP_MIN_MS = 30_000L
        const val JUMP_SHOW_MS = 8_000L
    }
}
