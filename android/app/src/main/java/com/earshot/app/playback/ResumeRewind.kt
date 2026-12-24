package com.earshot.app.playback

/**
 * Phase 13: on resuming after a pause or an interruption (a call, a navigation prompt), back up a
 * little so the listener catches the end of the interrupted sentence. Longer pauses back up more.
 */
object ResumeRewind {
    /**
     * How far to back up after [pausedForMs] of silence: nothing under a second (a quick tap), 2 s
     * under a minute, 5 s under an hour, 10 s after that. An [interrupted] stop (another app took the
     * audio) always backs up at least 3 s, since it cut in mid-sentence.
     */
    fun amountMs(pausedForMs: Long, interrupted: Boolean, book: Boolean = false): Long {
        val base = if (book) bookAmountMs(pausedForMs) else when {
            pausedForMs < 1_000 -> 0L
            pausedForMs < 60_000 -> 2_000L
            pausedForMs < 60 * 60_000 -> 5_000L
            else -> 10_000L
        }
        return if (interrupted && pausedForMs >= 500) maxOf(base, 3_000L) else base
    }

    /**
     * Audiobooks phase 1: a story needs more context after a break than a podcast does. Nothing under
     * a second, 2 s under a minute, 10 s under an hour, 30 s under a day, a minute after that.
     */
    fun bookAmountMs(pausedForMs: Long): Long = when {
        pausedForMs < 1_000 -> 0L
        pausedForMs < 60_000 -> 2_000L
        pausedForMs < 60 * 60_000 -> 10_000L
        pausedForMs < 24 * 60 * 60_000 -> 30_000L
        else -> 60_000L
    }

    /** The start position for an episode (or [book] part) loaded again [sinceLastPlayMs] after it was last played. */
    fun startFor(positionMs: Long, sinceLastPlayMs: Long, book: Boolean = false): Long =
        if (positionMs <= 0) positionMs else (positionMs - amountMs(sinceLastPlayMs, interrupted = false, book = book)).coerceAtLeast(0)
}
