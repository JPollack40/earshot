package com.earshot.app.data.articles

import android.media.MediaCodec
import android.media.MediaCodecInfo
import android.media.MediaFormat
import android.media.MediaMuxer
import java.io.File
import java.io.RandomAccessFile
import java.nio.ByteBuffer
import java.nio.ByteOrder

/**
 * Turns an article's WAV into an .m4a (AAC), about a tenth of the size: a voice doesn't need 130 MB. Uses the
 * phone's own encoder, reading the WAV a piece at a time. Throws when it can't; the caller keeps the WAV then.
 */
object AacEncoder {
    private const val BIT_RATE_PER_CHANNEL = 64_000
    private const val TIMEOUT_US = 10_000L
    private const val HEADER = 44L // Wav.Writer's plain header

    fun encode(wav: File, out: File) {
        RandomAccessFile(wav, "r").use { input ->
            val head = ByteArray(HEADER.toInt()).also { input.readFully(it) }
            val h = ByteBuffer.wrap(head).order(ByteOrder.LITTLE_ENDIAN)
            val channels = h.getShort(22).toInt()
            val rate = h.getInt(24)
            require(h.getShort(34).toInt() == 16) { "Only 16-bit audio can be made smaller" }
            val frame = channels * 2
            var left = input.length() - HEADER

            val format = MediaFormat.createAudioFormat(MediaFormat.MIMETYPE_AUDIO_AAC, rate, channels).apply {
                setInteger(MediaFormat.KEY_AAC_PROFILE, MediaCodecInfo.CodecProfileLevel.AACObjectLC)
                setInteger(MediaFormat.KEY_BIT_RATE, BIT_RATE_PER_CHANNEL * channels)
            }
            val codec = MediaCodec.createEncoderByType(MediaFormat.MIMETYPE_AUDIO_AAC)
            var muxer: MediaMuxer? = null
            var muxing = false
            var finished = false
            try {
                codec.configure(format, null, null, MediaCodec.CONFIGURE_FLAG_ENCODE)
                codec.start()
                val mux = MediaMuxer(out.path, MediaMuxer.OutputFormat.MUXER_OUTPUT_MPEG_4).also { muxer = it }
                val info = MediaCodec.BufferInfo()
                var track = -1
                var frames = 0L
                var inputDone = false
                while (!finished) {
                    if (!inputDone) {
                        val i = codec.dequeueInputBuffer(TIMEOUT_US)
                        if (i >= 0) {
                            val buf = codec.getInputBuffer(i)!!
                            val want = minOf(left, buf.remaining().toLong()).toInt() / frame * frame
                            val at = frames * 1_000_000 / rate
                            if (want == 0) {
                                codec.queueInputBuffer(i, 0, 0, at, MediaCodec.BUFFER_FLAG_END_OF_STREAM)
                                inputDone = true
                            } else {
                                val bytes = ByteArray(want).also { input.readFully(it) }
                                buf.put(bytes)
                                codec.queueInputBuffer(i, 0, want, at, 0)
                                left -= want
                                frames += want / frame
                            }
                        }
                    }
                    val o = codec.dequeueOutputBuffer(info, TIMEOUT_US)
                    if (o == MediaCodec.INFO_OUTPUT_FORMAT_CHANGED) {
                        track = mux.addTrack(codec.outputFormat)
                        mux.start()
                        muxing = true
                    } else if (o >= 0) {
                        val config = info.flags and MediaCodec.BUFFER_FLAG_CODEC_CONFIG != 0 // already in the track's format
                        if (info.size > 0 && !config) mux.writeSampleData(track, codec.getOutputBuffer(o)!!, info)
                        codec.releaseOutputBuffer(o, false)
                        if (info.flags and MediaCodec.BUFFER_FLAG_END_OF_STREAM != 0) finished = true
                    }
                }
                mux.stop() // writes the index: without it the file can't be played
                muxing = false
            } finally {
                runCatching { codec.stop() }
                codec.release()
                if (muxing) runCatching { muxer?.stop() }
                runCatching { muxer?.release() }
                if (!finished || muxing) out.delete()
            }
        }
    }
}
