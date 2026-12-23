package com.earshot.app.data.books

import android.content.Context
import android.media.AudioFormat
import android.media.MediaCodec
import android.media.MediaExtractor
import android.media.MediaFormat
import android.net.Uri
import android.os.SystemClock
import kotlinx.coroutines.CancellationException
import java.io.IOException
import java.nio.ByteBuffer
import java.nio.ByteOrder

/**
 * Cuts a few seconds out of an audiobook file for transcribing: decodes just that stretch with the
 * phone's own decoder, whatever the format (m4b, mp3, flac...), and packs it as a small speech-quality
 * WAV (one channel, 16 kHz: about 1 MB for 30 s). The book's file is only read.
 */
object ClipAudio {
    /** The file can't be opened or decoded (moved, no access, no audio there): trying again soon won't help. */
    class UnreadableException(message: String, cause: Throwable? = null) : IOException(message, cause)

    const val SPEECH_RATE = 16_000
    private const val WAIT_US = 10_000L
    private const val GIVE_UP_MS = 60_000L

    /** The audio of [uri] from [startMs] to [endMs] (or the end of the file, if that's sooner) as a WAV file. */
    fun wav(context: Context, uri: Uri, startMs: Long, endMs: Long): ByteArray {
        val extractor = MediaExtractor()
        var codec: MediaCodec? = null
        try {
            extractor.setDataSource(context, uri, null)
            val track = (0 until extractor.trackCount).firstOrNull {
                extractor.getTrackFormat(it).getString(MediaFormat.KEY_MIME)?.startsWith("audio/") == true
            } ?: throw UnreadableException("No audio in the book's file")
            extractor.selectTrack(track)
            val format = extractor.getTrackFormat(track)
            codec = MediaCodec.createDecoderByType(format.getString(MediaFormat.KEY_MIME)!!)
            codec.configure(format, null, null, 0)
            codec.start()
            extractor.seekTo(startMs * 1000, MediaExtractor.SEEK_TO_PREVIOUS_SYNC)
            return decode(extractor, codec, startMs * 1000, endMs * 1000)
        } catch (e: CancellationException) {
            throw e
        } catch (e: UnreadableException) {
            throw e
        } catch (e: Exception) {
            throw UnreadableException("Couldn't read the book's file: ${e.message}", e)
        } finally {
            codec?.let { runCatching { it.stop() }; it.release() }
            extractor.release()
        }
    }

    private fun decode(extractor: MediaExtractor, codec: MediaCodec, startUs: Long, endUs: Long): ByteArray {
        val info = MediaCodec.BufferInfo()
        val mono = Samples()
        var rate = 0
        var channels = 1
        var float = false
        var inputDone = false
        val giveUpAt = SystemClock.elapsedRealtime() + GIVE_UP_MS
        while (true) {
            if (SystemClock.elapsedRealtime() > giveUpAt) throw UnreadableException("Reading the book's file took too long")
            if (!inputDone) {
                val i = codec.dequeueInputBuffer(WAIT_US)
                if (i >= 0) {
                    val size = extractor.readSampleData(codec.getInputBuffer(i)!!, 0)
                    if (size < 0) {
                        codec.queueInputBuffer(i, 0, 0, 0, MediaCodec.BUFFER_FLAG_END_OF_STREAM)
                        inputDone = true
                    } else {
                        codec.queueInputBuffer(i, 0, size, extractor.sampleTime, 0)
                        extractor.advance()
                    }
                }
            }
            val o = codec.dequeueOutputBuffer(info, WAIT_US)
            if (o == MediaCodec.INFO_OUTPUT_FORMAT_CHANGED) {
                // The decoder's own word on rate and channels (HE-AAC files state half the real rate).
                val f = codec.outputFormat
                rate = f.getInteger(MediaFormat.KEY_SAMPLE_RATE)
                channels = f.getInteger(MediaFormat.KEY_CHANNEL_COUNT).coerceAtLeast(1)
                float = f.containsKey(MediaFormat.KEY_PCM_ENCODING) &&
                    f.getInteger(MediaFormat.KEY_PCM_ENCODING) == AudioFormat.ENCODING_PCM_FLOAT
            } else if (o >= 0) {
                if (info.size > 0 && rate > 0) {
                    val buffer = codec.getOutputBuffer(o)!!
                    buffer.position(info.offset)
                    buffer.limit(info.offset + info.size)
                    val pcm = toMono(buffer.slice().order(ByteOrder.nativeOrder()), channels, float)
                    val keep = window(info.presentationTimeUs, pcm.size, rate, startUs, endUs)
                    mono.add(pcm, keep.first, keep.last + 1)
                }
                val done = info.flags and MediaCodec.BUFFER_FLAG_END_OF_STREAM != 0 || info.presentationTimeUs >= endUs
                codec.releaseOutputBuffer(o, false)
                if (done) break
            }
        }
        if (mono.size == 0) throw UnreadableException("No audio at this place in the book")
        val outRate = minOf(rate, SPEECH_RATE)
        return wavFile(resample(mono.toArray(), rate, outRate), outRate)
    }

