package com.earshot.app.playback

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** Row 28 (A4, second step): in the car, a failing episode gives way to the next downloaded one. */
class CarMoveOnTest {
    @Test fun nextDownloadedAfterTheFailingOne() {
        val q = listOf("a" to true, "b" to false, "c" to false, "d" to true, "e" to true)
        assertEquals("d", PlaybackErrors.nextDownloaded(q, "b"))
    }

    @Test fun wrapsToOneBeforeWhenNoneAfter() {
        val q = listOf("a" to true, "b" to false, "c" to false)
        assertEquals("a", PlaybackErrors.nextDownloaded(q, "c"))
    }

    @Test fun neverTheFailingOneItself() {
        assertNull(PlaybackErrors.nextDownloaded(listOf("a" to true), "a"))
        assertNull(PlaybackErrors.nextDownloaded(listOf("a" to false, "b" to false), "a"))
    }

    @Test fun failingOneNotInTheQueue() {
        assertEquals("b", PlaybackErrors.nextDownloaded(listOf("a" to false, "b" to true), "x"))
    }

    @Test fun messageNamesTheEpisode() {
        assertTrue(PlaybackErrors.movedOnMessage("Hard Fork: AI week").contains("Hard Fork: AI week"))
    }
}
