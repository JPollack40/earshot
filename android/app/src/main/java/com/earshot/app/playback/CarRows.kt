package com.earshot.app.playback

import java.util.Locale
import kotlin.math.abs
import kotlin.math.ceil
import kotlin.math.floor
import kotlin.math.max
import kotlin.math.pow

/**
 * Row 37: small car extras, tried in one Desktop Head Unit session and kept only if Android Auto
 * shows them. Each one has its own switch below and its own small function, so one that the car
 * ignores can be turned off (or deleted) without touching the others. Everything here is plain
 * Kotlin so the rules are unit-tested; EpisodeMedia and PlaybackService call into it.
 *
 * The keys are plain strings from androidx.car.app.mediaextensions (MetadataExtras /
 * MediaBrowserExtras); copying them avoids adding the Car App Library for four strings.
 */
object CarRows {
    // ---- Switches (one per item; false = back to how the car looked before row 37) ----

    /** C1: the podcast name on the playing screen links to that podcast's episodes. */
    const val SUBTITLE_LINK = true
    /** C2: "The Daily · 42 min left" under each episode row. */
    const val ROW_TIME_LEFT = true
    /** C3: "Queue · 12 · 7 h 40 at 1.5×" as the car's queue title. */
    const val QUEUE_TITLE = true
    /** C4: honour the car's driving-restriction list limit in the Queue tab and the root. */
    const val RESPECT_LIMITS = true
    /** C6a: "Podcasts" / "Episodes" headings in car search results. */
    const val SEARCH_HEADINGS = true
    /** C6b: rows re-sent every 5% of progress, so the bar moves on an episode's first play. */
    const val LIVE_PROGRESS = true
    /** C9: the play button and progress bar take the artwork's colour (the car checks contrast). */
    const val ACCENT_FROM_ART = true

    // ---- Keys (androidx.car.app.mediaextensions) ----

    const val KEY_SUBTITLE_LINK_MEDIA_ID = "androidx.car.app.mediaextensions.KEY_SUBTITLE_LINK_MEDIA_ID"
    const val KEY_MEDIA_ACCENT_COLOR = "androidx.car.app.mediaextensions.KEY_MEDIA_ACCENT_COLOR"
    const val KEY_MEDIA_ACCENT_COLOR_DARK = "androidx.car.app.mediaextensions.KEY_MEDIA_ACCENT_COLOR_DARK"
    const val KEY_ROOT_HINT_MEDIA_HOST_VERSION = "androidx.car.app.mediaextensions.KEY_ROOT_HINT_MEDIA_HOST_VERSION"
    const val KEY_ROOT_HINT_MEDIA_SESSION_API = "androidx.car.app.mediaextensions.KEY_ROOT_HINT_MEDIA_SESSION_API"
    const val KEY_ROOT_HINT_MAX_QUEUE_ITEMS_WHILE_RESTRICTED =
        "androidx.car.app.mediaextensions.KEY_ROOT_HINT_MAX_QUEUE_ITEMS_WHILE_RESTRICTED"
    const val KEY_HINT_VIEW_MAX_ITEMS_WHILE_RESTRICTED =
        "androidx.car.app.mediaextensions.KEY_HINT_VIEW_MAX_ITEMS_WHILE_RESTRICTED"

    const val SEP = " · "

    // ---- C2: time on rows ----

    /** Minutes, rounded up so the last 30 s still read "1 min": "42 min", "1 h 5 min", "2 h". */
    fun length(ms: Long): String {
        val minutes = max(1L, (ms + 59_999) / 60_000)
        if (minutes < 60) return "$minutes min"
        val h = minutes / 60
        val m = minutes % 60
        return if (m == 0L) "$h h" else "$h h $m min"
    }

    /** What's left to hear of one episode, in episode time (0 when played or the length is unknown). */
    fun remainingMs(durationMs: Long, positionMs: Long, played: Boolean): Long =
        if (played || durationMs <= 0) 0L else (durationMs - positionMs.coerceAtLeast(0)).coerceAtLeast(0)

    /**
     * The line under an episode row: "The Daily · 42 min left" when started, "Hard Fork · 1 h 12 min"
     * when not, "Radiolab · Played" when finished, and just the show when the length is unknown.
     */
    fun rowSubtitle(show: String, durationMs: Long, positionMs: Long, played: Boolean): String = when {
        played -> show + SEP + "Played"
        durationMs <= 0 -> show
        positionMs > 0 -> show + SEP + length(remainingMs(durationMs, positionMs, false)) + " left"
        else -> show + SEP + length(durationMs)
    }

    // ---- C3: queue title ----

    /** "1.5×", "1.25×", "2×". */
    fun speedText(speed: Float): String =
        String.format(Locale.US, "%.2f", speed).trimEnd('0').trimEnd('.') + "×"

    /** Compact hours for the queue title: "7 h 40", "45 min", "2 h". */
    fun hours(ms: Long): String {
        val minutes = max(1L, (ms + 30_000) / 60_000)
        if (minutes < 60) return "$minutes min"
        val h = minutes / 60
        val m = minutes % 60
        return if (m == 0L) "$h h" else "$h h %02d".format(Locale.US, m)
    }

    /** How long [remainingMs] of episode time takes to hear at [speed]. */
    fun atSpeedMs(remainingMs: Long, speed: Float): Long =
        if (speed <= 0f) remainingMs else (remainingMs / speed.toDouble()).toLong()

