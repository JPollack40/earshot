package com.earshot.app.data.books

import com.earshot.app.data.db.Bookmark
import com.earshot.app.data.transcript.MarkdownExport
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.nio.ByteBuffer
import java.nio.ByteOrder

/** The parts of cutting an audiobook clip that don't need the phone's decoder. */
class ClipAudioTest {
    @Test fun keepsOnlyTheStretchAsked() {
        // 1000 frames at 1000 Hz = one second, starting at 10 s.
        assertEquals(0 until 1000, ClipAudio.window(10_000_000, 1000, 1000, 5_000_000, 40_000_000))
        assertEquals(250 until 1000, ClipAudio.window(10_000_000, 1000, 1000, 10_250_000, 40_000_000))
        assertEquals(0 until 750, ClipAudio.window(10_000_000, 1000, 1000, 5_000_000, 10_750_000))
        assertTrue(ClipAudio.window(10_000_000, 1000, 1000, 12_000_000, 40_000_000).isEmpty())
        assertTrue(ClipAudio.window(10_000_000, 1000, 1000, 5_000_000, 9_000_000).isEmpty())
    }

    @Test fun mixesChannelsIntoOne() {
        val stereo = ByteBuffer.allocate(8).order(ByteOrder.nativeOrder())
        for (s in shortArrayOf(100, 300, -200, -400)) stereo.putShort(s)
        stereo.flip()
        assertArrayEquals(shortArrayOf(200, -300), ClipAudio.toMono(stereo, 2, float = false))

        val float = ByteBuffer.allocate(8).order(ByteOrder.nativeOrder())
        float.putFloat(1f).putFloat(-2f) // beyond full scale: clipped, not wrapped round
        float.flip()
        assertArrayEquals(shortArrayOf(Short.MAX_VALUE, Short.MIN_VALUE), ClipAudio.toMono(float, 1, float = true))
    }

    @Test fun lowersTheRateWithoutChangingTheLength() {
        val second = ShortArray(44_100) { 1000 }
        val out = ClipAudio.resample(second, 44_100, 16_000)
        assertEquals(16_000, out.size)
        assertTrue(out.all { it == 1000.toShort() })
        assertArrayEquals(shortArrayOf(2, 6), ClipAudio.resample(shortArrayOf(1, 3, 5, 7), 32_000, 16_000))
        assertEquals(4, ClipAudio.resample(shortArrayOf(1, 3, 5, 7), 8_000, 8_000).size)
    }

    @Test fun writesAWavFile() {
        val wav = ClipAudio.wavFile(shortArrayOf(1, -2), 16_000)
        val b = ByteBuffer.wrap(wav).order(ByteOrder.LITTLE_ENDIAN)
        assertEquals(48, wav.size)
        assertEquals("RIFF", String(wav, 0, 4))
        assertEquals("WAVEfmt ", String(wav, 8, 8))
        assertEquals(40, b.getInt(4))
        assertEquals(16_000, b.getInt(24))
        assertEquals(4, b.getInt(40))
        assertEquals(1.toShort(), b.getShort(44))
        assertEquals((-2).toShort(), b.getShort(46))
    }

    @Test fun exportsQuoteTheBookmarksOwnWords() {
        val info = MarkdownExport.EpisodeInfo("book-1", "Scythe", "Scythe", null)
        val b = Bookmark(
            id = "b1", episodeId = "book-1", positionMs = 45_000, startMs = 30_000, endMs = 60_000,
            title = "The first gleaning", quote = "We must, by law, keep a record.", createdAt = 1,
        )
        val md = MarkdownExport.episodeBookmarks(info, listOf(b), null)
        assertTrue(md.contains("### 0:45 · The first gleaning\n\n> We must, by law, keep a record."))
        assertTrue(MarkdownExport.episodeBookmarks(info, listOf(b.copy(quote = "")), null).contains("_No transcript for this moment yet._"))
    }
}
