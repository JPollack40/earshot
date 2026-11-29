package com.earshot.app.data.search

import com.earshot.app.BuildConfig
import com.earshot.app.data.net.Http
import org.json.JSONObject
import java.net.URLEncoder

/**
 * Podcast Index search through the Supabase function `podcast-search` (supabase/functions/podcast-search),
 * which holds the Podcast Index key and secret, so neither is in the app.
 * The project URL and publishable key come from android/local.properties (not committed):
 *   earshot.supabaseUrl=https://<project-ref>.supabase.co
 *   earshot.supabaseKey=sb_publishable_...
 */
object PodcastIndexSearch {
    val configured: Boolean get() = BuildConfig.SUPABASE_URL.isNotBlank() && BuildConfig.SUPABASE_KEY.isNotBlank()

    suspend fun search(term: String): List<SearchResult> {
        val q = URLEncoder.encode(term.trim(), "UTF-8")
        val json = Http.getText(
            "${BuildConfig.SUPABASE_URL.trimEnd('/')}/functions/v1/podcast-search?q=$q",
            headers = mapOf("apikey" to BuildConfig.SUPABASE_KEY),
        )
        val results = JSONObject(json).optJSONArray("results") ?: return emptyList()
        val out = mutableListOf<SearchResult>()
        for (i in 0 until results.length()) {
            val o = results.optJSONObject(i) ?: continue
            val feed = o.optString("feedUrl")
            if (feed.isBlank()) continue
            out += SearchResult(
                title = o.optString("title"),
                author = o.optString("author"),
                feedUrl = feed,
                artworkUrl = o.optString("artworkUrl").takeIf { it.isNotBlank() && it != "null" },
                episodeCount = if (o.isNull("episodeCount")) null else o.optInt("episodeCount"),
            )
        }
        return out.distinctBy { it.feedUrl }
    }

    /**
     * Row 32 (D4): single episodes matching [term] (titles, show notes and people), from any show.
     * Needs the podcast-search function from row 32; an older one answers without "episodes", which
     * reads as no results, and [EpisodesNotDeployed] says so.
     */
    suspend fun searchEpisodes(term: String): List<DirectoryEpisode> {
        val q = URLEncoder.encode(term.trim(), "UTF-8")
        val json = JSONObject(
            Http.getText(
                "${BuildConfig.SUPABASE_URL.trimEnd('/')}/functions/v1/podcast-search?q=$q&type=episodes",
                headers = mapOf("apikey" to BuildConfig.SUPABASE_KEY),
            ),
        )
        val items = json.optJSONArray("episodes") ?: throw EpisodesNotDeployed()
        val out = mutableListOf<DirectoryEpisode>()
        for (i in 0 until items.length()) {
            val o = items.optJSONObject(i) ?: continue
            val feed = o.optString("feedUrl")
            val audio = o.optString("audioUrl")
            if (feed.isBlank() || audio.isBlank()) continue
            out += DirectoryEpisode(
                title = o.optString("title"),
                podcastTitle = o.optString("feedTitle"),
                feedUrl = feed,
                guid = o.optString("guid").ifBlank { audio },
                audioUrl = audio,
                pubDateMs = o.optLong("datePublished") * 1000,
                durationMs = if (o.isNull("durationSec")) 0 else o.optLong("durationSec") * 1000,
                artworkUrl = o.optString("artworkUrl").takeIf { it.isNotBlank() && it != "null" },
                description = o.optString("description"),
            )
        }
        return out
    }
}

/** The podcast-search function hasn't been updated for episode search yet (row 32). */
class EpisodesNotDeployed : Exception("Episode search needs the updated podcast-search function")

/** Row 32 (D4): one episode found in the directory, usually of a show she doesn't follow. */
data class DirectoryEpisode(
    val title: String,
    val podcastTitle: String,
    val feedUrl: String,
    val guid: String,
    val audioUrl: String,
    val pubDateMs: Long,
    val durationMs: Long,
    val artworkUrl: String?,
    val description: String,
)

