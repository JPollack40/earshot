package com.earshot.app.data.books

import android.content.Context
import android.media.MediaExtractor
import android.media.MediaFormat
import android.net.Uri
import java.io.ByteArrayOutputStream
import java.nio.ByteBuffer

/**
 * Audiobooks B4: cuts a few minutes out of a book's file for transcribing, without decoding them: the AAC
 * or MP3 frames are copied as they are (an m4b's frames get the small ADTS header that makes them a file of
 * their own). Anything else (flac, opus...) goes through [ClipAudio] as a speech-quality WAV, in shorter
 * pieces. The book's file is only read.
 */
object BookAudio {
    /** [startMs] to [endMs] is what [bytes] really holds. [last] = the file ended there. */
    class Piece(val bytes: ByteArray, val type: String, val startMs: Long, val endMs: Long, val last: Boolean)

    /** A piece stops here even when it's shorter than asked (high bit rates). The server takes 10 MB. */
    private const val MAX_BYTES = 8_000_000
    private const val WAV_PIECE_MS = 3 * 60_000L

    /** The audio of [uri] from [startMs] to at most [endMs], or null when the file ends before [startMs]. */
    fun cut(context: Context, uri: Uri, startMs: Long, endMs: Long): Piece? {
        val extractor = MediaExtractor()
        try {
            extractor.setDataSource(context, uri, null)
            val track = (0 until extractor.trackCount).firstOrNull {
                extractor.getTrackFormat(it).getString(MediaFormat.KEY_MIME)?.startsWith("audio/") == true
            } ?: throw ClipAudio.UnreadableException("No audio in the book's file")
            extractor.selectTrack(track)
            val format = extractor.getTrackFormat(track)
            when (format.getString(MediaFormat.KEY_MIME)) {
                "audio/mpeg" -> return copy(extractor, format, startMs, endMs, "audio/mpeg", null)
                "audio/mp4a-latm" -> {
                    val config = format.getByteBuffer("csd-0")?.let { b -> ByteArray(b.remaining()).also { b.duplicate().get(it) } }
                    val adts = config?.let(Adts::of)
                    if (adts != null) return copy(extractor, format, startMs, endMs, "audio/aac", adts)
                }
            }
        } catch (e: ClipAudio.UnreadableException) {
            throw e
        } catch (e: Exception) {
            throw ClipAudio.UnreadableException("Couldn't read the book's file: ${e.message}", e)
        } finally {
            extractor.release()
        }
        val to = minOf(endMs, startMs + WAV_PIECE_MS)
        val wav = ClipAudio.wav(context, uri, startMs, to)
        val rate = ByteBuffer.wrap(wav, 24, 4).order(java.nio.ByteOrder.LITTLE_ENDIAN).int
        val gotMs = (wav.size - 44) / 2 * 1000L / rate
        val last = gotMs < to - startMs - 1_000
        return Piece(wav, "audio/wav", startMs, if (last) startMs + gotMs else to, last)
    }

    private fun copy(extractor: MediaExtractor, format: MediaFormat, startMs: Long, endMs: Long, type: String, adts: Adts?): Piece? {
        extractor.seekTo(startMs * 1000, MediaExtractor.SEEK_TO_PREVIOUS_SYNC)
        // One frame at a time; the file says how big they get (rarely over 2 kB).
        val frame = if (format.containsKey(MediaFormat.KEY_MAX_INPUT_SIZE)) format.getInteger(MediaFormat.KEY_MAX_INPUT_SIZE) else 0
        val buffer = ByteBuffer.allocate(maxOf(frame, 256 * 1024))
        val out = ByteArrayOutputStream(1 shl 20)
        var firstUs = -1L
        var atUs = 0L
        while (true) {
            val timeUs = extractor.sampleTime
            if (timeUs < 0) break // the end of the file
            if (timeUs >= endMs * 1000 || out.size() >= MAX_BYTES) {
                return if (firstUs < 0) null else Piece(out.toByteArray(), type, firstUs / 1000, timeUs / 1000, last = false)
            }
            buffer.clear()
            val size = extractor.readSampleData(buffer, 0)
            if (size < 0) break
            // The seek lands a little early; 50 ms is about two frames.
            if (timeUs >= startMs * 1000 - 50_000 && size > 0) {
                if (firstUs < 0) firstUs = timeUs
                adts?.let { out.write(it.header(size)) }
                out.write(buffer.array(), 0, size)
                atUs = timeUs
            }
            extractor.advance()
        }
        return if (firstUs < 0) null else Piece(out.toByteArray(), type, firstUs / 1000, atUs / 1000, last = true)
    }

    /**
     * The 7-byte header in front of each AAC frame of an .aac file, from the m4b's own description of its audio.
     * HE-AAC is written as the plain AAC it extends, which every decoder expects of an .aac file.
     */
    class Adts(private val profile: Int, private val rateIndex: Int, private val channels: Int) {
        fun header(frameSize: Int): ByteArray {
            val n = frameSize + 7
            return byteArrayOf(
                0xFF.toByte(),
                0xF1.toByte(), // MPEG-4, no checksum
                ((profile shl 6) or (rateIndex shl 2) or (channels shr 2)).toByte(),
                (((channels and 3) shl 6) or (n shr 11)).toByte(),
                (n shr 3).toByte(),
                (((n and 7) shl 5) or 0x1F).toByte(),
                0xFC.toByte(),
            )
        }

        companion object {
            /** From an MP4 AudioSpecificConfig, or null when an .aac file can't hold this kind of audio (xHE-AAC...). */
            fun of(config: ByteArray): Adts? {
                var bit = 0
                fun read(n: Int): Int {
                    var v = 0
                    repeat(n) {
                        val byte = config.getOrNull(bit / 8)?.toInt() ?: return -1
                        v = (v shl 1) or ((byte shr (7 - bit % 8)) and 1)
                        bit++
                    }
                    return v
                }
                var type = read(5)
                val rate = read(4)
                val channels = read(4)
                if (type == 5 || type == 29) { // HE-AAC: the plain AAC inside comes after the output rate
                    if (read(4) == 15) read(24)
                    type = read(5)
                }
                if (type !in 1..4 || rate !in 0..12 || channels !in 1..7) return null
                return Adts(type - 1, rate, channels)
            }
        }
    }
}
