package com.earshot.app.playback

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class CarRowsTest {
    private val min = 60_000L

    @Test fun lengths() {
        assertEquals("42 min", CarRows.length(42 * min))
        assertEquals("42 min", CarRows.length(41 * min + 10_000)) // rounded up
        assertEquals("1 min", CarRows.length(20_000))
        assertEquals("1 min", CarRows.length(0))
        assertEquals("1 h", CarRows.length(60 * min))
        assertEquals("1 h 5 min", CarRows.length(65 * min))
        assertEquals("2 h 30 min", CarRows.length(150 * min))
    }

    @Test fun rowSubtitles() {
        assertEquals("The Daily · 42 min left", CarRows.rowSubtitle("The Daily", 60 * min, 18 * min, false))
        assertEquals("Hard Fork · 1 h 12 min", CarRows.rowSubtitle("Hard Fork", 72 * min, 0, false))
        assertEquals("Radiolab · Played", CarRows.rowSubtitle("Radiolab", 50 * min, 50 * min, true))
        assertEquals("99% Invisible", CarRows.rowSubtitle("99% Invisible", 0, 0, false))
        assertEquals("The Daily · 1 min left", CarRows.rowSubtitle("The Daily", 25 * min, 25 * min, false))
    }

    @Test fun remaining() {
        assertEquals(42 * min, CarRows.remainingMs(60 * min, 18 * min, false))
        assertEquals(0L, CarRows.remainingMs(60 * min, 18 * min, true))
        assertEquals(0L, CarRows.remainingMs(0, 0, false))
        assertEquals(0L, CarRows.remainingMs(10 * min, 12 * min, false))
        assertEquals(10 * min, CarRows.remainingMs(10 * min, -5, false))
    }

    @Test fun hoursAtSpeed() {
        assertEquals("7 h 40", CarRows.hours(460 * min))
        assertEquals("7 h 05", CarRows.hours(425 * min))
        assertEquals("2 h", CarRows.hours(120 * min))
        assertEquals("45 min", CarRows.hours(45 * min))
        assertEquals(460 * min, CarRows.atSpeedMs(690 * min, 1.5f))
        assertEquals(10 * min, CarRows.atSpeedMs(10 * min, 0f))
        assertEquals("1.5×", CarRows.speedText(1.5f))
        assertEquals("1.25×", CarRows.speedText(1.25f))
        assertEquals("2×", CarRows.speedText(2f))
    }

    @Test fun queueTitles() {
        // 11 h 30 of episodes at 1.5x is 7 h 40.
        assertEquals("Queue · 12 · 7 h 40 at 1.5×", CarRows.queueTitle(12, 690 * min, 1.5f))
        assertEquals("Queue · 3 · 45 min", CarRows.queueTitle(3, 45 * min, 1f))
        assertEquals("Queue", CarRows.queueTitle(0, 0, 1.5f))
        assertEquals("Queue · 2", CarRows.queueTitle(2, 0, 1.5f))
    }

    @Test fun firstRowsFirst() {
        val utility = listOf("speed", "chapters", "morefrom", "continue")
        val episodes = (1..10).map { "ep$it" }
        // No limit, or everything fits: unchanged.
        assertEquals(utility + episodes, CarRows.firstRowsFirst(utility, episodes, null))
        assertEquals(utility + episodes, CarRows.firstRowsFirst(utility, episodes, -1))
        assertEquals(utility + episodes.take(2), CarRows.firstRowsFirst(utility, episodes.take(2), 6))
        // Six rows while driving: two utility rows, then four episodes in view; nothing removed.
        val six = CarRows.firstRowsFirst(utility, episodes, 6)
        assertEquals(listOf("speed", "chapters", "ep1", "ep2", "ep3", "ep4"), six.take(6))
        assertEquals((utility + episodes).sorted(), six.sorted())
        // Tiny limit: the speed row still leads.
        assertEquals(listOf("speed", "ep1"), CarRows.firstRowsFirst(utility, episodes, 2).take(2))
    }

    @Test fun limitText() {
        assertEquals("not sent", CarRows.limitText(null))
        assertEquals("unlimited", CarRows.limitText(-1))
        assertEquals("12", CarRows.limitText(12))
    }

    @Test fun progressSteps() {
        assertEquals(0, CarRows.progressStep(0, 60 * min))
        assertEquals(0, CarRows.progressStep(5 * min, 0))
        assertEquals(1, CarRows.progressStep(5_000, 60 * min)) // first play: the bar appears
        assertEquals(1, CarRows.progressStep(2 * min, 60 * min))
        assertEquals(2, CarRows.progressStep(3 * min, 60 * min)) // moves every 5%
        assertEquals(21, CarRows.progressStep(80 * min, 60 * min))
    }

    @Test fun accents() {
        val amber = 0xFFB300
        val navy = 0x10204A
        val white = 0xFFFFFF
        val darkSurface = 0x202124
        for (c in listOf(amber, navy, white, 0x000000, 0x808080)) {
            val onDark = CarRows.accentOnDark(c)
            val onLight = CarRows.accentOnLight(c)
            assertEquals(0xFF000000L, onDark and 0xFF000000L)
            assertEquals(0xFF000000L, onLight and 0xFF000000L)
            assertTrue(CarRows.contrast((onDark and 0xFFFFFF).toInt(), darkSurface) >= 4.5)
            assertTrue(CarRows.contrast((onLight and 0xFFFFFF).toInt(), white) >= 4.5)
        }
        // Already readable on dark: kept as it is.
        assertEquals(0xFFFFB300L, CarRows.accentOnDark(amber))
    }

    @Test fun average() {
        assertEquals(0xFF0000, CarRows.averageRgb(IntArray(4) { 0xFFFF0000.toInt() }))
        assertEquals(0x808080, CarRows.averageRgb(IntArray(0)))
    }
}
