package com.earshot.app.data.books

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class LibriVoxTest {
    private val answer = """{"books":[
        {"id":"253","title":"Pride and Prejudice","language":"English","num_sections":"37","url_rss":"https://librivox.org/rss/253",
         "totaltimesecs":47204,"authors":[{"id":"155","first_name":"Jane","last_name":"Austen"}],
         "coverart_jpg":"https://archive.org/a.jpg","coverart_thumbnail":"https://archive.org/a_thumb.jpg"},
        {"id":"9","title":"Still being read","url_rss":"","authors":[]}
    ]}"""

    @Test
    fun readsABookAndLeavesOutOnesWithoutAFeed() {
        val b = LibriVox.parse(answer).single()
        assertEquals("Pride and Prejudice", b.title)
        assertEquals("Jane Austen", b.author)
        assertEquals("https://librivox.org/rss/253", b.feedUrl)
        assertEquals("https://archive.org/a_thumb.jpg", b.coverUrl)
        assertEquals(37, b.sections)
        assertEquals(47_204_000L, b.totalMs)
        assertTrue(LibriVox.parse("""{"error":"Audiobooks could not be found"}""").isEmpty())
    }

    @Test
    fun authorMatchesNeedEveryWordAndComeAfterTitles() {
        val austen = LibriVox.parse(answer).single()
        val other = austen.copy(id = "1", title = "Another", author = "Cecil Austen")
        assertEquals(listOf(austen), LibriVox.merge("Jane Austen", emptyList(), listOf(other, austen)))
        assertEquals(listOf(other, austen), LibriVox.merge("austen", listOf(other), listOf(austen, other)))
    }
}
