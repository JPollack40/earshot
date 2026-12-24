package com.earshot.app.data.history

import com.earshot.app.data.Automation
import java.time.Instant
import java.time.ZoneId

/*
 * Row 34, "Where was I, first steps". The pure rules behind:
 *  - D2, the Recently played list: every episode touched, grouped by day, searchable;
 *  - B1, the player's History chip: this episode's recent positions (trail), newest first;
 *  - B2, the jump record: causes and how long jumps are kept.
 * The web player has the same rules in web/src/history.ts, checked against the same cases in
 * shared/test-vectors/recentlyPlayed.json and trail.json.
 */

/** One stretch of listening (a row of `listens`: phone, car or web). */
data class HistoryListen(
    val episodeId: String,
    val episodeTitle: String,
    val podcastTitle: String,
    val feedUrl: String,
    val startedAt: Long,
    val endedAt: Long,
    val listenedMs: Long,
    val fromMs: Long,
    val toMs: Long,
    val device: String,
)

/** One episode on one day of the Recently played list. */
data class PlayedEpisode(
    val episodeId: String,
    val episodeTitle: String,
    val podcastTitle: String,
    val feedUrl: String,
    /** When the last stretch that day ended. */
    val lastAt: Long,
    /** Real listening time that day. */
    val listenedMs: Long,
    /** Where the last stretch that day stopped. */
    val lastPositionMs: Long,
    /** The furthest point reached that day. */
    val furthestMs: Long,
    /** "phone", "car", "web": most recent first, each once. */
    val devices: List<String>,
)

data class HistoryDay(val dayStart: Long, val episodes: List<PlayedEpisode>)

object RecentlyPlayed {
    /** Local midnight of [ms] in [zone]. */
    fun dayStart(ms: Long, zone: ZoneId): Long =
        Instant.ofEpochMilli(ms).atZone(zone).toLocalDate().atStartOfDay(zone).toInstant().toEpochMilli()

    /** True when every word of [query] is in the episode or podcast title (case and curly quotes ignored). */
    fun matches(l: HistoryListen, query: String): Boolean {
        val terms = Automation.normalize(query).split(Regex("\\s+")).filter { it.isNotEmpty() }
        if (terms.isEmpty()) return true
        val text = Automation.normalize("${l.episodeTitle} ${l.podcastTitle}")
        return terms.all { it in text }
    }

    /**
     * Days, newest first; in each day, each episode once, the most recently played first. A stretch
     * counts on the day it started.
     */
    fun group(listens: List<HistoryListen>, query: String = "", dayOf: (Long) -> Long): List<HistoryDay> =
        listens.asSequence()
            .filter { matches(it, query) }
            .groupBy { dayOf(it.startedAt) }
            .map { (day, list) ->
                val episodes = list.groupBy { it.episodeId }.map { (id, stretches) ->
                    val newestFirst = stretches.sortedWith(compareByDescending<HistoryListen> { it.endedAt }.thenByDescending { it.toMs })
                    val last = newestFirst.first()
                    PlayedEpisode(
                        episodeId = id,
                        episodeTitle = newestFirst.firstOrNull { it.episodeTitle.isNotBlank() }?.episodeTitle.orEmpty(),
                        podcastTitle = newestFirst.firstOrNull { it.podcastTitle.isNotBlank() }?.podcastTitle.orEmpty(),
                        feedUrl = newestFirst.firstOrNull { it.feedUrl.isNotBlank() }?.feedUrl.orEmpty(),
                        lastAt = last.endedAt,
                        listenedMs = stretches.sumOf { it.listenedMs },
                        lastPositionMs = last.toMs,
                        furthestMs = stretches.maxOf { it.toMs },
                        devices = newestFirst.map { it.device }.distinct(),
                    )
                }.sortedWith(compareByDescending<PlayedEpisode> { it.lastAt }.thenBy { it.episodeId })
                HistoryDay(day, episodes)
            }
            .sortedByDescending { it.dayStart }

