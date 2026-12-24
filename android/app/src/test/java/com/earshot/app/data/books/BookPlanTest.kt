package com.earshot.app.data.books

import com.earshot.app.data.transcript.Segment
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

/** Audiobooks B4: chapters, cost, pieces, and what counts as heard. */
class BookPlanTest {
    private val min = 60_000L
    private val hour = 60 * min

    @Test fun chaptersRunToTheNextOneAndTheLastToTheEnd() {
        val c = BookPlan.chapters("b", "Scythe", 3 * hour, listOf(hour to "Two", 5_000L to "One", 2 * hour to ""), null)
        assertEquals(listOf("One", "Two", "Chapter 3"), c.map { it.title })
        assertEquals(listOf(0L, hour, 2 * hour), c.map { it.startMs })
        assertEquals(listOf(hour, 2 * hour, 3 * hour), c.map { it.endMs })
    }

    @Test fun aFileWithoutChaptersIsOneOrHalfHours() {
        assertEquals(listOf(BookChapter("b", "Track 1", 0, 40 * min)), BookPlan.chapters("b", "Track 1", 40 * min, emptyList(), "Track 1"))
        val long = BookPlan.chapters("b", "Book", 100 * min, emptyList(), null)
        assertEquals(listOf("0:00 to 0:30", "0:30 to 1:00", "1:00 to 1:40"), long.map { it.title })
        assertEquals(100 * min, long.last().endMs)
        assertEquals(emptyList<BookChapter>(), BookPlan.chapters("b", "Unknown length", 0, emptyList(), null))
    }

    @Test fun onlyWhatIsMissingIsTranscribed() {
        val done = listOf(Stretch(10 * min, 20 * min), Stretch(0, 5 * min))
        assertEquals(listOf(Stretch(5 * min, 10 * min), Stretch(20 * min, 30 * min)), BookPlan.missing(done, 0, 30 * min))
        assertEquals(emptyList<Stretch>(), BookPlan.missing(done, 11 * min, 20 * min + 2_000))
        assertEquals(listOf(Stretch(0, min)), BookPlan.missing(emptyList(), 0, min))
        assertEquals(emptyList<Stretch>(), BookPlan.missing(listOf(Stretch(0, hour)), 10 * min, 20 * min))
    }

    @Test fun pricesAreRoundedUp() {
        assertEquals("about 26 cents", BookPlan.price(hour, false))
        assertEquals("about 34 cents", BookPlan.price(hour, true))
        assertEquals("about $3.87", BookPlan.price(15 * hour, false))
        assertEquals("about 1 cent", BookPlan.price(20_000, false))
    }

    @Test fun aLineCutOffAtTheEndOfAPieceIsLeftForTheNext() {
        val lines = listOf(Segment(0, 590_000, "a"), Segment(591_000, 599_800, "and then she"))
        assertEquals(590_900L, BookPlan.nextStart(lines, 0, 600_000))
        // It ended well before the cut: nothing was cut off.
        assertEquals(599_000L, BookPlan.nextStart(lines.take(1), 0, 600_000))
        // No speech, or one line filling a very short piece: always moves on.
        assertEquals(600_000L, BookPlan.nextStart(emptyList(), 0, 600_000))
        assertEquals(20_000L, BookPlan.nextStart(listOf(Segment(0, 20_000, "x")), 0, 20_000))
    }

    @Test fun onlyTheNewestHeardLinesFitAndTimesRunThroughTheBook() {
        val one = BookPlan.HeardPart("p1", 0, listOf(Segment(0, 1_000, "a".repeat(86)), Segment(2_000, 3_000, "b".repeat(86))))
        val two = BookPlan.HeardPart("p2", hour, BookPlan.heardUntil(listOf(Segment(5_000, 6_000, "c".repeat(86)), Segment(9_000, 9_500, "later")), 8_000))
        assertEquals(listOf(0L, 2_000L, hour + 5_000), BookPlan.heardLines(listOf(one, two), 300).map { it.startMs })
        assertEquals(listOf(2_000L, hour + 5_000), BookPlan.heardLines(listOf(one, two), 299).map { it.startMs })
        val parts = listOf("p1" to 0L, "p2" to hour)
        assertEquals("p2" to 5_000L, BookPlan.placeOf(parts, hour + 5_000))
        assertEquals("p1" to 2_000L, BookPlan.placeOf(parts, 2_000))
        assertNull(BookPlan.placeOf(emptyList(), 0))
    }

    private fun bytes(vararg v: Int) = ByteArray(v.size) { v[it].toByte() }

    @Test fun aacHeadersMatchWhatFfmpegWrites() {
        // 44.1 kHz stereo AAC: the header ffmpeg put on a frame of 140 bytes, header included.
        assertArrayEquals(bytes(0xFF, 0xF1, 0x50, 0x80, 0x11, 0x9F, 0xFC), BookAudio.Adts.of(bytes(0x12, 0x10))!!.header(133))
        // HE-AAC, 22.05 kHz mono inside 44.1 kHz: written as the plain AAC inside it.
        assertArrayEquals(bytes(0xFF, 0xF1, 0x5C, 0x40), BookAudio.Adts.of(bytes(0x2B, 0x8A, 0x08))!!.header(133).copyOf(4))
    }

    @Test fun otherKindsOfAacAreDecodedInstead() {
        assertNull(BookAudio.Adts.of(bytes(0xF9, 0x48))) // xHE-AAC (type 42)
        assertNull(BookAudio.Adts.of(ByteArray(0)))
    }
}
