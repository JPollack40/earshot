package com.earshot.app.data.books

import com.earshot.app.data.transcript.Segment
import java.util.Locale

/**
 * Audiobooks B4: which stretches of a book to transcribe, what they cost, and how a chapter is cut into
 * pieces for Deepgram. Plain Kotlin (no Android), so it can be unit tested.
 */

/** A stretch of a part's audio, in ms from the start of its file. */
data class Stretch(val startMs: Long, val endMs: Long) {
    val lengthMs: Long get() = (endMs - startMs).coerceAtLeast(0)
}

/**
 * A chapter as listed: [startMs] to [endMs] in the file of part [episodeId]. A file without chapters is one
 * chapter, or half-hour stretches when it's long. [part] is the part's title when the book has several.
 */
data class BookChapter(val episodeId: String, val title: String, val startMs: Long, val endMs: Long, val part: String? = null) {
    val key: String get() = "$episodeId|$startMs"
    val lengthMs: Long get() = (endMs - startMs).coerceAtLeast(0)
}

object BookPlan {
    /** Deepgram, recorded audio, pay as you go (deepgram.com/pricing, December 2026): Nova-3, and its key terms add-on. */
    const val DOLLARS_PER_MINUTE = 0.0043
    const val KEYTERMS_DOLLARS_PER_MINUTE = 0.0013

    /** The most audio sent at once. */
    const val PIECE_MS = 10 * 60_000L

    /** Stretches a file without chapters is offered in, once it's longer than [LONG_MS]. */
    private const val STRETCH_MS = 30 * 60_000L
    private const val LONG_MS = 45 * 60_000L

    /** A gap this short between transcribed stretches is rounding, not missing text. */
    private const val IGNORE_GAP_MS = 3_000L

    /** One part's chapters. [starts] are (start ms, title) from its file, in any order. */
    fun chapters(episodeId: String, title: String, durationMs: Long, starts: List<Pair<Long, String>>, part: String?): List<BookChapter> {
        if (durationMs <= 0) return emptyList()
        val sorted = starts.filter { it.first < durationMs }.sortedBy { it.first }.distinctBy { it.first }
        if (sorted.size >= 2) {
            return sorted.mapIndexed { i, (start, name) ->
                // Anything before the first chapter mark belongs to the first chapter.
                val from = if (i == 0) 0L else start
                BookChapter(episodeId, name.ifBlank { "Chapter ${i + 1}" }, from, sorted.getOrNull(i + 1)?.first ?: durationMs, part)
            }.filter { it.lengthMs >= 1_000 }
        }
        if (durationMs <= LONG_MS) return listOf(BookChapter(episodeId, title, 0, durationMs, null))
        val n = ((durationMs + STRETCH_MS / 2) / STRETCH_MS).toInt() // a short rest joins the last stretch
        return (0 until n).map { i ->
            val from = i * STRETCH_MS
            val to = if (i == n - 1) durationMs else from + STRETCH_MS
            BookChapter(episodeId, "${clock(from)} to ${clock(to)}", from, to, part)
        }
    }

    /** What's still missing between [startMs] and [endMs], given the stretches already [done]. */
    fun missing(done: List<Stretch>, startMs: Long, endMs: Long): List<Stretch> {
        val out = mutableListOf<Stretch>()
        var at = startMs
        for (d in done.sortedBy { it.startMs }) {
            if (d.endMs <= at) continue
            if (d.startMs >= endMs) break
            if (d.startMs - at > IGNORE_GAP_MS) out += Stretch(at, d.startMs)
            at = maxOf(at, d.endMs)
        }
        if (endMs - at > IGNORE_GAP_MS) out += Stretch(at, endMs)
        return out
    }

    /**
     * Where the next piece starts, after one of [fromMs] to [toMs] gave [segments]. The cut may fall inside a
     * word, so a last line that runs up to it is left for the next piece, which starts just before that line.
     */
    fun nextStart(segments: List<Segment>, fromMs: Long, toMs: Long): Long {
        val last = segments.lastOrNull() ?: return toMs
        if (last.endMs < toMs - 1_500) return maxOf(last.endMs + 500, toMs - 1_000)
        val before = last.startMs - 100
        return if (before > fromMs + 30_000) before else toMs
    }

    fun dollars(ms: Long, keyterms: Boolean): Double =
        ms / 60_000.0 * (DOLLARS_PER_MINUTE + if (keyterms) KEYTERMS_DOLLARS_PER_MINUTE else 0.0)

    /** "about 14 cents", "about $3.90". Rounded up, so it isn't more than it said. */
    fun price(ms: Long, keyterms: Boolean): String {
        val cents = Math.ceil(dollars(ms, keyterms) * 100 - 1e-6).toInt().coerceAtLeast(1)
        return if (cents < 100) "about $cents cent${if (cents == 1) "" else "s"}" else "about $" + String.format(Locale.US, "%.2f", cents / 100.0)
    }

    private fun clock(ms: Long): String {
        val min = ms / 60_000
        return "%d:%02d".format(Locale.US, min / 60, min % 60)
    }

    // ---- What has been heard, for recaps and questions without spoilers ----

    /** One part's text up to where she is, with [offsetMs] = where the part starts in the whole book. */
    data class HeardPart(val episodeId: String, val offsetMs: Long, val segments: List<Segment>)

    /**
     * The newest [maxChars] of what was heard, as lines timed from the start of the book, oldest first.
     * [parts] are in listening order and hold only heard lines.
     */
    fun heardLines(parts: List<HeardPart>, maxChars: Int): List<Segment> {
        val out = ArrayDeque<Segment>()
        var chars = 0
        for (p in parts.asReversed()) {
            for (s in p.segments.asReversed()) {
                chars += s.text.length + LINE_OVERHEAD
                if (chars > maxChars) return out.toList()
                out.addFirst(Segment(s.startMs + p.offsetMs, s.endMs + p.offsetMs, s.text))
            }
        }
        return out.toList()
    }

    /** The lines finished by [positionMs]: one may be 25 s long, and its end may be the surprise. */
    fun heardUntil(segments: List<Segment>, positionMs: Long): List<Segment> = segments.filter { it.endMs <= positionMs }

    /** The part and the place in it for [bookMs], a time from the start of the book. */
    fun placeOf(parts: List<Pair<String, Long>>, bookMs: Long): Pair<String, Long>? {
        val p = parts.lastOrNull { it.second <= bookMs } ?: parts.firstOrNull() ?: return null
        return p.first to (bookMs - p.second).coerceAtLeast(0)
    }

    /** The time stamp the "ai" function puts before each line. */
    private const val LINE_OVERHEAD = 14
}
