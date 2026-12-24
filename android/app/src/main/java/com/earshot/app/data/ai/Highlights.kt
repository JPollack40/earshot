package com.earshot.app.data.ai

/** One passage of the highlights preview. */
data class Highlight(val startMs: Long, val endMs: Long, val label: String)

/**
 * The preview playing now. The episode's saved place ([returnMs]) isn't touched while it plays; [previousId] is what
 * was loaded before, brought back (paused) when it ends.
 */
data class HighlightsPlay(val episodeId: String, val title: String, val ranges: List<Highlight>, val returnMs: Long, val previousId: String?)

/** A preview that played to its end, for the "keep it?" question. */
data class HighlightsDone(val episodeId: String, val title: String)

/**
 * Phase 19 (A7): which passage plays next. The same rules as web/src/skipSpans.ts; both run
 * shared/test-vectors/highlights.json.
 */
object HighlightsPlan {
    /** [step]'s answer when every passage has played. */
    const val DONE = -1L

    /** A seek can land a little early, so a passage counts from this much before its start. */
    private const val EARLY_MS = 1_000L

    /** Where to jump from [positionMs]: null = keep playing, [DONE] = all have played, else the next passage's start. */
    fun step(ranges: List<Highlight>, positionMs: Long): Long? {
        for (r in ranges) {
            if (positionMs < r.startMs - EARLY_MS) return r.startMs
            if (positionMs < r.endMs) return null
        }
        return DONE
    }

    /** Which passage (from 0) plays at [positionMs]; the next one when between two. */
    fun index(ranges: List<Highlight>, positionMs: Long): Int =
        ranges.indexOfFirst { positionMs < it.endMs }.let { if (it < 0) ranges.lastIndex else it }

    /**
     * A feed's podcast:soundbite clips as passages: 5 s to 10 min each, in order, overlaps dropped.
     * A single clip is no preview of an episode, so it takes two.
     * [clips] are (start ms, length ms, title).
     */
    fun fromSoundbites(clips: List<Triple<Long, Long, String>>): List<Highlight> {
        val out = mutableListOf<Highlight>()
        for ((start, length, title) in clips.sortedBy { it.first }) {
            if (start < 0 || length !in 5_000L..600_000L) continue
            if (out.isNotEmpty() && start < out.last().endMs) continue
            out += Highlight(start, start + length, title.trim().ifEmpty { "Clip" })
        }
        return if (out.size < 2) emptyList() else out
    }
}
