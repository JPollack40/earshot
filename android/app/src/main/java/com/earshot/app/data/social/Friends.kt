package com.earshot.app.data.social

import com.earshot.app.EarshotApp
import com.earshot.app.data.Handoff
import com.earshot.app.data.Repository
import com.earshot.app.data.db.EpisodeWithPodcast
import com.earshot.app.data.sync.Supabase
import org.json.JSONArray
import org.json.JSONObject

/**
 * Your name for friends and whether you take sends (friend_profiles, 023). Row 39 (I7): [tellFinished] lets the
 * people who send you episodes see a tick once you finish them (027; off until you turn it on).
 */
data class FriendProfile(val name: String = "", val on: Boolean = false, val tellFinished: Boolean = false)

/** Someone you can send to (they opted in and set a name). */
data class Friend(val id: String, val name: String)

/** An episode snapshot that travels with a send, so the recipient can play it without following the show. */
data class EpisodeRef(
    val episodeId: String,
    val feedUrl: String,
    val guid: String,
    val title: String,
    val podcastTitle: String,
    val imageUrl: String?,
    val audioUrl: String,
    val mimeType: String?,
    val durationMs: Long,
    val pubDate: Long,
) {
    fun json(): JSONObject = JSONObject()
        .put("episode_id", episodeId)
        .put("feed_url", feedUrl)
        .put("guid", guid)
        .put("title", title)
        .put("podcast_title", podcastTitle)
        .put("image_url", imageUrl ?: "")
        .put("audio_url", audioUrl)
        .put("mime_type", mimeType ?: "")
        .put("duration_ms", durationMs)
        .put("pub_date", pubDate)
}

/** A send (to a friend) or a link (no recipient). Times in ms. */
data class Share(
    val id: String,
    val senderId: String,
    val recipientId: String?,
    val senderName: String,
    val episode: EpisodeRef,
    val startMs: Long,
    val endMs: Long?,
    val note: String,
    val createdAt: Long,
    val openedAt: Long,
    /** Row 39 (I7): when the recipient finished it (0: not yet, or they don't tell). Only a tick is shown. */
    val finishedAt: Long = 0,
) {
    val isLink: Boolean get() = recipientId == null
}

/**
 * Row 33b: Send to a friend and shareable moments (023_friends_sends.sql). Everything here is online: the server
 * keeps the sends, readable only by their sender and recipient. A link (no recipient) opens only for a signed-in
 * Earshot account, in the app or the web player; there is no public page.
 */
object Friends {
    /** The web player; a link is this plus ?share=<id>. */
    const val WEB = "https://jpollack40.github.io/earshot/"
    private val LINK = Regex("""[?&#]share=([0-9a-fA-F-]{36})""")

    fun link(id: String) = "$WEB?share=$id"

    /** The share id in a pasted or opened link, or null. */
    fun shareIdIn(text: String?): String? = text?.let { LINK.find(it)?.groupValues?.get(1)?.lowercase() }

    fun ref(item: EpisodeWithPodcast, feedUrl: String) = EpisodeRef(
        episodeId = item.episode.id,
        feedUrl = feedUrl,
        guid = item.episode.guid,
        title = item.episode.title,
        podcastTitle = item.podcastTitle,
        imageUrl = item.artworkUrl,
        audioUrl = item.episode.audioUrl,
        mimeType = item.episode.mimeType,
        durationMs = item.episode.durationMs,
        pubDate = item.episode.pubDate,
    )

    fun parse(o: JSONObject): Share? {
        val id = o.optString("id").ifBlank { return null }
        return Share(
            id = id,
            senderId = o.optString("sender_id"),
            recipientId = if (o.isNull("recipient_id")) null else o.optString("recipient_id").ifBlank { null },
            senderName = o.optString("sender_name"),
            episode = EpisodeRef(
                episodeId = o.optString("episode_id"),
                feedUrl = o.optString("feed_url"),
                guid = o.optString("guid"),
                title = o.optString("episode_title"),
                podcastTitle = o.optString("podcast_title"),
                imageUrl = if (o.isNull("image_url")) null else o.optString("image_url").ifBlank { null },
                audioUrl = o.optString("audio_url"),
                mimeType = if (o.isNull("mime_type")) null else o.optString("mime_type").ifBlank { null },
                durationMs = o.optLong("duration_ms"),
                pubDate = o.optLong("pub_date"),
            ),
            startMs = o.optLong("start_ms"),
            endMs = if (o.isNull("end_ms")) null else o.optLong("end_ms"),
            note = o.optString("note"),
            createdAt = Handoff.parseTime(o.optString("created_at")),
            openedAt = if (o.isNull("opened_at")) 0 else Handoff.parseTime(o.optString("opened_at")),
            finishedAt = if (!o.has("finished_at") || o.isNull("finished_at")) 0 else Handoff.parseTime(o.optString("finished_at")),
        )
    }

    private fun list(a: JSONArray): List<Share> = (0 until a.length()).mapNotNull { parse(a.getJSONObject(it)) }

