package com.earshot.app.data.ai

import com.earshot.app.data.transcript.Segment

/**
 * Phase 19 (A5): learns a show's usual intro by comparing the start of an episode's transcript with the same
 * show's other episodes. Plain text matching on the phone, no AI. The same rules as web/src/skipSpans.ts
 * (repeatedIntro); both run shared/test-vectors/repeatedIntro.json.
 */
object RepeatedIntro {
    /** How much of the start of each episode is compared. */
    const val WINDOW_MS = 300_000L
    /** Words in a row that must match. */
    private const val RUN = 4
    /** Other episodes that must have them. */
    const val MIN_OTHERS = 2
    private const val MIN_WORDS = 20
    private const val MIN_MS = 10_000L
    private const val MAX_MS = 180_000L
    private const val MIN_SHARE = 0.6
    /** Different words in between (a guest's name, the date). */
    private const val GAP_MS = 4_000L
    /** Nothing said in between (theme music). */
    private const val QUIET_GAP_MS = 20_000L
    private const val EDGE_RUN = 6
    /** An intro says the show's name, at most this long before the repeated part ("Welcome to ..."). After it doesn't
     * count: an ad often runs straight into the hosts' own hello. */
    private const val NAME_BEFORE_MS = 3_000L
    /** After these, the name is part of an ad's web address or code. */
    private val ADDRESS = setOf("com", "org", "net", "edu", "io", "slash", "code")
    private val NOT_NAME = setOf("the", "a", "podcast", "show")
    /** Too common to tell a show by. */
    private val COMMON = setOf("american", "history", "little", "people", "really", "stories", "things")

    private class Word(val w: String, val s: Long, val e: Long)

    private val APOSTROPHES = Regex("['‘’ʼ`]")
    private val NOT_WORD = Regex("[^\\p{L}\\p{N}]+")

    private fun plainWords(text: String): List<String> =
        text.lowercase().replace(APOSTROPHES, "").replace(NOT_WORD, " ").split(" ").filter { it.isNotEmpty() }

    /** The words of the first [WINDOW_MS], each with its share of its line's time. */
    private fun timedWords(segments: List<Segment>): List<Word> = segments.filter { it.startMs < WINDOW_MS }.flatMap { seg ->
        val list = plainWords(seg.text)
        val len = (seg.endMs - seg.startMs).coerceAtLeast(0)
        list.mapIndexed { i, w -> Word(w, seg.startMs + len * i / list.size, seg.startMs + len * (i + 1) / list.size) }
    }

    /**
     * How [show] sounds when it's said, without spaces ("Gom Jabbar: A Dune Podcast" = "gomjabbar"), and its longest
     * word when that is telling enough, since transcripts misspell names.
     */
    private fun namesOf(show: String): List<String> {
        val words = plainWords(show.split(Regex("[:|(–—]| - ")).firstOrNull { it.isNotBlank() } ?: show)
        val main = words.filter { it !in NOT_NAME }.ifEmpty { words }
        val longest = main.filter { it.length >= 6 && it !in COMMON }.maxByOrNull { it.length }
        return listOfNotNull(main.joinToString("").ifEmpty { null }, longest)
    }

    private fun runs(words: List<Word>): List<String> = words.map { it.w }.windowed(RUN) { it.joinToString(" ") }

    /**
     * The stretches near the start of [segments] whose words also open at least [MIN_OTHERS] of [others] (the
     * same show's other episodes) and where [show]'s name is said: without it, it's a repeated ad, or a stock joke
     * in the middle of the story. Empty with fewer others to compare.
     */
    fun find(show: String, segments: List<Segment>, others: List<List<Segment>>): List<AdSpan> {
        val words = timedWords(segments)
        if (words.size < MIN_WORDS || others.size < MIN_OTHERS) return emptyList()
        val names = namesOf(show)
        val seenIn = HashMap<String, Int>()
        for (other in others) runs(timedWords(other)).toSet().forEach { seenIn[it] = (seenIn[it] ?: 0) + 1 }
        val marked = BooleanArray(words.size)
        runs(words).forEachIndexed { i, r -> if ((seenIn[r] ?: 0) >= MIN_OTHERS) marked.fill(true, i, i + RUN) }

        // Runs of repeated words, joined over short gaps.
        val found = mutableListOf<IntRange>()
        for (i in words.indices) {
            if (!marked[i]) continue
            if (i > 0 && marked[i - 1]) found[found.lastIndex] = found.last().first..i else found += i..i
        }
        val groups = mutableListOf<MutableList<IntRange>>()
        for (r in found) {
            val last = groups.lastOrNull()?.last()
            val limit = if (last != null && r.first == last.last + 1) QUIET_GAP_MS else GAP_MS
            if (last != null && words[r.first].s - words[last.last].e <= limit) groups.last() += r else groups += mutableListOf(r)
        }
        return groups.mapNotNull { g ->
            // A few common words matching at either edge aren't part of the intro.
            fun short(r: IntRange) = r.last - r.first + 1 < EDGE_RUN
            while (g.size > 1 && short(g.first())) g.removeAt(0)
            while (g.size > 1 && short(g.last())) g.removeAt(g.lastIndex)
            val from = g.first().first
            val to = g.last().last
            val count = g.sumOf { it.last - it.first + 1 }
            val start = words[from].s
            val end = words[to].e
            if (count < MIN_WORDS || count.toDouble() / (to - from + 1) < MIN_SHARE) return@mapNotNull null
            if (end - start !in MIN_MS..MAX_MS) return@mapNotNull null
            val near = words.filterIndexed { i, x -> x.e >= start - NAME_BEFORE_MS && i <= to && words.getOrNull(i - 1)?.w !in ADDRESS }
                .joinToString("") { it.w }
            if (names.none { it in near }) return@mapNotNull null
            AdSpan(start, end, "Usual intro", AdSpan.INTRO)
        }
    }
}
