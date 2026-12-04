package com.earshot.app.data.books

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** Audiobooks phase 1: how a folder of files becomes a book, and what plays next. */
class BooksTest {
    @Test fun partsAreInListeningOrderWithNumbersComparedAsNumbers() {
        val files = listOf("Chapter 10.mp3", "Chapter 2.mp3", "chapter 1.mp3", "Chapter 02b.mp3")
        assertEquals(listOf("chapter 1.mp3", "Chapter 2.mp3", "Chapter 02b.mp3", "Chapter 10.mp3"), Books.order(files))
    }

    @Test fun discFoldersComeInOrderBeforeTheirTracks() {
        val files = listOf("Disc 10/01.mp3", "Disc 2/02.mp3", "Disc 2/01.mp3", "Disc 1/12.mp3")
        assertEquals(listOf("Disc 1/12.mp3", "Disc 2/01.mp3", "Disc 2/02.mp3", "Disc 10/01.mp3"), Books.order(files))
    }

    @Test fun leadingZerosDontChangeTheOrder() {
        assertEquals(listOf("001.mp3", "2.mp3", "0010.mp3"), Books.order(listOf("0010.mp3", "2.mp3", "001.mp3")))
    }

    @Test fun samePartIdForTheSameFileEveryScan() {
        val a = Books.partId("content://x/tree/primary%3AAudiobooks/document/primary%3AAudiobooks%2FDune%2F01.mp3")
        val b = Books.partId("content://x/tree/primary%3AAudiobooks/document/primary%3AAudiobooks%2FDune%2F01.mp3")
        val c = Books.partId("content://x/tree/primary%3AAudiobooks/document/primary%3AAudiobooks%2FDune%2F02.mp3")
        assertEquals(a, b)
        assertNotEquals(a, c)
        assertTrue(Books.isBook(a))
        assertFalse(Books.isBook("article-123"))
        assertFalse(Books.isBook(null))
    }

    @Test fun bookFeedsAreLocal() {
        val feed = Books.feedUrl("content://x/document/1")
        assertTrue(Books.isBookFeed(feed))
        assertTrue(com.earshot.app.data.articles.Articles.isLocalFeed(feed))
        assertFalse(Books.isBookFeed("https://feeds.example.com/show.xml"))
    }

    @Test fun audioFilesAndNotOthers() {
        assertTrue(Books.isAudio("Dune.m4b"))
        assertTrue(Books.isAudio("01 Opening.MP3"))
        assertTrue(Books.isAudio("track", "audio/mpeg"))
        assertFalse(Books.isAudio("cover.jpg"))
        assertFalse(Books.isAudio("notes.txt", "text/plain"))
        assertFalse(Books.isAudio(".01.mp3")) // hidden files (macOS leaves "._" copies)
    }

    @Test fun coverPicksCoverJpgFirst() {
        assertEquals("Cover.JPG", Books.pickCover(listOf("01.mp3", "back.jpg", "Cover.JPG", "folder.png")))
        assertEquals("folder.png", Books.pickCover(listOf("01.mp3", "back.jpg", "folder.png")))
        assertEquals("back.jpg", Books.pickCover(listOf("01.mp3", "back.jpg")))
        assertNull(Books.pickCover(listOf("01.mp3")))
    }

    @Test fun titlesFromNames() {
        assertEquals("Dune (Unabridged)", Books.titleFromName("Dune (Unabridged).m4b"))
        assertEquals("Project Hail Mary", Books.titleFromName("Project_Hail_Mary"))
        assertEquals("01 Opening", Books.partTitle("01_Opening.mp3"))
    }

    @Test fun nextPartSkipsFinishedOnesAndStopsAtTheEnd() {
        val parts = listOf("a", "b", "c", "d")
        assertEquals("b", Books.nextPart(parts, setOf("a"), "a"))
        assertEquals("d", Books.nextPart(parts, setOf("a", "c"), "b"))
        assertNull(Books.nextPart(parts, setOf("a", "b", "c", "d"), "d"))
        assertNull(Books.nextPart(parts, emptySet(), "not-in-book"))
    }

    @Test fun currentPartIsTheFirstUnfinished() {
        val parts = listOf("a", "b", "c")
        assertEquals("a", Books.currentPart(parts, emptySet()))
        assertEquals("b", Books.currentPart(parts, setOf("a")))
        assertEquals("a", Books.currentPart(parts, setOf("a", "b", "c"))) // finished: start again
        assertNull(Books.currentPart(emptyList(), emptySet()))
    }
}
