package com.earshot.app.ui

import android.util.Log
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateMapOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import com.earshot.app.EarshotApp
import com.earshot.app.data.EpisodeSearch
import com.earshot.app.data.GlobalSearch
import com.earshot.app.data.Settings
import com.earshot.app.data.db.Bookmark
import com.earshot.app.data.db.EpisodeWithPodcast
import com.earshot.app.data.db.Podcast
import com.earshot.app.data.search.Directory
import com.earshot.app.data.search.DirectoryEpisode
import com.earshot.app.data.search.EpisodesNotDeployed
import com.earshot.app.data.search.PodcastIndexSearch
import com.earshot.app.data.search.SearchResult
import com.earshot.app.data.transcript.TranscriptHit
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.async
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/** What the one search field found on this phone, section by section, best first. */
data class LocalResults(
    val query: String = "",
    val podcasts: List<Podcast> = emptyList(),
    val episodes: List<EpisodeWithPodcast> = emptyList(),
    /** A piece of the show notes around the match, by episode id (when the match isn't only in the title). */
    val snippets: Map<String, String> = emptyMap(),
    val transcripts: List<TranscriptHit> = emptyList(),
    val bookmarks: List<Bookmark> = emptyList(),
    val settings: List<SettingEntry> = emptyList(),
) {
    val isEmpty get() = podcasts.isEmpty() && episodes.isEmpty() && transcripts.isEmpty() && bookmarks.isEmpty() && settings.isEmpty()
}

/** The directory part (D4): shows, and single episodes of shows she doesn't follow. */
data class DirectoryResults(
    val query: String,
    val shows: List<SearchResult> = emptyList(),
    val episodes: List<DirectoryEpisode> = emptyList(),
    val loading: Boolean = true,
    /** Something to say under the results (Apple answered instead, or episode search isn't deployed). */
    val note: String? = null,
    val error: String? = null,
)

/**
 * Row 32 (D3/D4): the one search field's state on the phone (held by [AppViewModel]). Local sections
 * update as she types; the directory is asked only when she taps "Search the directory for…".
 */
class GlobalSearchModel(private val app: EarshotApp, private val scope: CoroutineScope) {
    var query by mutableStateOf("")
        private set
    var results by mutableStateOf(LocalResults())
        private set
    var searching by mutableStateOf(false)
        private set
    var directory by mutableStateOf<DirectoryResults?>(null)
        private set
    var recent by mutableStateOf(Settings.recentSearches(app))
        private set

    /** Sections opened with "Show all", by section name. */
    val expanded = mutableStateMapOf<String, Boolean>()

    private var job: Job? = null
    private var directoryJob: Job? = null

    fun onQuery(q: String) {
        if (q == query) return
        query = q
        expanded.clear()
        job?.cancel()
        if (directory?.query != q.trim()) {
            directoryJob?.cancel()
            directory = null
        }
        if (q.isBlank()) {
            results = LocalResults()
            searching = false
            return
        }
        job = scope.launch {
            delay(250) // typing
            searching = true
            try {
                results = searchLocal(q)
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                Log.w("Earshot", "Search failed", e)
            } finally {
                searching = false
            }
        }
    }

    /** Keeps the current query among the recent searches (on pressing Search or opening a result). */
    fun keepRecent() {
        val next = GlobalSearch.addRecent(recent, query)
        if (next != recent) {
            recent = next
            Settings.setRecentSearches(app, next)
        }
    }

    fun clearRecent() {
        recent = emptyList()
        Settings.setRecentSearches(app, emptyList())
    }

    private suspend fun searchLocal(q: String): LocalResults = withContext(Dispatchers.Default) {
        val terms = GlobalSearch.terms(q)
        if (terms.isEmpty()) return@withContext LocalResults(query = q)
        val transcripts = async { runCatching { app.transcripts.search(q, maxEpisodes = 30) }.getOrDefault(emptyList()) }

        val podcasts = GlobalSearch.ranked(app.repository.podcasts.getAll(), q, { it.title }, { it.author })

        // The database narrows by the longest word; every word is then checked here.
        val longest = terms.maxBy { it.length }
        val pattern = "%" + longest.replace("\\", "\\\\").replace("%", "\\%").replace("_", "\\_") + "%"
        val candidates = app.repository.episodes.searchText(pattern, 400)
        val notes = HashMap<String, String>()
        val episodes = GlobalSearch.ranked(candidates, q, { it.episode.title }) { item ->
            notes.getOrPut(item.episode.id) { EpisodeSearch.plainText(item.episode.description) }
        }
        val snippets = episodes.take(60).mapNotNull { item ->
            if (terms.all { GlobalSearch.fold(item.episode.title).contains(it) }) null
            else EpisodeSearch.snippet(item.episode.description, terms)?.let { item.episode.id to it }
        }.toMap()

        val bookmarks = GlobalSearch.ranked(
            app.transcripts.allBookmarks(),
            q,
            { it.title?.takeIf { t -> t.isNotBlank() } ?: it.episodeTitle },
            { listOf(it.note, it.quote.orEmpty(), it.episodeTitle, it.podcastTitle).joinToString(" \n ") },
        )

        LocalResults(
            query = q,
            podcasts = podcasts,
            episodes = episodes,
            snippets = snippets,
            transcripts = transcripts.await(),
            bookmarks = bookmarks,
            settings = SettingsIndex.search(q),
        )
    }

    /** "Search the directory for…": shows (Podcast Index, or Apple) and single episodes (Podcast Index only). */
    fun searchDirectory() {
        val q = query.trim()
        if (q.isEmpty()) return
        keepRecent()
        directoryJob?.cancel()
        directory = DirectoryResults(q)
        directoryJob = scope.launch {
            val shows = async {
                runCatching { Directory.search(q) }
            }
            val episodes = async {
                if (!PodcastIndexSearch.configured) Result.success(emptyList<DirectoryEpisode>())
                else runCatching { PodcastIndexSearch.searchEpisodes(q) }
            }
            val s = shows.await()
            val e = episodes.await()
            (s.exceptionOrNull() ?: e.exceptionOrNull())?.let { if (it is CancellationException) throw it }
            val followed = app.repository.podcasts.getAll().map { it.feedUrl }
            val outcome = s.getOrNull()
            val found = GlobalSearch.directoryEpisodes(e.getOrDefault(emptyList()), followed, { it.feedUrl }, { it.guid })
            val notes = listOfNotNull(
                if (outcome?.fellBack == true) "Podcast Index didn't answer, so the shows are from Apple." else null,
                when (val ex = e.exceptionOrNull()) {
                    null -> null
                    is EpisodesNotDeployed -> "Single episodes show once the updated podcast-search function is deployed."
                    else -> "Episode search failed: ${ex.message}"
                },
                if (!PodcastIndexSearch.configured) "Single episodes need Podcast Index (Supabase isn't set up in this build)." else null,
            )
            directory = DirectoryResults(
                query = q,
                shows = outcome?.results.orEmpty(),
                episodes = found,
                loading = false,
                note = notes.joinToString(" ").ifBlank { null },
                error = s.exceptionOrNull()?.let { "Directory search failed: ${it.message}" },
            )
        }
    }
}
