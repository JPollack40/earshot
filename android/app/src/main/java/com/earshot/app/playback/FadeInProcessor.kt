package com.earshot.app.playback

import androidx.annotation.OptIn
import androidx.media3.common.C
import androidx.media3.common.audio.AudioProcessor.AudioFormat
import androidx.media3.common.audio.AudioProcessor.StreamMetadata
import androidx.media3.common.audio.AudioProcessor.UnhandledAudioFormatException
import androidx.media3.common.audio.BaseAudioProcessor
import androidx.media3.common.util.UnstableApi
import java.nio.ByteBuffer
import java.nio.ByteOrder

/**
 * Row 28 (B10): a short fade-in whenever audio restarts somewhere new, so a jump (seek, skip, ad or
 * chapter skip, resume rewind) doesn't start mid-waveform with a click.
 *
 * The player flushes its audio processors on every seek, and also after it has drained them to
 * reconfigure (a speed change, Smart Speed on or off, a new format). A drain-then-flush is a
 * continuous join, so it must not dip; a flush with no end of stream before it is a jump. So: a flush
 * arms the fade unless [onQueueEndOfStream] came first.
 *
 * Last in the chain, on 16-bit PCM. A linear ramp over [FADE_MS] of output.
 */
@OptIn(UnstableApi::class)
class FadeInProcessor : BaseAudioProcessor() {
    @Volatile
    var enabled = true

    private var channels = 1
    private var fadeFrames = 0
    /** Frames of the current ramp already played; >= [fadeFrames] means no fade running. */
    private var done = 0
    private var drained = false

    override fun onConfigure(inputAudioFormat: AudioFormat): AudioFormat {
        if (inputAudioFormat.encoding != C.ENCODING_PCM_16BIT) throw UnhandledAudioFormatException(inputAudioFormat)
        channels = inputAudioFormat.channelCount.coerceAtLeast(1)
        fadeFrames = (inputAudioFormat.sampleRate.coerceAtLeast(8_000).toLong() * FADE_MS / 1000).toInt()
        return inputAudioFormat
    }

    override fun onQueueEndOfStream() {
        drained = true
    }

    override fun onFlush(streamMetadata: StreamMetadata) {
        done = if (FadeRule.fadeAfterFlush(drainedBefore = drained, enabled = enabled)) 0 else fadeFrames
        drained = false
    }

    override fun onReset() {
        done = fadeFrames
        drained = false
    }

    override fun queueInput(inputBuffer: ByteBuffer) {
        val size = inputBuffer.remaining()
        if (size == 0) return
        val out = replaceOutputBuffer(size)
        if (done >= fadeFrames) {
            out.put(inputBuffer)
            out.flip()
            return
        }
        val input = inputBuffer.order(ByteOrder.nativeOrder())
        val frameBytes = 2 * channels
        while (input.remaining() >= frameBytes) {
            val gain = FadeRule.gain(done, fadeFrames)
            for (c in 0 until channels) {
                out.putShort((input.getShort() * gain).toInt().toShort())
            }
            if (done < fadeFrames) done++
        }
        while (input.hasRemaining()) out.put(input.get())
        out.flip()
    }

    companion object {
        /** 40 ms: inside the 30 to 50 ms the plan asks for; long enough to remove a click, too short to hear as a fade. */
        const val FADE_MS = 40
    }
}

/** The fade's pure rules, for tests. */
object FadeRule {
    /** A flush is a jump (fade) unless the processors were drained just before it (a continuous reconfigure). */
    fun fadeAfterFlush(drainedBefore: Boolean, enabled: Boolean): Boolean = enabled && !drainedBefore

    /** Gain for frame [done] of a ramp [total] frames long: 0 at the start, 1 from the end on. */
    fun gain(done: Int, total: Int): Float = if (total <= 0 || done >= total) 1f else done.toFloat() / total
}
