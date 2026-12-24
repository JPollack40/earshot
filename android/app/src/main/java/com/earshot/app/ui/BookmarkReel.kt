package com.earshot.app.ui

import android.content.Context
import android.util.Log
import androidx.annotation.OptIn
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.media3.common.AudioAttributes
import androidx.media3.common.C
import androidx.media3.common.MediaItem
import androidx.media3.common.PlaybackException
import androidx.media3.common.Player
import androidx.media3.common.util.UnstableApi
import androidx.media3.exoplayer.ExoPlayer
import androidx.media3.exoplayer.source.DefaultMediaSourceFactory
import com.earshot.app.playback.StreamCache

/** One stretch the reel plays. */
data class ReelClip(val bookmarkId: String, val title: String, val showTitle: String, val uri: String, val startMs: Long, val endMs: Long)

/**
 * Plays bookmarks back to back, while the Bookmarks page is open. It has a player of its own, so the queue, the
 * episodes' positions and the listening history aren't touched; taking the audio focus pauses the main player.
 */
@OptIn(UnstableApi::class)
class BookmarkReel(private val context: Context) {
    var clips by mutableStateOf<List<ReelClip>>(emptyList())
        private set
    var index by mutableIntStateOf(0)
        private set
    var playing by mutableStateOf(false)
        private set

    /** Clips that couldn't be played (the audio is gone, or can't start in the middle). */
    var skipped by mutableIntStateOf(0)
        private set
    val current: ReelClip? get() = clips.getOrNull(index)

    private var player: ExoPlayer? = null

    fun start(list: List<ReelClip>, speed: Float) {
        stop()
        if (list.isEmpty()) return
        skipped = 0
        index = 0
        clips = list
        player = ExoPlayer.Builder(context)
            .setMediaSourceFactory(DefaultMediaSourceFactory(context).setDataSourceFactory(StreamCache.dataSourceFactory(context)))
            .setAudioAttributes(
                AudioAttributes.Builder().setUsage(C.USAGE_MEDIA).setContentType(C.AUDIO_CONTENT_TYPE_SPEECH).build(),
                /* handleAudioFocus = */ true,
            )
            .setHandleAudioBecomingNoisy(true)
            .build()
            .apply {
                addListener(listener)
                setMediaItems(list.map(::item))
                setPlaybackSpeed(speed)
                prepare()
                play()
            }
    }

    fun toggle() {
        player?.let { if (it.isPlaying) it.pause() else it.play() }
    }

    fun next() {
        player?.let { if (it.hasNextMediaItem()) it.seekToNextMediaItem() else stop() }
    }

    fun previous() {
        player?.let { if (it.hasPreviousMediaItem()) it.seekToPreviousMediaItem() else it.seekTo(0) }
    }

    fun stop() {
        player?.release()
        player = null
        clips = emptyList()
        playing = false
    }

    private fun item(c: ReelClip) = MediaItem.Builder()
        .setUri(c.uri)
        .setClippingConfiguration(
            MediaItem.ClippingConfiguration.Builder()
                .setStartPositionMs(c.startMs)
                .setEndPositionMs(maxOf(c.endMs, c.startMs + MIN_CLIP_MS))
                .build(),
        )
        .build()

    private val listener = object : Player.Listener {
        override fun onIsPlayingChanged(isPlaying: Boolean) {
            playing = isPlaying
        }

        override fun onMediaItemTransition(mediaItem: MediaItem?, reason: Int) {
            player?.let { index = it.currentMediaItemIndex }
        }

        override fun onPlaybackStateChanged(playbackState: Int) {
            if (playbackState == Player.STATE_ENDED) stop()
        }

        override fun onPlayerError(error: PlaybackException) {
            Log.w("Earshot", "Bookmark reel: \"${current?.title}\" couldn't be played", error)
            skipped++
            val p = player ?: return
            if (p.hasNextMediaItem()) {
                p.seekToNextMediaItem()
                p.prepare()
                p.play()
            } else {
                stop()
            }
        }
    }

    private companion object {
        const val MIN_CLIP_MS = 5_000L
    }
}
