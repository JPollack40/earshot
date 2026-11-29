package com.earshot.app.data

/**
 * Row 36: triage and library extras. Pure rules, the same on the phone and the web player
 * (web/src/triage.ts), checked against shared/test-vectors/triage.json.
 *
 * [TriageEp] is what the rules look at for one episode; the screens build it from the database
 * row (phone) or the synced row (web). [show] is anything that tells the podcasts apart (the
 * podcast's id or feed address); [showTitle] is used only by "by show" ordering.
 */
data class TriageEp(
    val id: String,
    val show: String = "",
    val showTitle: String = "",
    val title: String = "",
    val pubDate: Long = 0,
    /** The length the feed states (or the real length when the feed gives none). 0 = unknown. */
    val durationMs: Long = 0,
    val positionMs: Long = 0,
    val played: Boolean = false,
    val lastPlayedAt: Long = 0,
    val inInbox: Boolean = false,
    val queued: Boolean = false,
    /** When the user (or sync) last changed it; 0 = never touched (e.g. back catalogue). */
    val changedAt: Long = 0,
    val downloaded: Boolean = false,
    val bookmarked: Boolean = false,
    val starred: Boolean = false,
    val pinned: Boolean = false,
)

object Triage {
    const val DAY_MS = 24L * 60 * 60 * 1000

    /** Lower case, straight quotes, anything but letters and digits as single spaces. */
    fun normalize(s: String): String =
        s.lowercase().replace('‘', '\'').replace('’', '\'')
            .replace(Regex("[^a-z0-9]+"), " ").trim()

    // ------------------------------------------------------------------ D7: date headings, "new since"

    /** The car's buckets: Today, Yesterday, This week, This month, Older. [todayStart] is local midnight. */
    fun dateGroup(t: Long, todayStart: Long): String = when {
        t >= todayStart -> "Today"
        t >= todayStart - DAY_MS -> "Yesterday"
        t >= todayStart - 6 * DAY_MS -> "This week"
        t >= todayStart - 29 * DAY_MS -> "This month"
        else -> "Older"
    }

    sealed interface Entry {
        data class Heading(val label: String) : Entry
        /** "New since <lastLooked> · [count]", between the rows added since and the rest. */
        data class NewLine(val count: Int) : Entry
        data class Item(val ep: TriageEp) : Entry
    }

    /**
     * New Episodes as a flat list (newest first) with date headings and the "new since you last
     * looked" line. The line is shown only when some rows are new and some aren't, and [lastLooked]
     * is known (> 0). It goes above the heading when the first older row starts a new date group.
     */
    fun inboxEntries(items: List<TriageEp>, todayStart: Long, lastLooked: Long, headings: Boolean = true): List<Entry> {
        val sorted = items.sortedByDescending { it.pubDate }
        val newCount = if (lastLooked > 0) sorted.count { it.pubDate > lastLooked } else 0
        val showLine = newCount in 1 until sorted.size
        val out = mutableListOf<Entry>()
        var group: String? = null
        sorted.forEachIndexed { i, e ->
            if (showLine && i == newCount) out += Entry.NewLine(newCount)
            val g = dateGroup(e.pubDate, todayStart)
            if (headings && g != group) {
                out += Entry.Heading(g)
                group = g
            }
            out += Entry.Item(e)
        }
        return out
    }

    // ------------------------------------------------------------------ D8: the episode sheet moves on

    /** After Queue or Archive on [current]: the episode after it in [ids] (the list as it was), else the one before. */
    fun advanceTarget(ids: List<String>, current: String): String? {
        val i = ids.indexOf(current)
        if (i < 0) return null
        return ids.getOrNull(i + 1) ?: ids.getOrNull(i - 1)
    }

    // ------------------------------------------------------------------ D9: podcast page filter chips

    enum class PageFilter(val key: String, val label: String) {
        ALL("all", "All"),
        UNPLAYED("unplayed", "Unplayed"),
        IN_PROGRESS("in_progress", "In progress"),
        DOWNLOADED("downloaded", "Downloaded"),
        BOOKMARKED("bookmarked", "Bookmarked"),
        STARRED("starred", "Starred"),
        ;

