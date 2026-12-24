package com.earshot.app.data.books

import android.content.SharedPreferences
import android.util.Log
import androidx.core.content.edit
import com.earshot.app.EarshotApp
import com.earshot.app.data.db.Episode
import com.earshot.app.data.sync.Supabase
import org.json.JSONArray
import org.json.JSONObject

/**
 * Audiobook sync: the place and played state of each part, matched between phones by [Books.syncKey]
 * (supabase/migrations/031_audiobook_sync.sql). The audio itself never leaves the phone, so a book only
 * syncs with a phone that has the same files. The newest change wins, as everywhere else in sync.
 */
class BookSync(private val app: EarshotApp, private val prefs: SharedPreferences) {
    private val episodes get() = app.db.episodes()
    private val bookmarks get() = app.db.bookmarks()

    /** What to do with one part, by when it last changed here and on the server (0 = never touched). */
    enum class Move { NONE, UPLOAD, APPLY }

    /**
     * Compares places both ways. Returns how many changed; throws when the server has no table yet.
     * Costs one tiny request when nothing changed on either side.
     */
    suspend fun sync(supabase: Supabase): Int {
        var parts = episodes.bookParts()
        if (parts.isEmpty()) return 0
        parts = parts.map { p ->
            if (p.bookKey != null) return@map p
            val key = app.books.syncKeyOf(p.audioUrl) ?: return@map p
            episodes.setBookKey(p.id, key)
            // A bookmark made while the file couldn't be read had no key to go up by, and was left behind.
            bookmarks.markPartDirty(p.id)
            p.copy(bookKey = key)
        }.filter { it.bookKey != null }
        joinBookmarks(parts)

        val top = supabase.select("book_parts?select=rev&order=rev.desc&limit=1").optJSONObject(0)?.optLong("rev") ?: 0L
        // The first time the table is there: bookmarks made before it was go up too.
        if (!prefs.getBoolean(BOOKMARKS_KEY, false)) {
            bookmarks.markBooksDirty()
            prefs.edit { putBoolean(BOOKMARKS_KEY, true) }
        }
        val state = "$top/${fingerprint(parts)}"
        if (prefs.getString(STATE_KEY, null) == state) return 0

        val remote = fetchAll(supabase)
        val up = JSONArray()
        var applied = 0
        val now = parts.groupBy { it.bookKey!! }.flatMap { (key, copies) ->
            // The same file in two books: they share one place, the newest.
            val mine = copies.maxBy { it.changedAt }
            val r = remote[key]
            val move = decide(mine.changedAt, r?.optLong("changed_at"))
            if (move == Move.UPLOAD) up.put(row(key, mine))
            val changedAt = if (move == Move.APPLY) r!!.optLong("changed_at") else mine.changedAt
            val position = if (move == Move.APPLY) r!!.optLong("position_ms") else mine.positionMs
            val played = if (move == Move.APPLY) r!!.optBoolean("played") else mine.played
            val lastPlayedAt = if (move == Move.APPLY) r!!.optLong("last_played_at") else mine.lastPlayedAt
            copies.map { c ->
                if (c.changedAt >= changedAt) return@map c
                episodes.applyRemote(
                    id = c.id,
                    positionMs = position,
                    played = played,
                    lastPlayedAt = lastPlayedAt,
                    inInbox = c.inInbox,
                    queuePosition = c.queuePosition,
                    changedAt = changedAt,
                )
                applied++
                c.copy(changedAt = changedAt)
            }
        }
        for (from in 0 until up.length() step 500) {
            val batch = JSONArray()
            for (i in from until minOf(from + 500, up.length())) batch.put(up.get(i))
            supabase.upsert("book_parts", "user_id,part_key", batch)
        }
        // Uploading moves the server's number on, so the next sync looks once more and then settles.
        prefs.edit { putString(STATE_KEY, "$top/${fingerprint(now)}") }
        if (applied + up.length() > 0) Log.i("Earshot", "Audiobook places: ${up.length()} sent, $applied received")
        return applied + up.length()
    }

    /** Bookmarks that came in before the book did now belong to it. */
    private suspend fun joinBookmarks(parts: List<Episode>) {
        val waiting = bookmarks.waitingForBook()
        if (waiting.isEmpty()) return
        val byKey = parts.associateBy { it.bookKey }
        for (id in waiting) {
            val part = byKey[Books.keyOfRemote(id)] ?: continue
            val book = app.db.podcasts().get(part.podcastId) ?: continue
            bookmarks.joinToBook(id, part.id, book.feedUrl, part.audioUrl, book.imageUrl)
        }
    }

    private suspend fun fetchAll(supabase: Supabase): Map<String, JSONObject> {
        val all = HashMap<String, JSONObject>()
        var after = ""
        while (true) {
            val from = if (after.isEmpty()) "" else "&part_key=gt.$after"
            val page = supabase.select("book_parts?select=part_key,position_ms,played,last_played_at,changed_at$from&order=part_key.asc&limit=$PAGE")
            for (i in 0 until page.length()) page.getJSONObject(i).let { all[it.getString("part_key")] = it }
            if (page.length() < PAGE) return all
            after = page.getJSONObject(page.length() - 1).getString("part_key")
        }
    }

    private fun row(key: String, e: Episode) = JSONObject()
        .put("part_key", key)
        .put("position_ms", e.positionMs)
        .put("duration_ms", e.durationMs)
        .put("played", e.played)
        .put("last_played_at", e.lastPlayedAt)
        .put("changed_at", e.changedAt)

    companion object {
        private const val PAGE = 1000

        // "rev_": cleared with the other cursors when another account signs in (SyncEngine.resetForNewAccount).
        private const val STATE_KEY = "rev_book_state"
        private const val BOOKMARKS_KEY = "rev_book_bookmarks_sent"

        /** A part never played here ([mine] 0) is never sent: a new phone's blanks must not win over real places. */
        fun decide(mine: Long, theirs: Long?): Move = when {
            theirs != null && theirs > mine -> Move.APPLY
            mine > 0 && (theirs == null || mine > theirs) -> Move.UPLOAD
            else -> Move.NONE
        }

        /** Changes whenever a part is added, removed or played here. */
        fun fingerprint(parts: List<Episode>): String =
            parts.map { it.id + it.bookKey + it.changedAt }.sorted().hashCode().toString()
    }
}
