package com.earshot.app.playback

/**
 * Row 35 (B5): the muted-playback guard. With the phone's media volume at zero for [holdMs] while an
 * episode plays, Earshot pauses (so it doesn't play through the episode unheard), goes back to where
 * the sound stopped, and says why. Not in the car (Android Auto sets its own volume) and only while
 * the setting is on (Settings > Playback > Pause when the volume is at zero).
 *
 * Fed one sample a second by the playback service while playing. Pure, so it is unit-tested.
 */
class MutedGuard(private val holdMs: Long = HOLD_MS) {
    private var mutedSince = -1L
    private var mutedAtPosition = 0L
    private var mutedEpisode: String? = null

    /**
     * A sample at [nowMs] (elapsed time): whether the volume is at zero, and where [episodeId] is.
     * Returns the position to go back to (where the sound stopped) when it is time to pause, else null.
     * After a pause it starts counting again from the next muted sample.
     */
    fun sample(nowMs: Long, muted: Boolean, episodeId: String?, positionMs: Long): Long? {
        if (!muted || episodeId == null) {
            reset()
            return null
        }
        if (mutedSince < 0 || mutedEpisode != episodeId) {
            mutedSince = nowMs
            mutedAtPosition = positionMs
            mutedEpisode = episodeId
            return null
        }
        if (nowMs - mutedSince < holdMs) return null
        val back = mutedAtPosition.coerceIn(0, positionMs.coerceAtLeast(0))
        reset()
        return back
    }

    /** Playback stopped or the volume came back: forget the muted stretch. */
    fun reset() {
        mutedSince = -1L
        mutedAtPosition = 0L
        mutedEpisode = null
    }

    companion object {
        const val HOLD_MS = 10_000L

        /** What she is told (notification, banner and the activity log). */
        fun message(title: String, backMs: Long): String {
            val name = title.takeIf { it.isNotBlank() }?.let { "“${it.take(80)}”" } ?: "the episode"
            return "Paused $name: the media volume was at zero. Press play to carry on from where the sound stopped (${com.earshot.app.data.FinishRule.clock(backMs)})."
        }
    }
}