        /** "41 played hidden": what the chip leaves out. */
        fun hiddenText(n: Int): String = when (this) {
            ALL -> ""
            UNPLAYED -> "$n played hidden"
            IN_PROGRESS -> "$n not in progress hidden"
            DOWNLOADED -> "$n not downloaded hidden"
            BOOKMARKED -> "$n without bookmarks hidden"
            STARRED -> "$n not starred hidden"
        }

        fun keeps(e: TriageEp): Boolean = when (this) {
            ALL -> true
            UNPLAYED -> !e.played
            IN_PROGRESS -> !e.played && e.positionMs > 0
            DOWNLOADED -> e.downloaded
            BOOKMARKED -> e.bookmarked
            STARRED -> e.starred
        }

        companion object {
            fun of(key: String?) = entries.firstOrNull { it.key == key } ?: ALL
        }
    }

    data class Filtered(val shown: List<TriageEp>, val hidden: Int, val text: String)

    fun pageFilter(items: List<TriageEp>, filter: PageFilter): Filtered {
        val shown = items.filter(filter::keeps)
        val hidden = items.size - shown.size
        return Filtered(shown, hidden, if (hidden > 0) filter.hiddenText(hidden) else "")
    }

    // ------------------------------------------------------------------ D6: New Episodes view options

    /** "Short" in the New Episodes filters: a stated length of 30 minutes or less. */
    const val SHORT_MS = 30 * 60_000L

    /**
     * The New Episodes quick filters (all ticked ones must match). [text] always says what is
     * left out, e.g. "28 hidden by Pinned + Short", or "Nothing hidden by Pinned".
     */
    fun inboxFilter(items: List<TriageEp>, pinned: Boolean, short: Boolean, downloaded: Boolean): Filtered {
        val names = listOfNotNull("Pinned".takeIf { pinned }, "Short".takeIf { short }, "Downloaded".takeIf { downloaded })
        if (names.isEmpty()) return Filtered(items, 0, "")
        val shown = items.filter { e ->
            (!pinned || e.pinned) && (!short || e.durationMs in 1..SHORT_MS) && (!downloaded || e.downloaded)
        }
        val hidden = items.size - shown.size
        val by = names.joinToString(" + ")
        return Filtered(shown, hidden, if (hidden > 0) "$hidden hidden by $by" else "Nothing hidden by $by")
    }

    data class ShowGroup(val show: String, val showTitle: String, val episodes: List<TriageEp>) {
        val newest get() = episodes.first()
        /** "Keep newest": every episode but the newest. */
        val allButNewest get() = episodes.drop(1).map { it.id }
    }

    /** One group per show, newest episode first in each; groups by their newest episode, newest first. */
    fun groupByShow(items: List<TriageEp>): List<ShowGroup> =
        items.groupBy { it.show }
            .map { (show, eps) -> eps.sortedByDescending { it.pubDate }.let { ShowGroup(show, it.first().showTitle, it) } }
            .sortedByDescending { it.newest.pubDate }

    // ------------------------------------------------------------------ D12: "Part 2 of 3"

    private val NUMBER_WORDS = listOf("one", "two", "three", "four", "five", "six", "seven", "eight", "nine", "ten")
    private val ROMAN = listOf("i", "ii", "iii", "iv", "v", "vi", "vii", "viii", "ix", "x")
    private const val NUM = "(\\d{1,2}|one|two|three|four|five|six|seven|eight|nine|ten|iii|ii|iv|ix|viii|vii|vi|v|x|i)"
    private val PART_PATTERNS = listOf(
        Regex("\\bpart\\s*[:#.]?\\s*$NUM\\b(?:\\s*(?:of|/)\\s*$NUM\\b)?"),
        Regex("\\bpt\\.?\\s*(\\d{1,2})\\b(?:\\s*(?:of|/)\\s*(\\d{1,2})\\b)?"),
        Regex("\\((\\d{1,2})\\s*(?:/|of)\\s*(\\d{1,2})\\)"),
    )

    private fun number(s: String?): Int? {
        if (s.isNullOrEmpty()) return null
        s.toIntOrNull()?.let { return it }
        NUMBER_WORDS.indexOf(s).takeIf { it >= 0 }?.let { return it + 1 }
        ROMAN.indexOf(s).takeIf { it >= 0 }?.let { return it + 1 }
        return null
    }

