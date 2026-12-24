package com.earshot.app.ui

import android.util.Log
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import com.earshot.app.EarshotApp
import com.earshot.app.data.ai.EpisodeAnswer
import com.earshot.app.data.ai.EpisodeSummary
import com.earshot.app.data.books.BookChapter
import com.earshot.app.data.books.BookPlan
import com.earshot.app.data.books.BookTexts
import com.earshot.app.data.db.EpisodeWithPodcast
import com.earshot.app.data.history.JumpCause
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.launch

/** Audiobooks B4: the state behind the chapter list, a chapter's page and the player's AI dialog for books. */
class BookTextModel(
    private val app: EarshotApp,
    private val scope: CoroutineScope,
    private val say: (String) -> Unit,
    private val place: (EpisodeWithPodcast) -> Long,
    private val playAt: (String, Long, String) -> Unit,
) {
    val texts: BookTexts get() = app.bookTexts

    fun transcribe(podcastId: Long, chapters: List<BookChapter>) {
        if (!app.sync.canSync) {
            say("Sign in first (Settings > Sync): transcribing goes through your Supabase project")
            return
        }
        texts.request(podcastId, chapters)
        say(if (chapters.size == 1) "Transcribing \u201C${chapters[0].title}\u201D. You can leave the app" else "Transcribing ${chapters.size} chapters. You can leave the app")
    }

    // ---- A chapter's summary and who's who ----

    /** "chapter key|kind" for everything being made, and why the last try failed. */
    var making by mutableStateOf<Set<String>>(emptySet())
        private set
    var makeErrors by mutableStateOf<Map<String, String>>(emptyMap())
        private set

    fun make(c: BookChapter, bookTitle: String, kind: String) {
        val key = "${c.key}|$kind"
        if (key in making) return
        making = making + key
        makeErrors = makeErrors - key
        scope.launch {
            try {
                texts.make(c, bookTitle, kind)
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                Log.w("Earshot", "Book $kind failed for ${c.title}: ${e.message}", e)
                makeErrors = makeErrors + (key to (e.message ?: "That didn't work"))
            } finally {
                making = making - key
            }
        }
    }

    // ---- The story so far, and questions ----

    /** A result with where its times point: [parts] are (part, its start in the book). */
    data class Recap(val podcastId: Long, val lastMinutes: Int, val upToMs: Long, val coveredMs: Long, val cutAtMs: Long?, val parts: List<Pair<String, Long>>, val text: EpisodeSummary)
    data class Answer(val podcastId: Long, val cutAtMs: Long?, val parts: List<Pair<String, Long>>, val text: EpisodeAnswer)

    var recap by mutableStateOf<Recap?>(null)
        private set
    var recapping by mutableStateOf(false)
        private set
    var recapError by mutableStateOf<String?>(null)
        private set
    var question by mutableStateOf("")
    var answer by mutableStateOf<Answer?>(null)
        private set
    var asking by mutableStateOf(false)
        private set
    var askError by mutableStateOf<String?>(null)
        private set

    private suspend fun heard(item: EpisodeWithPodcast): BookTexts.Heard =
        texts.heard(item.episode.id, place(item)) ?: throw IllegalStateException("This book isn't in Earshot any more")

    fun recap(item: EpisodeWithPodcast, lastMinutes: Int = 0) {
        if (recapping) return
        recapping = true
        recapError = null
        scope.launch {
            try {
                val h = heard(item)
                recap = Recap(item.episode.podcastId, lastMinutes, h.upToMs, h.coveredMs, h.cutAtMs, h.parts, texts.recap(h, lastMinutes))
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                recapError = e.message ?: "That didn't work"
            } finally {
                recapping = false
            }
        }
    }

    fun ask(item: EpisodeWithPodcast) {
        val q = question.trim()
        if (q.isEmpty() || asking) return
        asking = true
        askError = null
        scope.launch {
            try {
                val h = heard(item)
                answer = Answer(item.episode.podcastId, h.cutAtMs, h.parts, texts.ask(h, q))
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                askError = e.message ?: "That didn't work"
            } finally {
                asking = false
            }
        }
    }

    /** Plays from a time counted from the start of the book. */
    fun playBookTime(parts: List<Pair<String, Long>>, bookMs: Long) {
        BookPlan.placeOf(parts, bookMs)?.let { (id, ms) -> playAt(id, ms, JumpCause.AI) }
    }

    fun play(episodeId: String, ms: Long) = playAt(episodeId, ms, JumpCause.AI)
}
