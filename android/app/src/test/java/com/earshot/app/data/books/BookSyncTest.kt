package com.earshot.app.data.books

import com.earshot.app.data.articles.Articles
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNull
import org.junit.Test

class BookSyncTest {
    @Test
    fun theSameFileHasTheSameKeyOnEveryPhone() {
        val key = Books.syncKey("Scythe_ep7.m4b", 603_000_000)
        assertEquals(key, Books.syncKey(" scythe_EP7.m4b ", 603_000_000))
        assertNotEquals(key, Books.syncKey("Scythe_ep7.m4b", 603_000_001))
        assertNull(Books.syncKey("01.mp3", 0)) // too many books have an 01.mp3
        assertNull(Books.syncKey("01.mp3", -1))
    }

    @Test
    fun aServerIdIsNotAFileOnThisPhone() {
        val id = Books.remoteId("abc")
        assertEquals("abc", Books.keyOfRemote(id))
        assertNull(Books.keyOfRemote(Books.partId("content://x")))
        assertFalse(Books.isBook(id))
        assertFalse(Articles.isLocalEpisode(id))
    }

    @Test
    fun theNewestPlaceWinsAndBlanksAreNeverSent() {
        assertEquals(BookSync.Move.UPLOAD, BookSync.decide(100, null))
        assertEquals(BookSync.Move.UPLOAD, BookSync.decide(100, 50))
        assertEquals(BookSync.Move.APPLY, BookSync.decide(100, 200))
        assertEquals(BookSync.Move.APPLY, BookSync.decide(0, 200)) // just added on a new phone
        assertEquals(BookSync.Move.NONE, BookSync.decide(0, null))
        assertEquals(BookSync.Move.NONE, BookSync.decide(100, 100))
    }
}