    /** Which of [frames] frames starting at [atUs] fall between [startUs] and [endUs]. */
    internal fun window(atUs: Long, frames: Int, rate: Int, startUs: Long, endUs: Long): IntRange {
        val from = ((startUs - atUs) * rate / 1_000_000).coerceIn(0, frames.toLong()).toInt()
        val to = ((endUs - atUs) * rate / 1_000_000).coerceIn(from.toLong(), frames.toLong()).toInt()
        return from until to
    }

    /** Decoded audio (16-bit, or floating point when [float]) with its channels averaged into one. */
    internal fun toMono(pcm: ByteBuffer, channels: Int, float: Boolean): ShortArray {
        val frames = pcm.remaining() / (channels * if (float) 4 else 2)
        return ShortArray(frames) {
            var sum = 0f
            repeat(channels) { sum += if (float) pcm.getFloat() * Short.MAX_VALUE else pcm.getShort().toFloat() }
            (sum / channels).toInt().coerceIn(Short.MIN_VALUE.toInt(), Short.MAX_VALUE.toInt()).toShort()
        }
    }

    /** Lowers the sample rate; each new sample is the average of the old ones it covers. */
    internal fun resample(samples: ShortArray, from: Int, to: Int): ShortArray {
        if (to >= from) return samples
        val out = ShortArray((samples.size.toLong() * to / from).toInt())
        for (i in out.indices) {
            val a = (i.toLong() * from / to).toInt()
            val b = ((i + 1L) * from / to).toInt().coerceIn(a + 1, samples.size)
            var sum = 0L
            for (k in a until b) sum += samples[k]
            out[i] = (sum / (b - a)).toInt().toShort()
        }
        return out
    }

    /** A 16-bit, one-channel WAV file. */
    internal fun wavFile(samples: ShortArray, rate: Int): ByteArray {
        val dataSize = samples.size * 2
        val b = ByteBuffer.allocate(44 + dataSize).order(ByteOrder.LITTLE_ENDIAN)
        b.put("RIFF".toByteArray()).putInt(36 + dataSize).put("WAVE".toByteArray())
        b.put("fmt ".toByteArray()).putInt(16).putShort(1).putShort(1).putInt(rate).putInt(rate * 2).putShort(2).putShort(16)
        b.put("data".toByteArray()).putInt(dataSize)
        for (s in samples) b.putShort(s)
        return b.array()
    }

    /** A growing list of samples. */
    private class Samples {
        private var data = ShortArray(1 shl 16)
        var size = 0
            private set

        fun add(from: ShortArray, start: Int, end: Int) {
            val n = end - start
            if (n <= 0) return
            if (size + n > data.size) data = data.copyOf(maxOf(data.size * 2, size + n))
            from.copyInto(data, size, start, end)
            size += n
        }

        fun toArray() = data.copyOf(size)
    }
}
