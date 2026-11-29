package com.earshot.app.data.transcript

import android.content.Context
import androidx.core.content.edit
import com.earshot.app.data.feed.Person
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import org.json.JSONArray
import org.json.JSONObject

/**
 * Phase 18: names for a transcript's speaker labels ("Speaker 0" from Deepgram). You can name each one;
 * until you do, the episode's podcast:person list gives a guess (shown with a "?") when it has exactly as
 * many people as the transcript has speakers: hosts first, then guests, in the order they first speak.
 *
 * Row 33b: synced between your own phone and web player (speaker_names, 023_friends_sends.sql; last change
 * wins), never shared with friends. Each episode is kept as {"names": {...}, "t": changed at, "dirty": bool}.
 */
object SpeakerNames {
    private const val PREFS = "speaker_names"

    private val _version = MutableStateFlow(0)
    /** Changes whenever a name is saved, so screens can read the names again. */
    val version: StateFlow<Int> = _version.asStateFlow()

    private val _dirtyCount = MutableStateFlow(0)
    /** How many episodes have names waiting to upload (SyncEngine syncs soon after a rename). */
    val dirtyCount: StateFlow<Int> = _dirtyCount.asStateFlow()

    fun refreshDirty(context: Context) {
        _dirtyCount.value = dirty(context).size
    }

    /** One episode's stored names. */
    data class Entry(val names: Map<String, String>, val changedAt: Long, val dirty: Boolean)

    private fun prefs(context: Context) = context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)

    /** Reads a stored value; the phase 18 A format (a plain names object) counts as a change not yet uploaded. */
    fun parse(raw: String?): Entry? {
        if (raw.isNullOrBlank()) return null
        return runCatching {
            val o = JSONObject(raw)
            val names = o.optJSONObject("names")
            if (names != null && o.has("t")) {
                Entry(namesOf(names), o.optLong("t"), o.optBoolean("dirty"))
            } else {
                Entry(namesOf(o), 0L, true)
            }
        }.getOrNull()
    }

    fun encode(e: Entry): String =
        JSONObject().put("names", JSONObject(e.names as Map<*, *>)).put("t", e.changedAt).put("dirty", e.dirty).toString()

    private fun namesOf(o: JSONObject): Map<String, String> =
        o.keys().asSequence().associateWith { o.optString(it) }.filterValues { it.isNotBlank() }

    fun names(context: Context, episodeId: String): Map<String, String> =
        parse(prefs(context).getString(episodeId, null))?.names.orEmpty()

    /** Saves [name] for [speaker] in [episodeId] (blank clears it). Uploaded on the next sync. */
    fun set(context: Context, episodeId: String, speaker: String, name: String) {
        val now = names(context, episodeId).toMutableMap()
        if (name.isBlank()) now.remove(speaker) else now[speaker] = name.trim().take(60)
        // An empty set is kept (as a change to upload) so the clearing reaches the other devices.
        prefs(context).edit { putString(episodeId, encode(Entry(now, System.currentTimeMillis(), dirty = true))) }
        _version.value++
        refreshDirty(context)
    }

    /** The rows to upload: episode id to entry. */
    fun dirty(context: Context): Map<String, Entry> =
        prefs(context).all.mapNotNull { (k, v) -> parse(v as? String)?.takeIf { it.dirty }?.let { k to it } }.toMap()

    fun rowJson(episodeId: String, e: Entry): JSONObject = JSONObject()
        .put("episode_id", episodeId)
        .put("names", JSONObject(e.names as Map<*, *>))
        .put("changed_at", e.changedAt.takeIf { it > 0 } ?: System.currentTimeMillis())

    /** After an upload: clean, unless it changed again meanwhile. */
    fun markClean(context: Context, uploaded: Map<String, Entry>) {
        val p = prefs(context)
        p.edit {
            for ((id, e) in uploaded) {
                val cur = parse(p.getString(id, null)) ?: continue
                if (cur.changedAt == e.changedAt && cur.names == e.names) putString(id, encode(cur.copy(dirty = false)))
            }
        }
        refreshDirty(context)
    }

    /** A row from the server: kept unless this phone has a newer change. Returns whether it changed anything. */
    fun applyRemote(context: Context, o: JSONObject): Boolean {
        val id = o.optString("episode_id").ifBlank { return false }
        val remote = Entry(o.optJSONObject("names")?.let(::namesOf).orEmpty(), o.optLong("changed_at"), dirty = false)
        val p = prefs(context)
        val local = parse(p.getString(id, null))
        if (!wins(local, remote)) return false
        p.edit { if (remote.names.isEmpty()) remove(id) else putString(id, encode(remote)) }
        _version.value++
        return true
    }

    /** Last change wins; a tie goes to the server copy unless this phone's is still waiting to go up. */
    fun wins(local: Entry?, remote: Entry): Boolean = when {
        local == null -> true
        remote.changedAt > local.changedAt -> true
        remote.changedAt == local.changedAt -> !local.dirty
        else -> false
    }

    /** Speaker labels in the order they first speak. */
    fun speakers(segments: List<Segment>): List<String> = segments.mapNotNull { it.speaker }.distinct()

    /** The guess from podcast:person: only when the counts match (and there are at least two). */
    fun guess(speakers: List<String>, people: List<Person>): Map<String, String> {
        val ordered = people.filter { it.role == "host" } + people.filter { it.role == "guest" }
        if (speakers.size < 2 || ordered.size != speakers.size || ordered.size != people.size) return emptyMap()
        return speakers.zip(ordered.map { it.name }).toMap()
    }

    /** What to show for [speaker]: your name, else the guess with "?", else "Speaker N". */
    fun label(speaker: String, mine: Map<String, String>, guessed: Map<String, String>): String =
        mine[speaker] ?: guessed[speaker]?.let { "$it?" } ?: TranscriptFormat.speakerName(speaker)

    /** For the sync upload. */
    fun rowsJson(rows: Map<String, Entry>): JSONArray = JSONArray().apply { rows.forEach { (id, e) -> put(rowJson(id, e)) } }
}
