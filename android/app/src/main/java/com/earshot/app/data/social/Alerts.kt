package com.earshot.app.data.social

import com.earshot.app.data.Handoff
import com.earshot.app.data.sync.Supabase
import org.json.JSONArray
import org.json.JSONObject
import java.net.URLEncoder

/** A saved transcript search (topic_alerts, 024). */
data class TopicAlert(val id: String, val query: String, val push: Boolean)

/** Where one of your new transcripts first matched an alert. */
data class TopicHit(
    val id: String,
    val alertId: String,
    val query: String,
    val episodeId: String,
    val startMs: Long,
    val snippet: String,
    val createdAt: Long,
    val seen: Boolean,
)

/** A host or guest name you follow (followed_people, 024). */
data class FollowedPerson(val key: String, val name: String, val push: Boolean)

/** A new episode with someone you follow, on a show you don't follow (found by the server). */
data class PersonEpisode(val person: String, val nameKey: String, val episode: EpisodeRef, val description: String, val dismissed: Boolean)

/**
 * Row 33b: topic alerts and Follow a person (024_alerts_people.sql). The server scans each of your new
 * transcripts against your own alerts (never anyone else's) and finds new episodes of people you follow;
 * the new-episodes function pushes them to your phone. This is the app's side: lists and settings, all online.
 */
object Alerts {
    private fun enc(v: String) = URLEncoder.encode(v, "UTF-8")

    suspend fun alerts(s: Supabase): List<TopicAlert> {
        val a = s.select("topic_alerts?select=id,query,push&order=created_at.asc")
        return (0 until a.length()).map { a.getJSONObject(it) }.map { TopicAlert(it.optString("id"), it.optString("query"), it.optBoolean("push", true)) }
    }

    suspend fun addAlert(s: Supabase, query: String) {
        s.upsert("topic_alerts", "id", JSONArray().put(JSONObject().put("query", query.trim().take(80)).put("push", true)))
    }

    suspend fun setAlertPush(s: Supabase, alert: TopicAlert, push: Boolean) {
        s.upsert("topic_alerts", "id", JSONArray().put(JSONObject().put("id", alert.id).put("query", alert.query).put("push", push)))
    }

    suspend fun deleteAlert(s: Supabase, id: String) = s.delete("topic_alerts?id=eq.${enc(id)}")

    suspend fun hits(s: Supabase): List<TopicHit> {
        val a = s.select("topic_hits?select=id,alert_id,query,episode_id,start_ms,snippet,created_at,seen&order=created_at.desc&limit=100")
        return (0 until a.length()).map { a.getJSONObject(it) }.map {
            TopicHit(
                id = it.optString("id"),
                alertId = it.optString("alert_id"),
                query = it.optString("query"),
                episodeId = it.optString("episode_id"),
                startMs = it.optLong("start_ms"),
                snippet = it.optString("snippet"),
                createdAt = Handoff.parseTime(it.optString("created_at")),
                seen = it.optBoolean("seen"),
            )
        }
    }

    /** Ticks hits as seen (the table only lets you change that column). */
    suspend fun markHitsSeen(s: Supabase, ids: Collection<String>) {
        if (ids.isEmpty()) return
        s.rpc("topic_hits_seen", JSONObject().put("p_ids", JSONArray(ids.toList())))
    }

    suspend fun deleteHit(s: Supabase, id: String) = s.delete("topic_hits?id=eq.${enc(id)}")

    suspend fun people(s: Supabase): List<FollowedPerson> {
        val a = s.select("followed_people?select=name_key,name,push&order=name.asc")
        return (0 until a.length()).map { a.getJSONObject(it) }.map { FollowedPerson(it.optString("name_key"), it.optString("name"), it.optBoolean("push")) }
    }

    /** Follows [name] (the server makes the key); [push] also notifies your phone of their new episodes. */
    suspend fun follow(s: Supabase, name: String, push: Boolean = false) {
        s.upsert("followed_people", "user_id,name_key", JSONArray().put(JSONObject().put("name", name.trim().take(60)).put("name_key", key(name)).put("push", push)))
    }

    suspend fun unfollow(s: Supabase, key: String) = s.delete("followed_people?name_key=eq.${enc(key)}")

    /** Same as person_key() in 024. */
    fun key(name: String): String = name.trim().replace(Regex("\\s+"), " ").lowercase()

    suspend fun personEpisodes(s: Supabase): List<PersonEpisode> {
        val a = s.select("person_episodes?select=*&dismissed=is.false&order=pub_date.desc&limit=100")
        return (0 until a.length()).map { a.getJSONObject(it) }.map { o ->
            PersonEpisode(
                person = o.optString("person"),
                nameKey = o.optString("name_key"),
                episode = EpisodeRef(
                    episodeId = o.optString("episode_id"),
                    feedUrl = o.optString("feed_url"),
                    guid = o.optString("guid"),
                    title = o.optString("title"),
                    podcastTitle = o.optString("podcast_title"),
                    imageUrl = if (o.isNull("image_url")) null else o.optString("image_url").ifBlank { null },
                    audioUrl = o.optString("audio_url"),
                    mimeType = if (o.isNull("mime_type")) null else o.optString("mime_type").ifBlank { null },
                    durationMs = o.optLong("duration_ms"),
                    pubDate = o.optLong("pub_date"),
                ),
                description = o.optString("description"),
                dismissed = o.optBoolean("dismissed"),
            )
        }
    }

    suspend fun dismissPersonEpisode(s: Supabase, episodeId: String) =
        s.rpc("person_episode_dismiss", JSONObject().put("p_episode", episodeId))
}
