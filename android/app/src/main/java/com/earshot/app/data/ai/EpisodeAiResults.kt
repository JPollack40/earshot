package com.earshot.app.data.ai

/**
 * Phase 11: what the "ai" edge function makes from a transcript, in plain Kotlin (no JSON here,
 * so the logic can be unit tested). Parsing lives in [EpisodeAiStore].
 */
object AiKinds {
    const val CHAPTERS = "chapters"
    const val SUMMARY = "summary"
    const val ADS = "ads"
    const val MENTIONS = "mentions"
}

/** Something talked about in the episode. [type]: "book", "film", "person", "place", "podcast" or "other". */
data class Mention(val atMs: Long, val name: String, val type: String, val note: String)

/** One ad read or ad break, from [startMs] to where the episode's own content resumes ([endMs]). */
data class AdSpan(val startMs: Long, val endMs: Long, val label: String)

/** A key moment in a summary. */
data class SummaryPoint(val atMs: Long, val text: String)

/** Phase 13: an answer to a typed question about an episode, with supporting quotes and their times. */
data class EpisodeAnswer(val question: String, val answer: String, val quotes: List<AnswerQuote>, val model: String = "")

/**
 * Row 27 (A12): a supporting quote. [found]: the "ai" function found its words in the transcript near its
 * time (shown with a tick) or didn't (greyed, "not found in the transcript"); null from a function deployed
 * before row 27 (shown as before).
 */
data class AnswerQuote(val atMs: Long, val text: String, val found: Boolean? = null)

data class EpisodeSummary(val text: String, val points: List<SummaryPoint>, val model: String = "")

/** "button" (the default since phase 13) shows a Skip ad button; "auto" skips found ads by itself; "off" ignores them. */
object AdSkip {
    const val AUTO = "auto"
    const val BUTTON = "button"
    const val OFF = "off"

    fun label(mode: String) = when (mode) {
        BUTTON -> "Show a Skip ad button"
        OFF -> "Off"
        else -> "Skip automatically"
    }

    /** An ad section that runs to the end of the episode (its real length isn't known here). */
    const val TO_END = Long.MAX_VALUE / 4

    private val AD_CHAPTER = Regex("""^\s*(ad|ads|ad break|advert|advertisement|commercial|sponsor|sponsored|sponsors)\b""", RegexOption.IGNORE_CASE)

    /** True for a generated chapter that is an ad break ("Ad break", "Sponsor: …"). */
    fun isAdChapter(title: String) = AD_CHAPTER.containsMatchIn(title)

    /**
     * Phase 14: ads from generated chapters, for episodes where Find ads hasn't run. The "ai" function's
     * chapters mark ad breaks as their own chapter titled "Ad break" or "Sponsor: <name>"; each runs to
     * the next chapter (the last one to the end). [chapters] are (start ms, title), in any order.
     */
    fun fromChapters(chapters: List<Pair<Long, String>>): List<AdSpan> {
        val sorted = chapters.sortedBy { it.first }
        return sorted.mapIndexedNotNull { i, (start, title) ->
            if (!isAdChapter(title)) return@mapIndexedNotNull null
            val end = sorted.getOrNull(i + 1)?.first ?: TO_END
            if (end > start) AdSpan(start, end, title.trim()) else null
        }
    }

    /**
     * The ad playing at [positionMs], if any. An ad is only "playing" from its start up to 1.5 s
     * before its end, so seeking to its end never lands back inside it.
     */
    fun current(ads: List<AdSpan>, positionMs: Long): AdSpan? =
        ads.firstOrNull { positionMs >= it.startMs && positionMs < it.endMs - 1_500 }

    /**
     * Where automatic skipping should jump to from [positionMs], or null to carry on. Back-to-back
     * ads (gap under 5 s) are skipped together. Ads already skipped once while this episode was
     * loaded ([alreadySkipped], by start time) are left alone, so going back into one plays it.
     */
    fun skipTarget(ads: List<AdSpan>, positionMs: Long, alreadySkipped: Set<Long> = emptySet()): Long? {
        var ad = current(ads, positionMs) ?: return null
        if (ad.startMs in alreadySkipped) return null
        var end = ad.endMs
        while (true) {
            val next = ads.firstOrNull { it.startMs > ad.startMs && it.startMs <= end + 5_000 && it.endMs > end } ?: break
            ad = next
            end = next.endMs
        }
        return end
    }

    /** Phase 17: how much of the ad's end Smart Next leaves to play, so the show's return isn't clipped. */
    const val NEXT_LEAD_IN_MS = 1_000L

    /**
     * Phase 17: where a steering-wheel / earbud Next goes while a found ad plays: just before the ad (and any
     * straight after it) ends, or [TO_END] when it runs to the end. Null when no ad is playing, so Next
     * skips by time. Ads already skipped once count too: Next is an explicit press.
     */
    fun nextTarget(ads: List<AdSpan>, positionMs: Long): Long? {
        val end = skipTarget(ads, positionMs) ?: return null
        if (end >= TO_END) return TO_END
        return (end - NEXT_LEAD_IN_MS).coerceAtLeast(positionMs + 1)
    }
}
