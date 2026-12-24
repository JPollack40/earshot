package com.earshot.app.playback

import androidx.annotation.OptIn
import androidx.media3.common.C
import androidx.media3.common.PlaybackParameters
import androidx.media3.common.audio.AudioProcessingPipeline
import androidx.media3.common.audio.AudioProcessor.AudioFormat
import androidx.media3.common.util.UnstableApi
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.google.common.collect.ImmutableList
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import java.nio.ByteBuffer
import java.nio.ByteOrder
import kotlin.math.PI
import kotlin.math.sin

/**
 * The whole audio chain (Smart Speed, speed, Voice Boost, fade-in) run the way Media3's audio sink runs it,
 * on made-up "speech": one second of tone, one second of silence, five times over. The single processors
 * have their own tests; this one catches a Media3 upgrade that changes how they work together.
 */
@OptIn(UnstableApi::class)
@RunWith(AndroidJUnit4::class)
class SmartAudioChainTest {
    @Test
    fun withEverythingOffTheLengthStaysTheSame() {
        val r = run(speed = 1f, smartSpeed = false)
        assertEquals(10.0, r.seconds, 0.05)
        assertEquals(0L, r.skippedFrames)
    }

    @Test
    fun smartSpeedShortensThePausesAndCountsWhatItSaved() {
        val r = run(speed = 1f, smartSpeed = true)
        // Normal keeps a quarter of each pause: about 5 s of tone and 1.25 s of silence stay.
        assertTrue("${r.seconds} s left of 10", r.seconds in 5.5..7.5)
        // Settings > time saved is counted from this number.
        assertEquals(10.0 - r.seconds, r.skippedFrames / RATE.toDouble(), 0.1)
        assertEquals("The tone itself isn't cut", 5.0, r.loudSeconds, 0.25)
    }

    @Test
    fun strongerSmartSpeedSavesMore() {
        val gentle = run(1f, smartSpeed = true, SmartSpeedStrength.GENTLE).seconds
        val normal = run(1f, smartSpeed = true, SmartSpeedStrength.NORMAL).seconds
        val strong = run(1f, smartSpeed = true, SmartSpeedStrength.STRONG).seconds
        assertTrue("gentle $gentle, normal $normal, strong $strong", gentle > normal && normal > strong)
    }

    @Test
    fun doubleSpeedHalvesTheLength() {
        val r = run(speed = 2f, smartSpeed = false)
        assertEquals(5.0, r.seconds, 0.1)
    }

    @Test
    fun speedAndSmartSpeedAddUp() {
        val smart = run(speed = 1f, smartSpeed = true).seconds
        val both = run(speed = 2f, smartSpeed = true).seconds
        assertTrue("$both s with both, $smart s with Smart Speed alone", both < smart && both < 5.0)
    }

    private class Result(val seconds: Double, val loudSeconds: Double, val skippedFrames: Long)

    private fun run(speed: Float, smartSpeed: Boolean, strength: SmartSpeedStrength = SmartSpeedStrength.NORMAL): Result {
        val chain = SmartAudioChain()
        chain.strength = strength
        chain.applyPlaybackParameters(PlaybackParameters(speed))
        chain.applySkipSilenceEnabled(smartSpeed)
        val pipeline = AudioProcessingPipeline(ImmutableList.copyOf(chain.audioProcessors))
        assertEquals(RATE, pipeline.configure(AudioFormat(RATE, 1, C.ENCODING_PCM_16BIT)).sampleRate)
        pipeline.flush()

        val out = ArrayList<Short>()
        fun drain() {
            while (true) {
                val o = pipeline.output
                if (!o.hasRemaining()) return
                o.order(ByteOrder.nativeOrder())
                while (o.hasRemaining()) out += o.getShort()
            }
        }
        if (pipeline.isOperational) {
            val input = speech()
            while (input.hasRemaining()) {
                pipeline.queueInput(input)
                drain()
            }
            pipeline.queueEndOfStream()
            while (!pipeline.isEnded) drain()
        } else {
            val s = speech().asShortBuffer()
            while (s.hasRemaining()) out += s.get()
        }
        return Result(
            seconds = out.size / RATE.toDouble(),
            // 10 ms blocks in which the tone is heard.
            loudSeconds = out.chunked(RATE / 100).count { block -> block.any { it > 4_000 } } / 100.0,
            skippedFrames = chain.skippedOutputFrameCount,
        )
    }

    private fun speech(): ByteBuffer {
        val b = ByteBuffer.allocateDirect(10 * RATE * 2).order(ByteOrder.nativeOrder())
        for (i in 0 until 10 * RATE) {
            val tone = i / RATE % 2 == 0
            b.putShort(if (tone) (10_000 * sin(2 * PI * 300 * i / RATE)).toInt().toShort() else 0)
        }
        b.flip()
        return b
    }

    private companion object {
        const val RATE = 44_100
    }
}
