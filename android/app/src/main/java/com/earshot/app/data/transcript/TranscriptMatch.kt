package com.earshot.app.data.transcript

import kotlin.math.abs

/**
 * Row 28 (A18): does the transcript fit the copy of the audio being played? Deepgram fetches the audio
 * itself, so it can get other inserted ads than the phone's download or stream; then ad (and chapter)
 * times are off by an ad's length. Equal length doesn't prove equal content, so this is a first net.
 *
 * Pure, for the JVM tests.
 */
object TranscriptMatch {
    /** A difference above this (about 2 s) means another copy. */
    const val TOLERANCE_MS = 2_000L

    /**
     * True when the timings are probably off for the copy being played ([playedMs], the player's
     * length; 0 = unknown, never "off"). [madeFromMs] is the length the transcript was made from
     * (0 = unknown, e.g. a feed transcript or one from another device): then only a transcript whose
     * speech runs past the end of this copy ([lastSegmentEndMs]) is surely from another one.
     */
    fun timingsOff(madeFromMs: Long, lastSegmentEndMs: Long, playedMs: Long): Boolean {
        if (playedMs <= 0) return false
        if (madeFromMs > 0) return abs(madeFromMs - playedMs) > TOLERANCE_MS
        return lastSegmentEndMs > playedMs + TOLERANCE_MS
    }

    /** The sentence shown when [timingsOff]. */
    const val NOTE = "Ad times may be off for this copy of the episode: it isn't the same length as the audio the transcript was made from " +
        "(the show may have inserted other ads). Automatic ad skipping uses the Skip ad button for it instead."

    /** Whether a transcript coming back from sync is the one already here (so this phone's audio length still applies). */
    fun sameTranscript(localSource: String, local: List<Segment>, remoteSource: String, remote: List<Segment>): Boolean =
        localSource == remoteSource && local.size == remote.size && local.lastOrNull()?.endMs == remote.lastOrNull()?.endMs
}