    fun group(listens: List<HistoryListen>, query: String, zone: ZoneId): List<HistoryDay> =
        group(listens, query) { dayStart(it, zone) }

    /** Serena's rule for long lists: the newest day and yesterday open, older days collapsed. */
    fun openByDefault(index: Int, dayStart: Long, yesterdayStart: Long): Boolean = index == 0 || dayStart >= yesterdayStart

    /** "Finished", "41 of 62 min", or "to 41:02" when the length isn't known. */
    fun howFar(positionMs: Long, durationMs: Long, played: Boolean): String {
        if (played || (durationMs > 0 && positionMs >= durationMs - 60_000)) return "Finished"
        if (durationMs > 0) return "${positionMs / 60_000} of ${(durationMs + 59_999) / 60_000} min"
        return "to ${clock(positionMs)}"
    }

    fun deviceLabel(device: String): String = when (device) {
        "car" -> "Car"
        "web" -> "Web"
        "phone" -> "Phone"
        else -> device.replaceFirstChar { it.uppercase() }
    }

    internal fun clock(ms: Long): String {
        val s = ms.coerceAtLeast(0) / 1000
        val h = s / 3600
        val m = (s % 3600) / 60
        return if (h > 0) "%d:%02d:%02d".format(h, m, s % 60) else "%d:%02d".format(m, s % 60)
    }
}

/** One jump from the phone's jump record (the `jumps` table). */
data class JumpEntry(val at: Long, val fromMs: Long, val toMs: Long, val cause: String)

/** Why the player jumped (B2). Stored as these strings in `jumps.cause`. */
object JumpCause {
    const val SKIP = "skip"            // skip back / forward buttons on the phone or notification
    const val SEEK = "seek"            // the seek bar, or a seek from another controller
    const val CHAPTER = "chapter"      // a chapter picked (phone or car list)
    const val AD = "ad"                // a found ad skipped (automatic, Skip ad button, Smart Next, ad trim)
    const val CAR = "car"              // a skip or seek from Android Auto
    const val EARBUDS = "earbuds"      // a headset, earbud or steering-wheel media button
    const val RESUME = "resume"        // Earshot's own rewind after a pause
    const val TRANSCRIPT = "transcript"
    const val BOOKMARK = "bookmark"
    const val NOTES = "notes"          // a timestamp in the show notes
    const val AI = "ai"                // a summary point, AI chapter or ad in the AI panel
    const val HISTORY = "history"      // a point from the History chip
    const val BACK = "back"            // "Back to mm:ss"
    const val CHAPTER_SKIP = "chapter_skip" // an unticked chapter skipped by itself
    const val SAY_AGAIN = "say_again"
    const val HIGHLIGHT = "highlight"  // the highlights preview moving to its next passage (phase 19)

    /** Jumps she chose; the others are Earshot's own (ad and chapter skips, rewinds). */
    val CHOSEN = setOf(SKIP, SEEK, CHAPTER, CAR, EARBUDS, TRANSCRIPT, BOOKMARK, NOTES, AI, HISTORY, BACK)

    private val GENERIC = setOf(SKIP, SEEK)

    /**
     * The cause of a seek. [service]: set by the playback service just before its own seek;
     * [app]: set by the phone app just before it asks for a seek; [player]: what the session's
     * player was asked to do (skip / seek / chapter). The car or a media button explain a plain
     * skip or seek; anything more specific wins.
     */
    fun resolve(service: String?, app: String?, player: String?, inCar: Boolean, mediaButton: Boolean): String =
        service ?: app ?: player?.takeIf { it !in GENERIC } ?: when {
            inCar -> CAR
            mediaButton -> EARBUDS
            else -> player ?: SEEK
        }

