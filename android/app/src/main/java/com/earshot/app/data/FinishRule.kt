package com.earshot.app.data

/**
 * Row 35 (B4): when an episode counts as finished. With less than the chosen time left (30 s, 1, 2, 5
 * or 10 minutes), leaving it (another episode is played, or the queue moves on) marks it played, so
 * closing credits and outro ads don't leave half-finished rows in Continue listening. The default,
 * "At the end only", keeps the old rule (played only when it plays to its end).
 *
 * App-wide in Settings (synced with the web player in the settings row as "finishThresholdMs") and
 * per show on this phone (podcast page > Playback settings). The web player has a copy of this rule
 * (web/src/finish.ts); both are checked against shared/test-vectors/finishThreshold.json.
 */
object FinishRule {
    /** 0 = at the end only. */
    val CHOICES_MS = listOf(0L, 30_000L, 60_000L, 120_000L, 300_000L, 600_000L)

    const val DEFAULT_MS = 0L

    /** The threshold for a show: its own if set, else the app-wide one. Unknown values count as 0. */
    fun effectiveMs(appMs: Long, showMs: Long?): Long = (showMs ?: appMs).coerceAtLeast(0)

    /**
     * True when leaving an episode at [positionMs] of [durationMs] counts as finishing it. Never for
     * an unknown length or position, and never before the halfway point, so a 3-minute trailer with a
     * 5-minute threshold isn't marked played the moment it starts.
     */
    fun countsAsFinished(positionMs: Long, durationMs: Long, thresholdMs: Long): Boolean {
        if (thresholdMs <= 0 || durationMs <= 0 || positionMs <= 0) return false
        if (positionMs * 2 < durationMs) return false
        return durationMs - positionMs <= thresholdMs
    }

    /** "At the end only", "30 seconds left", "1 minute left", "10 minutes left". */
    fun label(ms: Long): String = when {
        ms <= 0 -> "At the end only"
        ms < 60_000 -> "${ms / 1000} seconds left"
        ms == 60_000L -> "1 minute left"
        else -> "${ms / 60_000} minutes left"
    }

    /** "1:20" for a time left. */
    fun clock(ms: Long): String {
        val s = (ms.coerceAtLeast(0) + 500) / 1000
        return "%d:%02d".format(s / 60, s % 60)
    }
}