    /** A part found in a title: its number, the stated total (if any) and the title without it. */
    data class Part(val n: Int, val total: Int?, val base: String)

    /** "The Fall of Rome, Part 2 of 3" → Part(2, 3, "the fall of rome"). Null when the title names no part. */
    fun parsePart(title: String): Part? {
        val lower = title.lowercase().replace('‘', '\'').replace('’', '\'')
        for (re in PART_PATTERNS) {
            val m = re.find(lower) ?: continue
            val n = number(m.groupValues[1]) ?: continue
            val total = number(m.groupValues.getOrNull(2))
            if (n < 1 || n > 20) continue
            if (total != null && (total < n || total > 20)) continue
            val rest = lower.removeRange(m.range)
            return Part(n, total, partBase(rest))
        }
        return null
    }

    /** The words left once the part is removed, without episode numbers ("ep 123", "#123"). */
    private fun partBase(rest: String): String =
        normalize(rest).split(' ').filter { it.isNotEmpty() && it.toIntOrNull() == null && it != "ep" && it != "episode" }
            .joinToString(" ")

    data class PartInfo(val n: Int, val total: Int?, val earlierUnplayed: List<String>) {
        val label get() = if (total != null) "Part $n of $total" else "Part $n"
        /** "Queue part 1 first" / "Queue parts 1–2 first"; null when nothing earlier is unplayed. */
        fun queueLabel(partNumbers: List<Int>): String? = when {
            partNumbers.isEmpty() -> null
            partNumbers.size == 1 -> "Queue part ${partNumbers[0]} first"
            else -> "Queue parts ${partNumbers.first()}–${partNumbers.last()} first"
        }
    }

    /**
     * The part [ep] is, among [siblings] (its show's episodes; it may be among them). The other parts
     * are the show's episodes whose title has the same words once the part is removed. The total is
     * the title's own ("of 3"), else the highest part found. [PartInfo.earlierUnplayed] lists the
     * unplayed earlier parts, part 1 first.
     */
    fun partInfo(ep: TriageEp, siblings: List<TriageEp>): PartInfo? {
        val me = parsePart(ep.title) ?: return null
        val same = if (me.base.length < 3) emptyList() else siblings.filter { it.id != ep.id && it.show == ep.show }
            .mapNotNull { s -> parsePart(s.title)?.takeIf { it.base == me.base }?.let { s to it } }
        val highest = (same.map { it.second.n } + me.n).max()
        val total = me.total ?: highest.takeIf { it > me.n }
        val earlier = same.filter { it.second.n < me.n && !it.first.played }
            .sortedWith(compareBy({ it.second.n }, { it.first.pubDate }))
            .distinctBy { it.second.n }
        return PartInfo(me.n, total, earlier.map { it.first.id })
    }

    /** [partInfo] for every episode of [items] that names a part, parsing each title once. */
    fun partInfos(items: List<TriageEp>): Map<String, PartInfo> {
        val parsed = items.mapNotNull { e -> parsePart(e.title)?.let { e to it } }
        val out = HashMap<String, PartInfo>()
        for (group in parsed.groupBy { it.first.show to it.second.base }.values) {
            val siblings = group.map { it.first }
            for ((e, _) in group) partInfo(e, siblings)?.let { out[e.id] = it }
        }
        return out
    }

    /** The part numbers of [ids] (as [partInfo] returned them), for the button's label. */
    fun partNumbers(ids: List<String>, siblings: List<TriageEp>): List<Int> =
        ids.mapNotNull { id -> siblings.firstOrNull { it.id == id }?.let { parsePart(it.title)?.n } }

    /**
     * "Queue part 1 first": the queue with [earlier] (in order) just before [id]. When [id] isn't
     * queued, the earlier parts and then [id] go to the end. Earlier parts already queued move.
     */
    fun queueEarlierFirst(queue: List<String>, id: String, earlier: List<String>): List<String> {
        val rest = queue.filter { it !in earlier }.toMutableList()
        val at = rest.indexOf(id)
        return if (at >= 0) {
            rest.addAll(at, earlier)
            rest
        } else rest + earlier + id
    }

    // ------------------------------------------------------------------ D11: rerun label

