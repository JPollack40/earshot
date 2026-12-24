package com.earshot.app.data.links

import android.util.Log
import com.earshot.app.BuildConfig
import com.earshot.app.data.Repository
import com.earshot.app.data.db.EpisodeWithPodcast
import com.earshot.app.data.db.Podcast
import com.earshot.app.data.net.Http
import com.earshot.app.data.search.Directory
import com.earshot.app.data.search.PodcastIndexSearch
import kotlinx.coroutines.CancellationException
import org.json.JSONObject
import java.io.IOException

/**
 * Row 38 (H1, H2): turns a link into a show (and episode) on the phone, ready for the confirm sheet.
 *
 * The show is loaded as a preview ([Repository.preview], the same as tapping a search result): nothing
 * joins the library, the queue or New Episodes until she confirms. The caller closes the preview if she
 * cancels.
 */
class LinkResolver(private val repo: Repository) {

    sealed interface Outcome {
        /** The show, loaded; [episode] when the link named one and it was found in the feed. */
        data class Show(
            val podcast: Podcast,
            val episode: EpisodeWithPodcast?,
            /** A line for the sheet, e.g. "That episode isn't in the feed any more." */
            val note: String? = null,
        ) : Outcome

        /** No feed in the link (Spotify and similar): offer a search for [query]. */
        data class Search(val query: String, val episodeTitle: String?, val note: String) : Outcome

        data class Failed(val message: String) : Outcome
    }

    suspend fun resolve(raw: String): Outcome = try {
        when (val link = PodcastLinks.parse(raw)) {
            null -> Outcome.Failed("That isn't a link Earshot can read.")
            is PodcastLink.Feed -> feed(link, LinkClues.Wanted(), null)
            is PodcastLink.Apple -> apple(link)
            is PodcastLink.PodcastIndex -> podcastIndex(link)
            is PodcastLink.Page -> page(link)
        }
    } catch (e: CancellationException) {
        throw e
    } catch (e: Exception) {
        Log.w(TAG, "Add by link: couldn't resolve $raw", e)
        Outcome.Failed("Couldn't read that link: ${e.message ?: e.javaClass.simpleName}")
    }

    private suspend fun feed(link: PodcastLink.Feed, wanted: LinkClues.Wanted, note: String?): Outcome {
        val podcast = try {
            repo.preview(link.url)
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            val alt = link.fallback ?: throw e
            Log.i(TAG, "Add by link: ${link.url} failed (${e.message}), trying $alt")
            repo.preview(alt)
        }
        if (wanted.isEmpty) return Outcome.Show(podcast, null, note)
        val candidates = repo.episodes.allForPodcast(podcast.id).map {
            LinkClues.Candidate(it.id, it.guid, it.title, it.audioUrl)
        }
        val id = LinkClues.matchEpisode(candidates, wanted)
        val episode = id?.let { repo.episodes.getWithPodcast(it) }
        val missing = if (episode == null) {
            "Couldn't find " + (wanted.title?.let { "\"$it\"" } ?: "that episode") + " in the show's feed (it may be too old or gone)."
        } else {
            null
        }
        return Outcome.Show(podcast, episode, listOfNotNull(note, missing).joinToString(" ").ifBlank { null })
    }

    private suspend fun apple(link: PodcastLink.Apple, title: String? = null): Outcome {
        val json = Http.getText(LinkClues.appleLookupUrl(link))
        val info = LinkClues.readAppleLookup(json, link.episodeId)
            ?: return Outcome.Failed("Apple Podcasts doesn't list a feed for that show.")
        val wanted = if (link.episodeId == null && title == null) {
            LinkClues.Wanted()
        } else {
            LinkClues.Wanted(info.episodeGuid, info.episodeTitle ?: title, info.episodeAudioUrl)
        }
        val note = if (link.episodeId != null && info.episodeGuid == null && info.episodeTitle == null && title == null) {
            "Apple only lists a show's newest 200 episodes, and this one isn't among them."
        } else {
            null
        }
        return feed(PodcastLink.Feed(info.feedUrl), wanted, note)
    }

