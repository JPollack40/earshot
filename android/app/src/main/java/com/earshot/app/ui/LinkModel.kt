package com.earshot.app.ui

import android.content.Intent
import android.net.Uri
import android.provider.OpenableColumns
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import com.earshot.app.EarshotApp
import com.earshot.app.data.db.EpisodeWithPodcast
import com.earshot.app.data.db.Podcast
import com.earshot.app.data.feed.OpmlFeed
import com.earshot.app.data.links.EarshotLink
import com.earshot.app.data.links.LinkResolver
import com.earshot.app.data.links.PodcastLinks
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch

/**
 * Row 38: links coming in (H1 Add by link, H2 subscribe links and OPML files, H4 `earshot://` links)
 * and the confirm sheet they show ([prompt], drawn by LinkSheet). Links that change her library or
 * queue always ask first; `earshot://play`, `earshot://queue` and `earshot://episode/...` don't.
 */
class LinkModel(
    private val vm: AppViewModel,
    private val app: EarshotApp,
    private val scope: CoroutineScope,
    private val say: (String) -> Unit,
) {
    /** What the link was opened for: the sheet's main button. */
    enum class Mode { ADD, QUEUE }

    sealed interface Prompt {
        data class Working(val what: String) : Prompt
        data class Show(val podcast: Podcast, val episode: EpisodeWithPodcast?, val note: String?, val mode: Mode) : Prompt
        data class Search(val query: String, val episodeTitle: String?, val note: String) : Prompt
        data class Opml(val feeds: List<OpmlFeed>, val fileName: String) : Prompt
        data class QueueEpisode(val episode: EpisodeWithPodcast) : Prompt
        data class Failed(val message: String) : Prompt
    }

    var prompt by mutableStateOf<Prompt?>(null)
        private set

    /** Text for the Add screen's search box, set by "Search for it" (taken once). */
    private var prefill: String? = null
    fun takePrefill(): String? = prefill.also { prefill = null }

    private val resolver = LinkResolver(app.repository)
    private var job: Job? = null

    /** From MainActivity. True when the intent was a link this handles (the caller then clears it). */
    fun handleIntent(intent: Intent): Boolean {
        when (intent.action) {
            Intent.ACTION_VIEW -> {
                val data = intent.data ?: return false
                val raw = data.toString()
                when (data.scheme?.lowercase()) {
                    "earshot" -> openEarshot(raw)
                    "pcast", "itpc", "feed", "podcast", "http", "https" -> open(raw, Mode.ADD)
                    "content", "file" -> openOpmlFile(data)
                    else -> return false
                }
                return true
            }
            Intent.ACTION_SEND -> {
                val text = intent.getStringExtra(Intent.EXTRA_TEXT)
                val link = PodcastLinks.firstLink(text)
                // "Add to Earshot" in the share sheet (the AddByLink alias) always comes here; "Read aloud
                // in Earshot" does too when the link is clearly a podcast app's.
                val viaAdd = intent.component?.className?.endsWith(".AddByLink") == true
                if (link != null && (viaAdd || PodcastLinks.isEarshot(link) || PodcastLinks.isPodcastLink(link))) {
                    if (PodcastLinks.isEarshot(link)) openEarshot(link) else open(link, Mode.ADD)
                    return true
                }
                if (viaAdd) {
                    val words = text?.trim()?.take(120).orEmpty()
                    prompt = if (words.isBlank()) {
                        Prompt.Failed("Share a link to a podcast or an episode.")
                    } else {
                        Prompt.Search(words, null, "That share had no link, so Earshot can search for it.")
                    }
                    return true
                }
                return false
            }
        }
        return false
    }

    /** Add by link: from a share, the Add screen's box, a subscribe link or `earshot://add?url=`. */
    fun open(raw: String, mode: Mode = Mode.ADD) {
        val link = raw.trim()
        if (PodcastLinks.isEarshot(link)) {
            openEarshot(link)
            return
        }
        job?.cancel()
        closeShownPreview()
        prompt = Prompt.Working("Reading the link…")
        job = scope.launch {
            prompt = when (val r = resolver.resolve(link)) {
                is LinkResolver.Outcome.Show -> Prompt.Show(r.podcast, r.episode, r.note, mode)
                is LinkResolver.Outcome.Search -> Prompt.Search(r.query, r.episodeTitle, r.note)
                is LinkResolver.Outcome.Failed -> Prompt.Failed(r.message)
            }
        }
    }

    fun openEarshot(raw: String) {
        when (val l = PodcastLinks.parseEarshot(raw)) {
            EarshotLink.Play -> {
                // Opening the app first is what lets Android 17 start audio from a link.
                if (!app.player.state.value.isPlaying) app.player.playFromSearch(null)
            }
            EarshotLink.OpenQueue -> {
                vm.showPlayer = false
                vm.showTab(Tabs.QUEUE)
            }
            is EarshotLink.QueueLink -> open(l.url, Mode.QUEUE)
            is EarshotLink.QueueEpisode -> scope.launch {
                val item = findEpisode(l.episodeId)
                prompt = if (item == null) Prompt.Failed("That episode isn't on this phone.") else Prompt.QueueEpisode(item)
            }
            is EarshotLink.Add -> if (l.url != null) open(l.url, Mode.ADD) else if (vm.backStack.lastOrNull() != Screen.Add) vm.navigate(Screen.Add)
            is EarshotLink.Episode -> scope.launch {
                val item = findEpisode(l.episodeId)
                if (item == null) {
                    say("That episode isn't on this phone yet. Try again in a moment.")
                    return@launch
                }
                if (l.startMs != null) app.player.playAt(item, l.startMs) else app.player.play(item)
                vm.showPlayer = true
            }
            is EarshotLink.Unknown -> say("Earshot doesn't know that link: ${l.raw.take(60)}")
        }
    }

    private suspend fun findEpisode(id: String): EpisodeWithPodcast? {
        app.repository.episodes.getWithPodcast(id)?.let { return it }
        runCatching { app.sync.sync("earshot link") }.onFailure { if (it is CancellationException) throw it }
        return app.repository.episodes.getWithPodcast(id)
    }

    /** An OPML file opened from Files, Gmail or Drive: read it now (the app may only read it while open). */
    private fun openOpmlFile(uri: Uri) {
        job?.cancel()
        closeShownPreview()
        prompt = Prompt.Working("Reading the file…")
        job = scope.launch {
            prompt = try {
                val feeds = app.repository.readOpml(uri)
                if (feeds.isEmpty()) Prompt.Failed("No podcast feeds in that file.") else Prompt.Opml(feeds, displayName(uri))
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                Prompt.Failed(e.message ?: "Couldn't read that file.")
            }
        }
    }

    private fun displayName(uri: Uri): String = runCatching {
        app.contentResolver.query(uri, arrayOf(OpenableColumns.DISPLAY_NAME), null, null, null)?.use { c ->
            if (c.moveToFirst()) c.getString(0) else null
        }
    }.getOrNull() ?: uri.lastPathSegment?.substringAfterLast('/') ?: "this file"

    // ---- the sheet's buttons ----

    fun subscribe() {
        val p = prompt as? Prompt.Show ?: return
        prompt = null
        vm.subscribe(p.podcast.feedUrl, openAfter = true)
    }

    fun openShow() {
        val p = prompt as? Prompt.Show ?: return
        prompt = null
        // Its page closes the preview when she leaves it (AppViewModel.back), as for a search result.
        vm.navigate(Screen.PodcastDetail(p.podcast.id))
    }

    fun playEpisode() {
        val p = prompt as? Prompt.Show ?: return
        val item = p.episode ?: return
        prompt = null
        app.player.play(item)
        vm.showPlayer = true
        scope.launch { closePreview(p.podcast, keep = item.episode.id) }
    }

    fun queueEpisode() {
        when (val p = prompt) {
            is Prompt.Show -> {
                val item = p.episode ?: return
                prompt = null
                scope.launch {
                    app.repository.queueLast(item.episode.id)
                    say("Added to the queue: ${item.episode.title}")
                    closePreview(p.podcast, keep = app.player.state.value.episodeId)
                }
            }
            is Prompt.QueueEpisode -> {
                prompt = null
                scope.launch {
                    app.repository.queueLast(p.episode.episode.id)
                    say("Added to the queue: ${p.episode.episode.title}")
                }
            }
            else -> Unit
        }
    }

    fun search() {
        val p = prompt as? Prompt.Search ?: return
        prompt = null
        prefill = p.query
        if (vm.backStack.lastOrNull() != Screen.Add) vm.navigate(Screen.Add)
        vm.search(p.query)
    }

    fun importOpml() {
        val p = prompt as? Prompt.Opml ?: return
        prompt = null
        if (!app.importer.startFeeds(p.feeds)) say("An import is already running")
    }

    /** Cancel: nothing changes (a show loaded only to look at is put away again). */
    fun dismiss() {
        job?.cancel()
        closeShownPreview()
        prompt = null
    }

    private fun closeShownPreview() {
        val p = prompt as? Prompt.Show ?: return
        scope.launch { closePreview(p.podcast, keep = app.player.state.value.episodeId) }
    }

    private suspend fun closePreview(podcast: Podcast, keep: String?) {
        if (podcast.subscribed) return
        // Not if she has its page open meanwhile (that page closes it when she leaves).
        if (vm.backStack.any { it == Screen.PodcastDetail(podcast.id) }) return
        app.repository.closePreview(podcast.id, keepId = keep)
    }
}
