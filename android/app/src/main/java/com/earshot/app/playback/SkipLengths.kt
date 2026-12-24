package com.earshot.app.playback

import androidx.annotation.OptIn
import androidx.media3.common.C
import androidx.media3.common.ForwardingPlayer
import androidx.media3.common.MediaItem
import androidx.media3.common.PlaybackException
import androidx.media3.common.Player
import androidx.media3.common.util.UnstableApi
import androidx.media3.session.CommandButton
import com.earshot.app.data.history.JumpCause
import com.google.common.collect.ImmutableList

/**
 * The session's player. Skip back / forward use the current skip lengths (which can change at any
 * time, per podcast) instead of ExoPlayer's fixed increments. Everything that skips goes through
 * here: the app, the notification, the lock screen, headset buttons and Android Auto.
 *
 * The player holds the whole queue (so Android Auto can show it), but "next" and "previous" from
 * steering-wheel and headset buttons still skip by time and never change episode (phase 17: during a
 * found ad, Next jumps to just before the ad ends). Picking another
 * episode in the queue goes to [onJump], so the service can save the current position and start
 * the chosen one where it was left off.
 */
@OptIn(UnstableApi::class)
class SkipLengthPlayer(player: Player) : ForwardingPlayer(player) {
    @Volatile var backMs = 15_000L
    @Volatile var forwardMs = 30_000L

    /** Called (instead of seeking) when a controller asks for another item in the playlist. */
    var onJump: ((index: Int) -> Unit)? = null

    /**
     * Phase 17: steering-wheel and earbud Next. Returns true when the service handled the press (a found
     * ad is playing: it jumps to just before the ad ends); otherwise Next skips forward by time as before.
     */
    var onNext: (() -> Boolean)? = null

    override fun seekToNext() {
        if (onNext?.invoke() != true) seekForward()
    }
    override fun seekToNextMediaItem() = seekToNext()
    override fun seekToPrevious() = seekBack()
    override fun seekToPreviousMediaItem() = seekBack()

    /**
     * Phase 14b: set just before the service hands back what is already loaded (a speed or chapter
     * picked from a list in the car). The next [setMediaItems] with the same episodes then only seeks
     * (or does nothing for a speed), instead of reloading the episode, which paused playback while it
     * buffered again. Used once.
     */
    @Volatile var keepLoadedOnce = false

    override fun setMediaItems(mediaItems: List<MediaItem>, startIndex: Int, startPositionMs: Long) {
        if (keepLoadedOnce) {
            keepLoadedOnce = false
            val state = playbackState
            val same = mediaItems.size == mediaItemCount &&
                mediaItems.indices.all { mediaItems[it].mediaId == getMediaItemAt(it).mediaId }
            if (same && startIndex == currentMediaItemIndex && state != Player.STATE_IDLE && state != Player.STATE_ENDED) {
                if (kotlin.math.abs(startPositionMs - currentPosition) > 1_000) {
                    JumpHints.player(JumpCause.CHAPTER) // row 34: a chapter picked from the car's list
                    super.seekTo(startIndex, startPositionMs)
                }
                return
            }
        }
        super.setMediaItems(mediaItems, startIndex, startPositionMs)
    }

    override fun seekTo(mediaItemIndex: Int, positionMs: Long) {
        val jump = onJump
        if (jump != null && mediaItemIndex != currentMediaItemIndex) {
            jump(mediaItemIndex)
        } else {
            JumpHints.player(JumpCause.SEEK)
            super.seekTo(mediaItemIndex, positionMs)
        }
    }

    /** Row 34 (B2): a plain seek from a controller (the seek bar, the car's scrubber). */
    override fun seekTo(positionMs: Long) {
        JumpHints.player(JumpCause.SEEK)
        super.seekTo(positionMs)
    }

    override fun seekToDefaultPosition(mediaItemIndex: Int) {
        val jump = onJump
        if (jump != null && mediaItemIndex != currentMediaItemIndex) jump(mediaItemIndex) else super.seekToDefaultPosition(mediaItemIndex)
    }

    /**
     * Row 26 (A4): turns the player's technical error ("Source error") into one calm sentence with
     * the next step. The media session reads the error from here for the platform session, so the
     * lock screen and Android Auto's error screen show this sentence. Returns null to keep the original.
     */
    var friendlyError: ((PlaybackException) -> String?)? = null

    override fun getPlayerError(): PlaybackException? {
        val error = super.getPlayerError() ?: return null
        val text = friendlyError?.invoke(error) ?: return error
        return PlaybackException(text, error.cause, error.errorCode)
    }

    override fun getSeekBackIncrement(): Long = backMs
    override fun getSeekForwardIncrement(): Long = forwardMs

    /** Phase 19: moves a skip back's target to a sentence start (raw target, from) when a timed transcript has one. */
    var snapBack: ((rawTargetMs: Long, fromMs: Long) -> Long)? = null

    override fun seekBack() {
        val from = currentPosition
        val raw = (from - backMs).coerceAtLeast(0)
        JumpHints.player(JumpCause.SKIP)
        super.seekTo(snapBack?.invoke(raw, from) ?: raw)
    }

    override fun seekForward() {
        val target = currentPosition + forwardMs
        val d = duration
        JumpHints.player(JumpCause.SKIP)
        super.seekTo(if (d != C.TIME_UNSET) target.coerceAtMost(d) else target)
    }
}

/** "15 seconds", "1 minute", "5 minutes" */
fun skipLengthName(ms: Long): String {
    val s = ms / 1000
    return when {
        s % 60 == 0L && s >= 60 -> if (s == 60L) "1 minute" else "${s / 60} minutes"
        else -> "$s seconds"
    }
}

/** Short form for buttons: "15", "1m", "5m" */
fun skipLengthShort(ms: Long): String {
    val s = ms / 1000
    return if (s >= 60 && s % 60 == 0L) "${s / 60}m" else "$s"
}

/**
 * Skip back / forward in the previous / next slots of the notification and Android Auto. Media3
 * has numbered icons only for 5, 10, 15 and 30 seconds; other lengths get the plain skip icon,
 * with the length in the button's name.
 */
@OptIn(UnstableApi::class)
fun skipButtons(backMs: Long, forwardMs: Long): ImmutableList<CommandButton> {
    val backIcon = when (backMs) {
        5_000L -> CommandButton.ICON_SKIP_BACK_5
        10_000L -> CommandButton.ICON_SKIP_BACK_10
        15_000L -> CommandButton.ICON_SKIP_BACK_15
        30_000L -> CommandButton.ICON_SKIP_BACK_30
        else -> CommandButton.ICON_SKIP_BACK
    }
    val forwardIcon = when (forwardMs) {
        5_000L -> CommandButton.ICON_SKIP_FORWARD_5
        10_000L -> CommandButton.ICON_SKIP_FORWARD_10
        15_000L -> CommandButton.ICON_SKIP_FORWARD_15
        30_000L -> CommandButton.ICON_SKIP_FORWARD_30
        else -> CommandButton.ICON_SKIP_FORWARD
    }
    return ImmutableList.of(
        CommandButton.Builder(backIcon)
            .setPlayerCommand(Player.COMMAND_SEEK_BACK)
            .setDisplayName("Back ${skipLengthName(backMs)}")
            .setSlots(CommandButton.SLOT_BACK)
            .build(),
        CommandButton.Builder(forwardIcon)
            .setPlayerCommand(Player.COMMAND_SEEK_FORWARD)
            .setDisplayName("Forward ${skipLengthName(forwardMs)}")
            .setSlots(CommandButton.SLOT_FORWARD)
            .build(),
    )
}