    private suspend fun podcastIndex(link: PodcastLink.PodcastIndex): Outcome {
        if (!PodcastIndexSearch.configured) return Outcome.Failed("Podcast Index links need the Supabase setup (podcast-search).")
        val url = buildString {
            append(BuildConfig.SUPABASE_URL.trimEnd('/')).append("/functions/v1/podcast-search?feedid=").append(link.feedId)
            if (link.episodeId != null) append("&episodeid=").append(link.episodeId)
        }
        val o = JSONObject(Http.getText(url, headers = mapOf("apikey" to BuildConfig.SUPABASE_KEY)))
        val feedUrl = o.optJSONArray("results")?.optJSONObject(0)?.optString("feedUrl")?.takeIf { it.isNotBlank() }
            ?: return Outcome.Failed(
                if (o.has("error")) "Podcast Index: ${o.optString("error")}" else "Podcast Index has no feed with id ${link.feedId}.",
            )
        val ep = o.optJSONObject("episode")
        val wanted = LinkClues.Wanted(
            ep?.optString("guid")?.takeIf { it.isNotBlank() && it != "null" },
            ep?.optString("title")?.takeIf { it.isNotBlank() && it != "null" },
            ep?.optString("enclosureUrl")?.takeIf { it.isNotBlank() && it != "null" },
        )
        return feed(PodcastLink.Feed(feedUrl), wanted, null)
    }

    /** A page with nothing useful in its address: read it for a feed, an Apple id or at least a title. */
    private suspend fun page(link: PodcastLink.Page): Outcome {
        val text = try {
            Http.getText(link.url, headers = mapOf("Accept" to "text/html,application/xhtml+xml,application/rss+xml,*/*"))
        } catch (e: IOException) {
            if (link.service == Service.SPOTIFY) return spotifyFallback(null, null)
            throw e
        }
        if (LinkClues.looksLikeFeed(text)) return feed(PodcastLink.Feed(link.url), LinkClues.Wanted(), null)
        val clues = LinkClues.readPage(text, link.service)
        val episodeTitle = clues.title.takeIf { clues.showName != null || link.service != Service.OTHER }
        clues.apple?.let { return apple(it, title = episodeTitle?.takeIf { _ -> it.episodeId == null && link.service != Service.APPLE }) }
        clues.feedUrl?.let { return feed(PodcastLink.Feed(it), LinkClues.Wanted(title = episodeTitle?.takeIf { _ -> link.service != Service.OTHER }), null) }
        return spotifyFallback(clues, link.service)
    }

    /**
     * No feed anywhere (Spotify never has one). With the show's name, search and take the result whose
     * title is exactly that show, then look for the episode by title. Otherwise offer a search.
     */
    private suspend fun spotifyFallback(clues: LinkClues.PageClues?, service: Service?): Outcome {
        val from = service?.label ?: "Spotify"
        val show = clues?.showName
        val title = clues?.title
        if (show != null) {
            val hit = runCatching { Directory.search(show).results.firstOrNull { LinkClues.sameShow(it.title, show) } }
                .onFailure { if (it is CancellationException) throw it }
                .getOrNull()
            if (hit != null) {
                return feed(
                    PodcastLink.Feed(hit.feedUrl),
                    LinkClues.Wanted(title = title),
                    "$from links don't include a feed, so this is the show with the same name.",
                )
            }
        }
        val query = show ?: title
            ?: return Outcome.Failed("$from links don't include the podcast's feed. Search for the show in Add podcast.")
        return Outcome.Search(
            query = query,
            episodeTitle = title.takeIf { show != null },
            note = "$from links don't include the podcast's feed, so Earshot can only search for it by name.",
        )
    }

    private companion object {
        const val TAG = "Earshot"
    }
}