    private val RERUN_WORDS = Regex(
        "\\b(rebroadcast|re-broadcast|encore|rerun|re-run|from the archives?|from our archives?|from the vault)\\b|\\(repeat\\)|\\[repeat\\]",
    )

    /** The title says it's a rerun ("Rebroadcast", "Encore", "From the archive"). */
    fun rerunWords(title: String): Boolean = RERUN_WORDS.containsMatchIn(title.lowercase())

    /** The title without rerun words, normalized, for finding the original. */
    fun rerunBase(title: String): String = normalize(RERUN_WORDS.replace(title.lowercase(), " "))

    private fun bigWords(s: String) = s.split(' ').filter { it.length >= 3 }.toSet()

    data class Rerun(val byWords: Boolean, val originalId: String?)

    /**
     * Is [ep] a rerun? Label only. Signals, cheapest first: the title's words; an older episode of the
     * show with the same title (once rerun words are removed; a title three or more episodes share is a
     * recurring title, not a rerun); or one whose stated length is within 2 s (both over 10 minutes) and
     * whose title shares at least half its words. Older means released at least a day before.
     */
    fun rerun(ep: TriageEp, siblings: List<TriageEp>): Rerun? {
        val byWords = rerunWords(ep.title)
        val base = rerunBase(ep.title)
        val older = siblings.filter { it.id != ep.id && it.show == ep.show && it.pubDate <= ep.pubDate - DAY_MS }
            .sortedByDescending { it.pubDate }
        val sameTitle = if (base.length >= 8) older.filter { rerunBase(it.title) == base } else emptyList()
        // The original is the latest older one without rerun words (else an earlier rerun of it).
        val plain = sameTitle.filter { !rerunWords(it.title) }
        val recurring = plain.size >= 2 && !byWords
        var original = if (recurring) null else plain.firstOrNull() ?: sameTitle.firstOrNull()
        if (original == null && ep.durationMs > 10 * 60_000L) {
            val mine = bigWords(base)
            original = older.firstOrNull { o ->
                o.durationMs > 10 * 60_000L && kotlin.math.abs(o.durationMs - ep.durationMs) <= 2_000 && mine.isNotEmpty() &&
                    bigWords(rerunBase(o.title)).let { theirs -> theirs.isNotEmpty() && (mine intersect theirs).size * 2 >= maxOf(mine.size, theirs.size) }
            }
        }
        if (!byWords && original == null) return null
        return Rerun(byWords, original?.id)
    }

    /** D11's ready-made rule: the words a show's "Skip if the title contains" gets from "Add rerun words". */
    const val RERUN_RULE_WORDS = "rebroadcast, encore, rerun, from the archive, from the vault"

    /** [current] (comma-separated) plus any rerun words it lacks, in that order. */
    fun withRerunWords(current: String?): String {
        val have = (current ?: "").split(",").map {
            it.lowercase().replace('\u2018', '\'').replace('\u2019', '\'').replace('\u201C', '"').replace('\u201D', '"').trim()
        }.filter { it.isNotEmpty() }
        val add = RERUN_RULE_WORDS.split(",").map { it.trim() }.filter { w -> have.none { it == w } }
        return (listOfNotNull(current?.trim()?.trimEnd(',')?.takeIf { it.isNotEmpty() }) + add).joinToString(", ")
    }

    /** "You played the original on 3 March" applies when the original was really played. */
    fun playedOriginal(original: TriageEp?): Boolean = original != null && original.played && original.lastPlayedAt > 0

    // ------------------------------------------------------------------ D13: "why it's here"

    /** Really heard: marked played after being played (marking played from a list never sets lastPlayedAt). */
    fun finished(e: TriageEp) = e.played && e.lastPlayedAt > 0

    /** Let go without a listen: not played, not started, not new, not queued, and touched after release. */
    fun archivedUnplayed(e: TriageEp) =
        !e.played && e.positionMs == 0L && !e.inInbox && !e.queued && e.changedAt > e.pubDate && e.changedAt > 0

