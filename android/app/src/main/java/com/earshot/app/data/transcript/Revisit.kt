package com.earshot.app.data.transcript

/**
 * Revisit: a few older bookmarks brought back each week. The same ones all week, others the next. Pure logic,
 * unit-tested.
 */
object Revisit {
    const val COUNT = 3

    /** Younger bookmarks are still fresh: they aren't offered. */
    const val MIN_AGE_DAYS = 30

    private const val DAY_MS = 24L * 60 * 60 * 1000

    /** The week (Monday to Sunday) [localDay] is in; [localDay] counts days from 1970-01-01, a Thursday. */
    fun week(localDay: Long): Long = Math.floorDiv(localDay + 3, 7L)

    fun <T> pick(bookmarks: List<T>, now: Long, week: Long, id: (T) -> String, createdAt: (T) -> Long): List<T> =
        bookmarks.filter { createdAt(it) <= now - MIN_AGE_DAYS * DAY_MS }
            .sortedWith(compareBy({ "$week:${id(it)}".hashCode() * SPREAD }, { id(it) }))
            .take(COUNT)

    /** Neighbouring ids have neighbouring hashes: this scatters them. */
    private const val SPREAD = -1640531527
}
