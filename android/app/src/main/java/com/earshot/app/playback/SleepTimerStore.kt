package com.earshot.app.playback

import android.content.Context
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import org.json.JSONArray
import org.json.JSONObject

/**
 * Row 25 (A17): the sleep timer survives the app being stopped by Android (a cloud backup, low
 * memory). Its end time is saved, and when the process and playback service start again the timer
 * is restored with the time it had left.
 */
data class SavedSleepTimer(
    val kind: String, // KIND_AT, KIND_END_OF_EPISODE or KIND_END_OF_CHAPTER
    val endsAtMs: Long = 0,
    val setAtMs: Long = 0,
    /** The episode playing, and where, when the timer was set ("not finished" goes back there). */
    val startEpisodeId: String? = null,
    val startPositionMs: Long = 0,
) {
    companion object {
        const val KIND_AT = "at"
        const val KIND_END_OF_EPISODE = "end_of_episode"
        /** Audiobooks phase 1. */
        const val KIND_END_OF_CHAPTER = "end_of_chapter"

        /** An "end of episode" timer older than this isn't brought back (it belonged to last night). */
        const val END_OF_EPISODE_MAX_AGE_MS = 12L * 60 * 60 * 1000

        /** What a saved timer becomes after a restart at [now]: the same timer if it's still running, else Off. */
        fun restore(saved: SavedSleepTimer?, now: Long): SleepTimer = when {
            saved == null -> SleepTimer.Off
            saved.kind == KIND_AT && saved.endsAtMs > now -> SleepTimer.At(saved.endsAtMs)
            saved.kind == KIND_END_OF_EPISODE && saved.setAtMs > 0 && now - saved.setAtMs in 0 until END_OF_EPISODE_MAX_AGE_MS ->
                SleepTimer.EndOfEpisode
            saved.kind == KIND_END_OF_CHAPTER && saved.setAtMs > 0 && now - saved.setAtMs in 0 until END_OF_EPISODE_MAX_AGE_MS ->
                SleepTimer.EndOfChapter
            else -> SleepTimer.Off
        }

        fun toJson(s: SavedSleepTimer): String = JSONObject()
            .put("kind", s.kind)
            .put("endsAtMs", s.endsAtMs)
            .put("setAtMs", s.setAtMs)
            .put("startEpisodeId", s.startEpisodeId ?: JSONObject.NULL)
            .put("startPositionMs", s.startPositionMs)
            .toString()

        fun fromJson(s: String?): SavedSleepTimer? {
            if (s.isNullOrBlank()) return null
            return try {
                val o = JSONObject(s)
                SavedSleepTimer(
                    kind = o.optString("kind"),
                    endsAtMs = o.optLong("endsAtMs"),
                    setAtMs = o.optLong("setAtMs"),
                    startEpisodeId = if (o.isNull("startEpisodeId")) null else o.optString("startEpisodeId").ifBlank { null },
                    startPositionMs = o.optLong("startPositionMs"),
                )
            } catch (e: Exception) {
                null
            }
        }
    }
}

/**
 * Row 25 (A17): episodes that played to the end while a sleep timer was running. They are not marked
 * played or archived by themselves (she was probably asleep); the app asks her first.
 */
data class HeldEpisode(val id: String, val title: String, val podcastTitle: String, val resumeMs: Long)

object SleepHold {
    private const val PREFS = "playback_safety"
    private const val KEY_HELD = "held_after_sleep"
    private const val KEY_TIMER = "sleep_timer"
    private const val MAX_HELD = 20

    /** An episode that reaches its end ([atEnd]) while [timer] is running is held for her answer. */
    fun shouldHold(atEnd: Boolean, timer: SleepTimer): Boolean = atEnd && timer != SleepTimer.Off

    /** Where "not finished" puts [id] back: where the timer was set if that was in this episode, else the start. */
    fun resumePosition(id: String, saved: SavedSleepTimer?): Long =
        if (saved != null && saved.startEpisodeId == id) saved.startPositionMs.coerceAtLeast(0) else 0L

    fun add(list: List<HeldEpisode>, e: HeldEpisode): List<HeldEpisode> = (list.filter { it.id != e.id } + e).takeLast(MAX_HELD)

    fun listToJson(list: List<HeldEpisode>): String = JSONArray().apply {
        list.forEach {
            put(JSONObject().put("id", it.id).put("title", it.title).put("podcastTitle", it.podcastTitle).put("resumeMs", it.resumeMs))
        }
    }.toString()

    fun listFromJson(s: String?): List<HeldEpisode> {
        if (s.isNullOrBlank()) return emptyList()
        return try {
            val a = JSONArray(s)
            (0 until a.length()).mapNotNull { i ->
                val o = a.optJSONObject(i) ?: return@mapNotNull null
                val id = o.optString("id").ifBlank { return@mapNotNull null }
                HeldEpisode(id, o.optString("title"), o.optString("podcastTitle"), o.optLong("resumeMs"))
            }
        } catch (e: Exception) {
            emptyList()
        }
    }

    private fun prefs(context: Context) = context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)

    private var cache: MutableStateFlow<List<HeldEpisode>>? = null

    @Synchronized
    private fun flow(context: Context): MutableStateFlow<List<HeldEpisode>> =
        cache ?: MutableStateFlow(listFromJson(prefs(context).getString(KEY_HELD, null))).also { cache = it }

    /** The held episodes (loaded from storage on first use). */
    fun held(context: Context): StateFlow<List<HeldEpisode>> = flow(context).asStateFlow()

    @Synchronized
    fun hold(context: Context, e: HeldEpisode) {
        val f = flow(context)
        val next = add(f.value, e)
        prefs(context).edit().putString(KEY_HELD, listToJson(next)).commit()
        f.value = next
    }

    @Synchronized
    fun release(context: Context, id: String) {
        val f = flow(context)
        val next = f.value.filter { it.id != id }
        prefs(context).edit().putString(KEY_HELD, listToJson(next)).commit()
        f.value = next
    }

    fun savedTimer(context: Context): SavedSleepTimer? = SavedSleepTimer.fromJson(prefs(context).getString(KEY_TIMER, null))

    fun saveTimer(context: Context, s: SavedSleepTimer?) {
        // commit, not apply: the point is to survive the process being killed right after.
        val edit = prefs(context).edit()
        if (s == null) edit.remove(KEY_TIMER) else edit.putString(KEY_TIMER, SavedSleepTimer.toJson(s))
        edit.commit()
    }
}
