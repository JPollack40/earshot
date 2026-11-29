package com.earshot.app.playback

import android.os.SystemClock
import android.util.Log
import com.earshot.app.EarshotApp
import com.earshot.app.data.db.Jump
import com.earshot.app.data.history.JumpCause
import com.earshot.app.data.history.JumpKeep
import kotlinx.coroutines.launch

/**
 * Row 34 (B2): the jump record. The playback service calls [onSeek] for every seek of the playing
 * episode (Player.DISCONTINUITY_REASON_SEEK), and the row goes into the `jumps` table with its cause.
 *
 * A seek doesn't say who asked for it, so whoever starts one leaves a short-lived hint first:
 * the service before its own seeks ([JumpHints.service]: ad and chapter skips, resume rewind), the
 * phone app before it asks the session ([JumpHints.app]: chapter, transcript line, bookmark, seek
 * bar), and the session's player ([JumpHints.player]: skip / seek / chapter, for the notification,
 * earbuds and the car). [JumpCause.resolve] picks the cause from them. All of this runs on the main
 * thread (the player's and the session's).
 *
 * The record stays on the phone; it is trimmed to [JumpKeep.DAYS] days at every service start.
 */
class JumpLog(private val app: EarshotApp) {
    fun onSeek(episodeId: String, fromMs: Long, toMs: Long, inCar: Boolean) {
        val cause = JumpHints.take(inCar)
        if (!JumpKeep.worthRecording(fromMs, toMs)) return
        val jump = Jump(
            episodeId = episodeId,
            at = System.currentTimeMillis(),
            fromMs = fromMs,
            toMs = toMs,
            cause = cause,
            device = if (inCar) "car" else "phone",
        )
        app.appScope.launch {
            try {
                app.db.jumps().insert(jump)
            } catch (e: Exception) {
                Log.w("Earshot", "Couldn't save a jump", e)
            }
        }
    }

    /** Drops jumps older than [JumpKeep.DAYS] days, and any beyond [JumpKeep.MAX_ROWS]. */
    fun trim() {
        app.appScope.launch {
            try {
                val old = app.db.jumps().deleteOlderThan(JumpKeep.cutoff(System.currentTimeMillis()))
                val extra = app.db.jumps().trimTo(JumpKeep.MAX_ROWS)
                if (old + extra > 0) Log.i("Earshot", "Jump record: removed $old older than ${JumpKeep.DAYS} days, $extra over the limit")
            } catch (e: Exception) {
                Log.w("Earshot", "Couldn't trim the jump record", e)
            }
        }
    }
}

/** Short-lived notes of who asked for the next seek (see [JumpLog]). */
object JumpHints {
    private const val FRESH_MS = 2_000L
    private const val BUTTON_FRESH_MS = 1_500L

    private class Hint(val cause: String, val at: Long)

    @Volatile private var service: Hint? = null
    @Volatile private var app: Hint? = null
    @Volatile private var player: Hint? = null
    @Volatile private var mediaButtonAt = 0L

    private fun now() = SystemClock.elapsedRealtime()

    /** The service is about to seek for its own reason (an ad, a skipped chapter, resume rewind). */
    fun service(cause: String) { service = Hint(cause, now()) }

    /** The phone app is about to ask the session to seek. */
    fun app(cause: String) { app = Hint(cause, now()) }

    /** The session's player was asked to skip, seek or pick a chapter. */
    fun player(kind: String) { player = Hint(kind, now()) }

    /** A media button (earbuds, headset, steering wheel) was pressed. */
    fun mediaButton() { mediaButtonAt = now() }

    /** The cause of the seek that just happened; the hints are used up. */
    fun take(inCar: Boolean): String {
        val t = now()
        fun Hint?.fresh() = this?.takeIf { t - it.at <= FRESH_MS }?.cause
        val cause = JumpCause.resolve(
            service = service.fresh(),
            app = app.fresh(),
            player = player.fresh(),
            inCar = inCar,
            mediaButton = mediaButtonAt > 0 && t - mediaButtonAt <= BUTTON_FRESH_MS,
        )
        service = null
        app = null
        player = null
        return cause
    }
}
