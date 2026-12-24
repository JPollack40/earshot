package com.earshot.app.data.sync

/**
 * Row 27 (A11): where each sync pull starts, so a row committed late is still picked up.
 *
 * Every accepted write gets a number (rev) from one Postgres sequence, and a pull asks for "rev above the last
 * one I trust". Sequence numbers are handed out when a row is written, not when its transaction commits, so a
 * slow transaction (the server's 15-minute new-episodes job, a big batch from the web) can make rev 100 visible
 * after a pull has already seen rev 101. A plain "highest rev seen" cursor then skips 100 for good.
 *
 * So a rev is trusted only once a pull that started at least [OVERLAP_MS] after it was seen has finished; until
 * then each pull asks again from the trusted point ([floor]). Rows arrive twice in that window, which is harmless
 * because every apply keeps the newer change (changed_at) and ignores an equal or older one. A pull never goes
 * back more than [OVERLAP_MAX_REVS] below the highest rev seen, so a first sync isn't fetched again in full.
 * Same rules as the web player's syncCursor.ts, checked by shared/test-vectors/pullCursor.json.
 *
 * Pure Kotlin (no Android), so it is unit tested.
 */
data class PullCursor(
    /** Every row with a rev at or below this has been seen. */
    val floor: Long = 0,
    /** The highest rev seen. */
    val top: Long = 0,
    /** (time a pull started in ms, highest rev it had seen): revs not trusted yet, oldest first. */
    val checkpoints: List<Pair<Long, Long>> = emptyList(),
) {
    /** Ask for rows with a rev above this. */
    fun pullFrom(): Long = maxOf(floor, top - OVERLAP_MAX_REVS)

    /**
     * Records a pull that started at [startedAt] and has seen up to rev [highest] (0 when it saw nothing). Call
     * after each page with complete = false and once at the end with complete = true: only a finished pull makes
     * older checkpoints trusted, because only then has it fetched everything they cover.
     */
    fun afterPull(startedAt: Long, highest: Long, complete: Boolean): PullCursor {
        var newFloor = floor
        val list = ArrayList<Pair<Long, Long>>(checkpoints.size + 1)
        for (cp in checkpoints) {
            if (complete && cp.first <= startedAt - OVERLAP_MS) newFloor = maxOf(newFloor, cp.second) else list += cp
        }
        if (highest > newFloor) {
            val last = list.lastOrNull()
            when {
                last != null && last.first == startedAt -> list[list.lastIndex] = startedAt to maxOf(last.second, highest)
                last == null || highest > last.second -> list += startedAt to highest
            }
        }
        while (list.size > MAX_CHECKPOINTS) list.removeAt(0)
        return PullCursor(newFloor, maxOf(top, highest, newFloor), list)
    }

    /** For SharedPreferences: "at:rev,at:rev". */
    fun encodeCheckpoints(): String = checkpoints.joinToString(",") { "${it.first}:${it.second}" }

    companion object {
        /** A transaction that commits later than this after its rows were numbered can still be missed. */
        const val OVERLAP_MS = 3 * 60_000L
        /** A pull never asks again for more than this many numbers below the highest seen (the sequence is shared by everyone). */
        const val OVERLAP_MAX_REVS = 1000L
        /** Oldest checkpoints are dropped past this many (that only delays trusting a rev, never trusts one early). */
        const val MAX_CHECKPOINTS = 50

        fun decodeCheckpoints(s: String?): List<Pair<Long, Long>> =
            s.orEmpty().split(",").mapNotNull { part ->
                val i = part.indexOf(':')
                if (i <= 0) return@mapNotNull null
                val at = part.substring(0, i).toLongOrNull() ?: return@mapNotNull null
                val rev = part.substring(i + 1).toLongOrNull() ?: return@mapNotNull null
                at to rev
            }
    }
}