    /**
     * One quiet line under a New Episodes row, only for strong signals from the show's earlier
     * episodes (released before this one, newest first):
     *  - "You finished 9 of the last 10 from this show" (at least 5 earlier, 80% or more really finished);
     *  - "You archived the last 6 unplayed" (5 or more in a row, most recent first, decided over more than a day).
     * Null otherwise.
     */
    fun whyHere(ep: TriageEp, siblings: List<TriageEp>): String? {
        val earlier = siblings.filter { it.id != ep.id && it.show == ep.show && it.pubDate < ep.pubDate }
            .sortedByDescending { it.pubDate }
            .take(10)
        if (earlier.size >= 5) {
            val n = earlier.count(::finished)
            if (n * 10 >= earlier.size * 8) return "You finished $n of the last ${earlier.size} from this show"
        }
        // Touched all at once (subscribing uploads the recent episodes) isn't a run of decisions.
        val streak = earlier.takeWhile(::archivedUnplayed)
        if (streak.size >= 5 && streak.maxOf { it.changedAt } - streak.minOf { it.changedAt } >= DAY_MS) {
            return "You archived the last ${streak.size} unplayed"
        }
        return null
    }

    // ------------------------------------------------------------------ D14: loose ends

    /**
     * Episodes more than three-quarters heard and untouched for three days (unplayed, not queued,
     * not let go), longest untouched first.
     */
    fun looseEnds(items: List<TriageEp>, now: Long, letGo: Set<String> = emptySet()): List<TriageEp> =
        items.filter { e ->
            !e.played && !e.queued && e.durationMs > 0 && e.positionMs * 4 > e.durationMs * 3 &&
                e.lastPlayedAt in 1..(now - 3 * DAY_MS) && e.id !in letGo
        }.sortedBy { it.lastPlayedAt }

    // ------------------------------------------------------------------ D5: one-shot queue sorts

    enum class QueueSort(val key: String, val label: String) {
        OLDEST("oldest", "Oldest first"),
        NEWEST("newest", "Newest first"),
        SHORTEST("shortest", "Shortest first"),
        TIME_LEFT("time_left", "Least time left first"),
        BY_SHOW("by_show", "By show"),
        INTERLEAVE("interleave", "Interleave shows"),
        ;

        companion object {
            fun of(key: String?) = entries.firstOrNull { it.key == key }
        }
    }

    private fun left(e: TriageEp) = if (e.durationMs > 0) maxOf(0, e.durationMs - e.positionMs) else Long.MAX_VALUE

    /**
     * The queue in a new order, once. The top [keepTop] stay where they are. Ties keep the current
     * order. Unknown lengths go last. "Interleave shows" keeps each show's own order and never plays
     * the same show twice in a row while another show still has episodes waiting (it takes the show
     * with the most left, earliest in the queue on a tie).
     */
    fun sortQueue(queue: List<TriageEp>, sort: QueueSort, keepTop: Int = 0): List<String> {
        val k = keepTop.coerceIn(0, queue.size)
        val fixed = queue.take(k)
        val rest = queue.drop(k)
        val sorted = when (sort) {
            QueueSort.OLDEST -> rest.sortedBy { it.pubDate }
            QueueSort.NEWEST -> rest.sortedByDescending { it.pubDate }
            QueueSort.SHORTEST -> rest.sortedWith(compareBy<TriageEp> { it.durationMs <= 0 }.thenBy { it.durationMs })
            QueueSort.TIME_LEFT -> rest.sortedBy(::left)
            QueueSort.BY_SHOW -> rest.sortedWith(compareBy<TriageEp> { it.showTitle.lowercase() }.thenBy { it.show }.thenBy { it.pubDate })
            QueueSort.INTERLEAVE -> interleave(rest, fixed.lastOrNull()?.show)
        }
        return (fixed + sorted).map { it.id }
    }

    private fun interleave(items: List<TriageEp>, before: String?): List<TriageEp> {
        val order = items.map { it.show }.distinct()
        val queues = order.associateWith { s -> ArrayDeque(items.filter { it.show == s }) }
        val out = mutableListOf<TriageEp>()
        var last = before
        while (out.size < items.size) {
            val candidates = order.filter { queues.getValue(it).isNotEmpty() }
            val pick = candidates.filter { it != last }.maxByOrNull { queues.getValue(it).size } ?: candidates.first()
            out += queues.getValue(pick).removeFirst()
            last = pick
        }
        return out
    }
}
