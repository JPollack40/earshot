package com.earshot.app.playback

import androidx.media3.common.C
import androidx.media3.common.audio.AudioProcessor.AudioFormat
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.nio.ByteBuffer
import java.nio.ByteOrder

/** Row 28 (B10): a 40 ms fade-in after a jump, and none after a continuous reconfigure. */
class FadeInProcessorTest {
    private val rate = 48_000

    private fun processor() = FadeInProcessor().apply {
        configure(AudioFormat(rate, 1, C.ENCODING_PCM_16BIT))
    }

    /** Feeds [frames] frames of a constant level and returns the output samples. */
    private fun feed(p: FadeInProcessor, frames: Int, level: Short = 10_000): ShortArray {
        val input = ByteBuffer.allocateDirect(frames * 2).order(ByteOrder.nativeOrder())
        repeat(frames) { input.putShort(level) }
        input.flip()
        p.queueInput(input)
        val o = p.output.order(ByteOrder.nativeOrder())
        return ShortArray(o.remaining() / 2) { o.getShort() }
    }

    @Test fun jumpFadesInOver40ms() {
        val p = processor()
        p.flush() // a seek: nothing drained before it
        val out = feed(p, rate / 10) // 100 ms
        val fadeFrames = rate * FadeInProcessor.FADE_MS / 1000
        assertEquals(0, out[0].toInt())
        assertTrue(out[fadeFrames / 2] in 4_000..6_000)
        assertTrue(out[fadeFrames - 1] < 10_000)
        assertEquals(10_000, out[fadeFrames].toInt())
        assertEquals(10_000, out.last().toInt())
    }

    @Test fun rampIsMonotonic() {
        val p = processor()
        p.flush()
        val out = feed(p, rate / 10)
        for (i in 1 until out.size) assertTrue(out[i] >= out[i - 1])
    }

    @Test fun drainedThenFlushedDoesNotFade() {
        val p = processor()
        p.flush()
        feed(p, rate / 10) // past the first fade
        p.queueEndOfStream() // a speed change drains first...
        p.flush() // ...then flushes
        val out = feed(p, 100)
        assertTrue(out.all { it.toInt() == 10_000 })
    }

    @Test fun nextJumpAfterADrainFadesAgain() {
        val p = processor()
        p.flush()
        p.queueEndOfStream()
        p.flush()
        p.flush() // a seek
        assertEquals(0, feed(p, 10)[0].toInt())
    }

    @Test fun offNeverFades() {
        val p = processor().apply { enabled = false }
        p.flush()
        assertTrue(feed(p, 100).all { it.toInt() == 10_000 })
    }

    @Test fun ruleGain() {
        assertEquals(0f, FadeRule.gain(0, 100), 0f)
        assertEquals(0.5f, FadeRule.gain(50, 100), 0f)
        assertEquals(1f, FadeRule.gain(100, 100), 0f)
        assertEquals(1f, FadeRule.gain(0, 0), 0f)
        assertTrue(FadeRule.fadeAfterFlush(drainedBefore = false, enabled = true))
        assertTrue(!FadeRule.fadeAfterFlush(drainedBefore = true, enabled = true))
    }
}