    fun label(cause: String): String = when (cause) {
        SKIP -> "skip button"
        SEEK -> "seek bar"
        CHAPTER -> "chapter"
        AD -> "ad skip"
        CAR -> "car"
        EARBUDS -> "earbuds"
        RESUME -> "resume rewind"
        TRANSCRIPT -> "transcript"
        BOOKMARK -> "bookmark"
        NOTES -> "show notes"
        AI -> "AI panel"
        HISTORY -> "history"
        BACK -> "back"
        CHAPTER_SKIP -> "skipped chapter"
        SAY_AGAIN -> "say again"
        HIGHLIGHT -> "highlights preview"
        else -> cause
    }
}

/** How long the jump record is kept (B2). */
object JumpKeep {
    const val DAYS = 90L
    const val KEEP_MS = DAYS * 24 * 3600 * 1000
    /** A ceiling as well, in case something seeks in a loop. */
    const val MAX_ROWS = 20_000
    /** Shorter moves aren't worth a row (the end of a seek drag, a sentence snap). */
    const val MIN_JUMP_MS = 1_000L

    fun cutoff(now: Long): Long = now - KEEP_MS

    fun worthRecording(fromMs: Long, toMs: Long): Boolean = kotlin.math.abs(toMs - fromMs) >= MIN_JUMP_MS

    /** Which of [ats] a trim keeps: newer than the cutoff, and only the newest [maxRows]. */
    fun kept(ats: List<Long>, now: Long, maxRows: Int = MAX_ROWS): List<Long> =
        ats.filter { it >= cutoff(now) }.sortedDescending().take(maxRows)
}

/** One point on an episode's trail (B1). */
data class TrailPoint(
    /** Clock time. */
    val at: Long,
    val positionMs: Long,
    val kind: Kind,
    /** Device ("phone", "car", "web") for STOPPED / STARTED, the jump cause for LEFT. */
    val detail: String,
    /** For LEFT: where the jump went. */
    val toMs: Long? = null,
) {
    enum class Kind { STOPPED, STARTED, LEFT }
}

object EpisodeTrail {
    /** Two points closer than this are the same place; the newer one is kept. */
    const val SAME_PLACE_MS = 20_000L
    /** Jumps shorter than this (a skip button press) aren't places worth going back to. */
    const val MIN_LEFT_JUMP_MS = 60_000L
    /** The very start isn't a place to go back to. */
    const val MIN_POSITION_MS = 5_000L
    const val LIMIT = 10

    /**
     * This episode's recent positions, newest first: where each stretch of listening stopped and
     * started, and where she jumped away from (her own jumps of a minute or more, from the jump
     * record). Places within [SAME_PLACE_MS] of a newer one, or of [currentMs], are left out.
     */
    fun points(listens: List<HistoryListen>, jumps: List<JumpEntry>, currentMs: Long?, limit: Int = LIMIT): List<TrailPoint> {
        val all = buildList {
            listens.forEach {
                add(TrailPoint(it.endedAt, it.toMs, TrailPoint.Kind.STOPPED, it.device))
                add(TrailPoint(it.startedAt, it.fromMs, TrailPoint.Kind.STARTED, it.device))
            }
            jumps.filter { it.cause in JumpCause.CHOSEN && kotlin.math.abs(it.toMs - it.fromMs) >= MIN_LEFT_JUMP_MS }
                .forEach { add(TrailPoint(it.at, it.fromMs, TrailPoint.Kind.LEFT, it.cause, it.toMs)) }
        }.filter { it.positionMs >= MIN_POSITION_MS }
            .sortedWith(compareByDescending<TrailPoint> { it.at }.thenBy { it.kind.ordinal })
        val kept = mutableListOf<TrailPoint>()
        for (p in all) {
            if (kept.size >= limit) break
            if (currentMs != null && kotlin.math.abs(p.positionMs - currentMs) < SAME_PLACE_MS) continue
            if (kept.any { kotlin.math.abs(it.positionMs - p.positionMs) < SAME_PLACE_MS }) continue
            kept += p
        }
        return kept
    }
}