    /** "Queue · 12 · 7 h 40 at 1.5×"; "Queue · 3 · 45 min" at 1×; "Queue" when empty. */
    fun queueTitle(count: Int, remainingMs: Long, speed: Float): String {
        if (count <= 0) return "Queue"
        if (remainingMs <= 0) return "Queue" + SEP + count
        val atNormal = abs(speed - 1f) < 0.01f
        return "Queue" + SEP + count + SEP + hours(atSpeedMs(remainingMs, speed)) + if (atNormal) "" else " at " + speedText(speed)
    }

    // ---- C4: list limits ----

    /** For the log: "not sent", "unlimited" (-1) or the number. */
    fun limitText(limit: Int?): String = when {
        limit == null -> "not sent"
        limit < 0 -> "unlimited"
        else -> limit.toString()
    }

    /**
     * Puts the rows that matter where the car shows them while driving. When the car allows fewer
     * rows than there are, only the first third of the limit (at least one) goes to the utility rows
     * (speed, chapters, More from, Continue); the episodes come next, and the remaining utility rows
     * move after them, so nothing is removed (they show when parked or by scrolling, where the car
     * allows it). No limit, or everything fits: the order is unchanged.
     */
    fun <T> firstRowsFirst(utility: List<T>, episodes: List<T>, limit: Int?): List<T> {
        if (limit == null || limit <= 0 || utility.size + episodes.size <= limit) return utility + episodes
        val front = minOf(utility.size, max(1, limit / 3))
        return utility.take(front) + episodes + utility.drop(front)
    }

    // ---- C6b: live progress ----

    /** Which 5% step of the episode the position is in (0 when unstarted or the length is unknown). */
    fun progressStep(positionMs: Long, durationMs: Long): Int =
        if (durationMs <= 0 || positionMs <= 0) 0 else (positionMs * 20 / durationMs).toInt().coerceIn(0, 20) + 1

    // ---- C9: accent colour from the artwork ----

    /** Android Auto's dark background (Material dark surface) and its light one. */
    private const val DARK_SURFACE = 0x202124
    private const val LIGHT_SURFACE = 0xFFFFFF
    /** WCAG AA for the controls; the car falls back to its own colours below its own threshold. */
    private const val MIN_CONTRAST = 4.5

    /** Average of RGB pixels, colourful ones weighted more (same rule as Glow, ui/theme/ArtColor.kt). */
    fun averageRgb(pixels: IntArray): Int {
        if (pixels.isEmpty()) return 0x808080
        var r = 0.0
        var g = 0.0
        var b = 0.0
        var w = 0.0
        for (p in pixels) {
            val pr = p shr 16 and 0xFF
            val pg = p shr 8 and 0xFF
            val pb = p and 0xFF
            val weight = 1.0 + (maxOf(pr, pg, pb) - minOf(pr, pg, pb)) / 16.0
            r += pr * weight
            g += pg * weight
            b += pb * weight
            w += weight
        }
        return rgb((r / w).toInt(), (g / w).toInt(), (b / w).toInt())
    }

    /** For KEY_MEDIA_ACCENT_COLOR (dark surfaces): the colour, lightened until it stands out on dark. */
    fun accentOnDark(rgb: Int): Long = argb(adjust(rgb, DARK_SURFACE, toward = 255))

    /** For KEY_MEDIA_ACCENT_COLOR_DARK (light surfaces): the colour, darkened until it stands out on white. */
    fun accentOnLight(rgb: Int): Long = argb(adjust(rgb, LIGHT_SURFACE, toward = 0))

    fun contrast(a: Int, b: Int): Double {
        val la = luminance(a)
        val lb = luminance(b)
        return (max(la, lb) + 0.05) / (minOf(la, lb) + 0.05)
    }

    private fun adjust(rgb: Int, surface: Int, toward: Int): Int {
        var c = rgb and 0xFFFFFF
        var i = 0
        while (i < 40 && contrast(c, surface) < MIN_CONTRAST) {
            c = rgb(mix(c shr 16 and 0xFF, toward), mix(c shr 8 and 0xFF, toward), mix(c and 0xFF, toward))
            i++
        }
        return c
    }

    /** One step 12% of the way toward white (255) or black (0), always moving at least one level. */
    private fun mix(v: Int, toward: Int): Int {
        val next = v + (toward - v) * 0.12
        return (if (toward > v) ceil(next) else floor(next)).toInt().coerceIn(0, 255)
    }

    private fun luminance(rgb: Int): Double {
        fun ch(v: Int): Double {
            val s = v / 255.0
            return if (s <= 0.03928) s / 12.92 else ((s + 0.055) / 1.055).pow(2.4)
        }
        return 0.2126 * ch(rgb shr 16 and 0xFF) + 0.7152 * ch(rgb shr 8 and 0xFF) + 0.0722 * ch(rgb and 0xFF)
    }

    private fun rgb(r: Int, g: Int, b: Int): Int = (r.coerceIn(0, 255) shl 16) or (g.coerceIn(0, 255) shl 8) or b.coerceIn(0, 255)

    /** An opaque ARGB colour as the long the car reads. */
    private fun argb(rgb: Int): Long = 0xFF000000L or (rgb.toLong() and 0xFFFFFFL)
}