    private fun me(s: Supabase): String = s.session.value?.userId ?: throw IllegalStateException("Sign in first (Settings > Sync)")

    suspend fun profile(s: Supabase): FriendProfile {
        // select=* so this still works before 027 adds tell_finished.
        val o = s.select("friend_profiles?select=*&limit=1").optJSONObject(0) ?: return FriendProfile()
        return FriendProfile(o.optString("display_name"), o.optBoolean("sends_on"), o.optBoolean("tell_finished"))
    }

    /** Row 39 (I7): let senders see a tick when you finish what they sent (027). Off takes back the ticks given. */
    suspend fun saveTellFinished(s: Supabase, on: Boolean) {
        val row = JSONObject().put("tell_finished", on).put("updated_at", java.time.Instant.now().toString())
        s.upsert("friend_profiles", "user_id", JSONArray().put(row))
    }

    /** Row 39 (I7): ticks the sends [ids] (to you) as finished. The server does nothing unless you opted in. */
    suspend fun markFinished(s: Supabase, ids: List<String>): Int {
        if (ids.isEmpty()) return 0
        val body = s.rpc("share_finished", JSONObject().put("p_ids", JSONArray(ids.take(200))))
        return body.trim().toIntOrNull() ?: 0
    }

    suspend fun saveProfile(s: Supabase, p: FriendProfile) {
        val row = JSONObject()
            .put("display_name", p.name.trim().take(40))
            .put("sends_on", p.on)
            .put("updated_at", java.time.Instant.now().toString())
        s.upsert("friend_profiles", "user_id", JSONArray().put(row))
    }

    suspend fun friends(s: Supabase): List<Friend> {
        val a = JSONArray(s.rpc("friend_list", JSONObject()))
        return (0 until a.length()).map { a.getJSONObject(it) }.map { Friend(it.optString("user_id"), it.optString("display_name")) }
    }

    /** Sends [ref] (from [startMs], to [endMs]) to [to], or makes a link when [to] is null; then nudges their phone. */
    suspend fun send(s: Supabase, to: String?, ref: EpisodeRef, startMs: Long, endMs: Long?, note: String): Share {
        val args = JSONObject()
            .put("p_recipient", to ?: JSONObject.NULL)
            .put("p_episode", ref.json())
            .put("p_start_ms", startMs.coerceAtLeast(0))
            .put("p_end_ms", endMs ?: JSONObject.NULL)
            .put("p_note", note.trim().take(500))
        val share = parse(JSONObject(s.rpc("send_episode", args))) ?: throw IllegalStateException("The server didn't say what it saved")
        if (to != null) {
            // The push right away; if this fails the new-episodes function sends it within 15 minutes.
            runCatching { s.function("friend-push", JSONObject().put("id", share.id), readTimeoutMs = 20_000) }
        }
        return share
    }

    /** Sent to you, newest first (hidden ones left out). */
    suspend fun received(s: Supabase): List<Share> =
        list(s.select("sends?select=*&recipient_id=eq.${me(s)}&recipient_hidden=is.false&order=created_at.desc&limit=100"))

    /** What you sent and the links you made, newest first. */
    suspend fun sent(s: Supabase): List<Share> =
        list(s.select("sends?select=*&sender_id=eq.${me(s)}&sender_hidden=is.false&order=created_at.desc&limit=100"))

    /** A send or link by id (null: not there, or not yours to open). */
    suspend fun open(s: Supabase, id: String): Share? =
        JSONArray(s.rpc("open_share", JSONObject().put("p_id", id))).optJSONObject(0)?.let(::parse)

    suspend fun mark(s: Supabase, id: String, opened: Boolean? = null, hidden: Boolean? = null) {
        s.rpc("share_mark", JSONObject().put("p_id", id).put("p_opened", opened ?: JSONObject.NULL).put("p_hidden", hidden ?: JSONObject.NULL))
    }

    /**
     * The episode in this phone's library, loading its show as a preview (not followed) when needed. Matched on
     * the id, then the guid, then the audio address. Null when the feed no longer has it.
     */
    suspend fun ensureEpisode(app: EarshotApp, ref: EpisodeRef): EpisodeWithPodcast? {
        val repo = app.repository
        repo.episodes.getWithPodcast(ref.episodeId)?.let { return it }
        repo.findPodcast(ref.feedUrl)?.let { p -> find(repo, p.id, ref)?.let { return it } }
        val p = repo.preview(ref.feedUrl)
        repo.episodes.getWithPodcast(ref.episodeId)?.let { return it }
        return find(repo, p.id, ref)
    }

    private suspend fun find(repo: Repository, podcastId: Long, ref: EpisodeRef): EpisodeWithPodcast? {
        val all = repo.episodes.allForPodcast(podcastId)
        val e = all.firstOrNull { ref.guid.isNotBlank() && it.guid == ref.guid }
            ?: all.firstOrNull { ref.audioUrl.isNotBlank() && it.audioUrl == ref.audioUrl }
            ?: return null
        return repo.episodes.getWithPodcast(e.id)
    }
}
