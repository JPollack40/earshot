package com.earshot.app.data.export

import com.earshot.app.data.db.Listen
import com.earshot.app.data.feed.OpmlFeed
import java.time.Instant
import java.time.ZoneOffset
import java.time.format.DateTimeFormatter
import java.util.Locale

/**
 * Row 30 (H13): plain-file exports a friend can take to any other app: subscriptions as OPML (every
 * podcast app imports it, and Earshot's own OpmlParser reads it back) and listening history as CSV (any
 * spreadsheet). The same rules as the web player (web/src/exports.ts), checked against
 * shared/test-vectors/exports.json by SharedVectorsTest.
 */
object Exports {
    // Characters XML 1.0 doesn't allow, then runs of ordinary white space (spelled out to match the web).
    private val BAD_XML = Regex("[\\u0000-\\u0008\\u000B\\u000C\\u000E-\\u001F]")
    private val SPACES = Regex("[ \\t\\n\\r]+")
    private val FORMULA_START = Regex("^[=+\\-@\\t\\r]")
    private val NEEDS_QUOTES = Regex("[\",\\r\\n]")

    private val RFC_822: DateTimeFormatter =
        DateTimeFormatter.ofPattern("EEE, dd MMM yyyy HH:mm:ss 'GMT'", Locale.US).withZone(ZoneOffset.UTC)
    private val ISO_UTC: DateTimeFormatter =
        DateTimeFormatter.ofPattern("yyyy-MM-dd'T'HH:mm:ss'Z'", Locale.US).withZone(ZoneOffset.UTC)

    val CSV_HEADER = listOf(
        "started_utc", "ended_utc", "podcast", "episode", "listened_minutes", "from", "to", "speed", "device", "feed_url", "episode_id",
    )

    private fun clean(s: String) = s.replace(BAD_XML, "").replace(SPACES, " ").trim()

    fun xmlEscape(s: String): String =
        s.replace("&", "&amp;").replace("<", "&lt;").replace(">", "&gt;").replace("\"", "&quot;").replace("'", "&apos;")

    /** "Sat, 28 Nov 2026 07:15:00 GMT" (RFC 822, as OPML wants). */
    fun rfc822(ms: Long): String = RFC_822.format(Instant.ofEpochMilli(ms))

    /** An OPML 2.0 file of [feeds], in the order given; blank and repeated addresses are left out. */
    fun opml(feeds: List<OpmlFeed>, createdMs: Long): String {
        val seen = HashSet<String>()
        val sb = StringBuilder()
        sb.append("<?xml version=\"1.0\" encoding=\"UTF-8\"?>\n")
        sb.append("<opml version=\"2.0\">\n")
        sb.append("  <head>\n")
        sb.append("    <title>Earshot subscriptions</title>\n")
        sb.append("    <dateCreated>").append(rfc822(createdMs)).append("</dateCreated>\n")
        sb.append("  </head>\n")
        sb.append("  <body>\n")
        for (f in feeds) {
            val url = clean(f.url)
            if (url.isEmpty() || !seen.add(url)) continue
            val title = xmlEscape(clean(f.title).ifEmpty { url })
            sb.append("    <outline type=\"rss\" text=\"").append(title).append("\" title=\"").append(title)
                .append("\" xmlUrl=\"").append(xmlEscape(url)).append("\"/>\n")
        }
        sb.append("  </body>\n")
        sb.append("</opml>\n")
        return sb.toString()
    }

    /**
     * One CSV field (RFC 4180). [text] fields from feeds that start like a formula (= + - @, tab, CR) get
     * a leading apostrophe, so a spreadsheet shows them instead of running them.
     */
    fun csvField(v: String, text: Boolean = false): String {
        val s = if (text && FORMULA_START.containsMatchIn(v)) "'$v" else v
        return if (NEEDS_QUOTES.containsMatchIn(s)) "\"" + s.replace("\"", "\"\"") + "\"" else s
    }

    /** "2026-11-28T07:15:00Z" */
    fun isoUtc(ms: Long): String = ISO_UTC.format(Instant.ofEpochMilli(ms))

    /** "1:02:05" (whole seconds, rounded down). */
    fun hms(ms: Long): String {
        val s = maxOf(0L, ms) / 1000
        return "${s / 3600}:${((s % 3600) / 60).toString().padStart(2, '0')}:${(s % 60).toString().padStart(2, '0')}"
    }

    /** Minutes with one decimal, rounded half up: 90_000 ms -> "1.5". */
    fun minutes(ms: Long): String {
        val tenths = Math.round(maxOf(0L, ms) / 6000.0)
        return "${tenths / 10}.${tenths % 10}"
    }

    /** Playback speed to two decimals without trailing zeros: 1 -> "1", 1.5 -> "1.5", 1.25 -> "1.25". */
    fun speedText(speed: Double): String {
        val h = Math.round((if (speed.isFinite()) speed else 1.0) * 100)
        val frac = (h % 100).toString().padStart(2, '0').trimEnd('0')
        return if (frac.isEmpty()) "${h / 100}" else "${h / 100}.$frac"
    }

    /** Listening history as CSV, oldest first, one row per stretch of listening. CRLF line ends, header first. */
    fun listensCsv(listens: List<Listen>): String {
        val sb = StringBuilder(CSV_HEADER.joinToString(",")).append("\r\n")
        for (l in listens.sortedWith(compareBy<Listen> { it.startedAt }.thenBy { it.id })) {
            sb.append(
                listOf(
                    isoUtc(l.startedAt),
                    isoUtc(l.endedAt),
                    csvField(l.podcastTitle, true),
                    csvField(l.episodeTitle, true),
                    minutes(l.listenedMs),
                    hms(l.fromMs),
                    hms(l.toMs),
                    // Float to Double through its decimal text, so 1.1f is 1.1 and not 1.100000023841858.
                    speedText(l.speed.toString().toDouble()),
                    csvField(l.device, true),
                    csvField(l.feedUrl, true),
                    csvField(l.episodeId, true),
                ).joinToString(","),
            ).append("\r\n")
        }
        return sb.toString()
    }

    /** "2026-11-28", local date, for file names. */
    fun fileDate(ms: Long = System.currentTimeMillis()): String =
        DateTimeFormatter.ISO_LOCAL_DATE.format(Instant.ofEpochMilli(ms).atZone(java.time.ZoneId.systemDefault()))

    fun opmlFileName() = "earshot-subscriptions-${fileDate()}.opml"
    fun csvFileName() = "earshot-listening-history-${fileDate()}.csv"
}
