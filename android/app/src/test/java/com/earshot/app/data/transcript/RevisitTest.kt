package com.earshot.app.data.transcript

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.time.LocalDate

class RevisitTest {
    private val day = 24L * 60 * 60 * 1000
    private val now = 1_000 * day

    /** Bookmark "b<n>" is n days old. */
    private val all = (0..60).map { "b$it" to now - it * day }

    private fun pick(week: Long, from: List<Pair<String, Long>> = all) = Revisit.pick(from, now, week, { it.first }, { it.second }).map { it.first }

    @Test fun threeOldOnesTheSameAllWeek() {
        assertEquals(Revisit.COUNT, pick(5).distinct().size)
        assertEquals(pick(5), pick(5, all.shuffled()))
        assertTrue(pick(5).all { it.drop(1).toInt() >= Revisit.MIN_AGE_DAYS })
    }

    @Test fun otherWeeksBringOthers() = assertTrue((1L..10L).flatMap { pick(it) }.distinct().size > 10)

    @Test fun nothingOldEnough() = assertTrue(pick(5, all.take(30)).isEmpty())

    @Test fun weeksStartOnMonday() {
        val sunday = LocalDate.of(2026, 12, 27).toEpochDay()
        assertEquals(Revisit.week(sunday) + 1, Revisit.week(sunday + 1))
        assertEquals(Revisit.week(sunday), Revisit.week(sunday - 6))
    }
}
