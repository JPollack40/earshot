package com.earshot.app.data

/**
 * Row 32 (D3): the matching and ranking rules of the one search field, for its local sections (her
 * podcasts, episodes, transcripts, bookmarks, settings). The web player has the same rules in
 * web/src/globalSearch.ts; both are checked against shared/test-vectors/globalSearch.json.
 *
 * Words can be in any order and in any of an item's fields; "quoted phrases" must appear as written.
 * Case is ignored, and curly quotes match straight ones. A match in the title ranks above a match
 * only in the other fields (author, show notes, note); within the title, an exact title beats a title
 * that starts with what was typed, which beats words that start title words, which beats words found
 * anywhere in the title.
 */
object GlobalSearch {
    /** Results shown in each section before "Show all N". */
    const val PREVIEW = 3

    /** How many recent searches are kept. */
    const val RECENT_MAX = 8

    const val EXACT = 100
    const val TITLE_PREFIX = 80
    const val TITLE_WORDS = 60
    const val TITLE_ALL = 40
    const val TITLE_SOME = 30
    const val OTHER_ONLY = 20

    private val space = Regex("""\s+""")

    /** Lower case, straight quotes, single spaces. */
    fun fold(s: String): String = space.replace(
        s.lowercase().replace('’', '\'').replace('‘', '\'').replace('“', '"').replace('”', '"'),
        " ",
    ).trim()

    /** The words and "quoted phrases" of a query (same rules as the podcast page's episode search). */
    fun terms(query: String): List<String> = EpisodeSearch.terms(fold(query))

    /**
     * How well an item with [title] and [other] text matches [query]: 0 when some word isn't in either,
     * else one of the ranks above (higher is better).
     */
    fun rank(title: String, other: String, query: String): Int {
        val terms = terms(query)
        if (terms.isEmpty()) return 0
        val t = fold(title)
        val o = fold(other)
        if (!terms.all { t.contains(it) || o.contains(it) }) return 0
        val q = terms.joinToString(" ")
        return when {
            t == q -> EXACT
            t.startsWith(q) -> TITLE_PREFIX
            terms.all { startsWord(t, it) } -> TITLE_WORDS
            terms.all { t.contains(it) } -> TITLE_ALL
            terms.any { t.contains(it) } -> TITLE_SOME
            else -> OTHER_ONLY
        }
    }

    /** True when [term] appears in [text] at the start of a word. */
    fun startsWord(text: String, term: String): Boolean {
        var i = text.indexOf(term)
        while (i >= 0) {
            if (i == 0 || !text[i - 1].isLetterOrDigit()) return true
            i = text.indexOf(term, i + 1)
        }
        return false
    }

    /**
     * The items that match [query], best first. Items that rank the same keep the order they came in
     * (callers pass them pinned-first, newest-first and so on).
     */
    fun <T> ranked(items: List<T>, query: String, title: (T) -> String, other: (T) -> String): List<T> =
        items.map { it to rank(title(it), other(it), query) }
            .filter { it.second > 0 }
            .sortedByDescending { it.second }
            .map { it.first }

    /** How many of a section's [count] results show: [PREVIEW] until "Show all" is tapped. */
    fun shown(count: Int, expanded: Boolean): Int = if (expanded) count else minOf(count, PREVIEW)

    /** The "Show all N" link's text, or null when everything already shows. */
    fun showAllLabel(count: Int, expanded: Boolean): String? = if (!expanded && count > PREVIEW) "Show all $count" else null

    /** The recent-searches list after searching for [query]: newest first, no repeats (any case), at most [RECENT_MAX]. */
    fun addRecent(recent: List<String>, query: String): List<String> {
        val q = space.replace(query.trim(), " ")
        if (q.isEmpty()) return recent
        return (listOf(q) + recent.filterNot { it.equals(q, ignoreCase = true) }).take(RECENT_MAX)
    }

    /**
     * D4: directory episodes worth showing. Episodes of shows she already follows are left out (the
     * Episodes section has those), and the same episode listed twice shows once.
     * [feedUrlOf] and [keyOf] read a result's feed address and an id for the episode (guid or audio).
     */
    fun <T> directoryEpisodes(results: List<T>, followedFeeds: Collection<String>, feedUrlOf: (T) -> String, keyOf: (T) -> String): List<T> {
        val followed = followedFeeds.map { Repository.feedKey(it) }.toSet()
        val seen = HashSet<String>()
        return results.filter { r ->
            val feed = Repository.feedKey(feedUrlOf(r))
            feed !in followed && seen.add(feed + "\n" + keyOf(r))
        }
    }
}
