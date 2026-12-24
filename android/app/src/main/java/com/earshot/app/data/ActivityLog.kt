package com.earshot.app.data

import com.earshot.app.data.db.ActivityEntry
import org.json.JSONArray
import org.json.JSONObject
import java.time.Instant
import java.time.LocalDate
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import java.util.Locale

/**
 * Row 35 (D1): the activity log, one list of everything Earshot did without a tap, each line undoable
 * for [UNDO_DAYS] days where an undo makes sense. Lines are kept [KEEP_DAYS] days. This phone only
 * (the web player does not show it). The pure parts live here; writing lines and undoing them is in
 * [Repository.logActivity] and [Repository.undoActivity].
 */
object ActivityLog {
    const val UNDO_DAYS = 30
    const val KEEP_DAYS = 90
    private const val DAY_MS = 24L * 60 * 60 * 1000
    const val UNDO_MS = UNDO_DAYS * DAY_MS
    const val KEEP_MS = KEEP_DAYS * DAY_MS

    /** What happened. The key is stored; the label names the kind on the Activity screen. */
    enum class Kind(val key: String, val label: String) {
        RULE_QUEUED("rule_queued", "Rule"),
        RULE_SKIPPED("rule_skipped", "Rule"),
        TIDY_ARCHIVED("tidy_archived", "Tidy-up"),
        DOWNLOAD_DELETED("download_deleted", "Downloads"),
        DOWNLOAD_FAILED("download_failed", "Downloads"),
        DOWNLOAD_HELD("download_held", "Downloads"),
        SYNC_PLAYED("sync_played", "Sync"),
        DRIP_QUEUED("drip_queued", "Catch-up drip"),
        PLAYLIST_QUEUED("playlist_queued", "Queue ended"),
        COUNTED_FINISHED("counted_finished", "Counts as finished"),
        MUTED_PAUSED("muted_paused", "Volume at zero"),
        CAR_MOVED_ON("car_moved_on", "Car"),
        AUDIO_REPLACED("audio_replaced", "Downloads"),
        ;

        companion object {
            fun of(key: String): Kind? = entries.firstOrNull { it.key == key }
        }
    }

    /** One episode's state to put back (as [Repository.EpisodeSnapshot]). */
    data class Snap(val id: String, val played: Boolean, val positionMs: Long, val inInbox: Boolean, val queueIndex: Int?)

    /** What Undo does. */
    sealed interface Undo {
        /** Put these episodes back as they were (played, position, New Episodes, place in the queue). */
        data class Restore(val snaps: List<Snap>) : Undo

        /** Download these episodes (again). */
        data class Download(val ids: List<String>) : Undo
    }

    fun encode(u: Undo): String = when (u) {
        is Undo.Restore -> JSONObject().put(
            "restore",
            JSONArray().apply {
                for (s in u.snaps) {
                    put(
                        JSONObject().put("id", s.id).put("played", s.played).put("positionMs", s.positionMs)
                            .put("inInbox", s.inInbox).put("queueIndex", s.queueIndex ?: JSONObject.NULL),
                    )
                }
            },
        )
        is Undo.Download -> JSONObject().put("download", JSONArray().apply { u.ids.forEach { put(it) } })
    }.toString()

    /** Null for no undo, or one this build can't read. */
    fun decode(json: String?): Undo? {
        if (json.isNullOrBlank()) return null
        return try {
            val o = JSONObject(json)
            when {
                o.has("restore") -> {
                    val a = o.getJSONArray("restore")
                    Undo.Restore(
                        (0 until a.length()).map { i ->
                            val s = a.getJSONObject(i)
                            Snap(
                                id = s.getString("id"),
                                played = s.optBoolean("played"),
                                positionMs = s.optLong("positionMs"),
                                inInbox = s.optBoolean("inInbox"),
                                queueIndex = if (s.isNull("queueIndex")) null else s.optInt("queueIndex"),
                            )
                        },
                    ).takeIf { it.snaps.isNotEmpty() }
                }
                o.has("download") -> {
                    val a = o.getJSONArray("download")
                    Undo.Download((0 until a.length()).map { a.getString(it) }).takeIf { it.ids.isNotEmpty() }
                }
                else -> null
            }
        } catch (_: Exception) {
            null
        }
    }

    /** Undo is offered for a line that has one, hasn't been undone and is under [UNDO_DAYS] days old. */
    fun canUndo(e: ActivityEntry, now: Long): Boolean =
        e.undoneAt == 0L && now - e.at < UNDO_MS && decode(e.undo) != null

    /** The Undo button's words. */
    fun undoLabel(e: ActivityEntry): String = when (Kind.of(e.kind)) {
        Kind.DOWNLOAD_DELETED -> "Download again"
        Kind.DOWNLOAD_FAILED -> "Try again"
        else -> "Undo"
    }

    /** "Rule queued “Title”" for one, or "Rule queued 3 episodes of Hard Fork" for several. */
    fun episodesText(verb: String, titles: List<String>, show: String?): String {
        val of = show?.takeIf { it.isNotBlank() }?.let { " of $it" }.orEmpty()
        return if (titles.size == 1) "$verb “${titles[0].take(80)}”$of" else "$verb ${titles.size} episodes$of"
    }

    /** The second line for a batch: the first few titles. Null for one episode. */
    fun detailFor(titles: List<String>): String? {
        if (titles.size < 2) return null
        val shown = titles.take(5).joinToString(" · ") { it.take(60) }
        return if (titles.size > 5) "$shown · and ${titles.size - 5} more" else shown
    }

    /** A day of the log: "Today", "Yesterday" or "Mon 23 Nov", newest day first. */
    data class Day(val label: String, val date: LocalDate, val entries: List<ActivityEntry>)

    fun byDay(entries: List<ActivityEntry>, now: Long, zone: ZoneId = ZoneId.systemDefault()): List<Day> {
        val today = Instant.ofEpochMilli(now).atZone(zone).toLocalDate()
        val fmt = DateTimeFormatter.ofPattern("EEE d MMM", Locale.UK)
        val fmtYear = DateTimeFormatter.ofPattern("EEE d MMM yyyy", Locale.UK)
        return entries.sortedWith(compareByDescending<ActivityEntry> { it.at }.thenByDescending { it.id })
            .groupBy { Instant.ofEpochMilli(it.at).atZone(zone).toLocalDate() }
            .map { (date, list) ->
                val label = when (date) {
                    today -> "Today"
                    today.minusDays(1) -> "Yesterday"
                    else -> if (date.year == today.year) date.format(fmt) else date.format(fmtYear)
                }
                Day(label, date, list)
            }
            .sortedByDescending { it.date }
    }

    /** "14:05" for a line's time. */
    fun timeOf(at: Long, zone: ZoneId = ZoneId.systemDefault()): String =
        Instant.ofEpochMilli(at).atZone(zone).format(DateTimeFormatter.ofPattern("HH:mm", Locale.UK))
}
