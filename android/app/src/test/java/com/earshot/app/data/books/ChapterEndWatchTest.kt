package com.earshot.app.data.books

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** Audiobooks phase 1: noticing that playback ran on into the next chapter of a file. */
class ChapterEndWatchTest {
    private val starts = listOf(0L, 60_000L, 120_000L)
    private val step = 4_000L

    @Test fun crossingAChapterEndWhilePlayingCountsOnce() {
        val w = ChapterEndWatch()
        assertFalse(w.crossed("book-1", starts, 55_000, step))
        assertFalse(w.crossed("book-1", starts, 58_000, step))
        assertTrue(w.crossed("book-1", starts, 60_400, step))
        assertFalse(w.crossed("book-1", starts, 61_000, step))
        assertEquals(60_000L, w.lastStop(starts, 60_400))
    }

    @Test fun aSeekIntoTheNextChapterIsNotAnEnd() {
        val w = ChapterEndWatch()
        assertFalse(w.crossed("book-1", starts, 10_000, step))
        assertFalse(w.crossed("book-1", starts, 90_000, step)) // jumped forward
        assertFalse(w.crossed("book-1", starts, 91_000, step))
        assertFalse(w.crossed("book-1", starts, 117_000, step)) // another jump, still in that chapter
        assertFalse(w.crossed("book-1", starts, 119_000, step))
        assertTrue(w.crossed("book-1", starts, 120_200, step)) // then played to the next end
    }

    @Test fun skippingBackIsNotAnEnd() {
        val w = ChapterEndWatch()
        assertFalse(w.crossed("book-1", starts, 70_000, step))
        assertFalse(w.crossed("book-1", starts, 40_000, step))
        assertFalse(w.crossed("book-1", starts, 57_000, step)) // a jump forward, still in chapter 1
        assertFalse(w.crossed("book-1", starts, 59_000, step))
        assertTrue(w.crossed("book-1", starts, 60_100, step))
    }

    @Test fun anotherEpisodeStartsAfresh() {
        val w = ChapterEndWatch()
        assertFalse(w.crossed("book-1", starts, 59_000, step))
        assertFalse(w.crossed("book-2", starts, 60_500, step))
    }

    @Test fun lastChapterAndNoChaptersNeverEnd() {
        val w = ChapterEndWatch()
        assertFalse(w.crossed("book-1", starts, 125_000, step))
        assertFalse(w.crossed("book-1", starts, 128_000, step))
        assertFalse(w.crossed("book-1", listOf(0L), 1_000, step))
        assertNull(ChapterEndWatch.nextStart(starts, 125_000))
        assertEquals(60_000L, ChapterEndWatch.nextStart(starts, 10_000))
    }
}
