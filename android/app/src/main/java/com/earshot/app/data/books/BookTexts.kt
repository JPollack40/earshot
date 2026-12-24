package com.earshot.app.data.books

import android.net.Uri
import android.util.Log
import com.earshot.app.EarshotApp
import com.earshot.app.data.RemoteConfig
import com.earshot.app.data.ai.AiKinds
import com.earshot.app.data.ai.EpisodeAiStore
import com.earshot.app.data.ai.EpisodeAnswer
import com.earshot.app.data.ai.EpisodeSummary
import com.earshot.app.data.ai.Mention
import com.earshot.app.data.db.BookText
import com.earshot.app.data.db.EpisodeAi
import com.earshot.app.data.db.EpisodeWithPodcast
import com.earshot.app.data.transcript.Segment
import com.earshot.app.data.transcript.TranscriptFormat
import com.earshot.app.work.BookTranscribeWorker
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.withContext
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.io.IOException
import java.net.URLEncoder

/**
 * Audiobooks B4: transcripts of chosen chapters, and what Gemini makes from them.
 *
 * A book is a file on this phone, so its sound goes up from here a piece at a time ([BookAudio]) and only for
 * the chapters she picked (it uses Deepgram credit). The text is kept in Room (book_texts) and never synced or
 * shared, unlike podcast transcripts; the "ai" function gets the text it needs with each request and keeps nothing.
 */
class BookTexts(private val app: EarshotApp) {
    private val dao get() = app.db.bookTexts()

    // ---- Chapters ----

    /** The book's chapters in listening order, from its files. */
    suspend fun chapters(podcastId: Long): List<BookChapter> {
        val parts = app.db.episodes().getBookParts(podcastId)
        return parts.flatMap { p ->
            val e = p.episode
            BookPlan.chapters(e.id, e.title, e.durationMs, app.chapters.load(e).map { it.startMs to it.title }, e.title.takeIf { parts.size > 1 })
        }
    }

    /** What has text, per part of the book. */
    fun observeDone(podcastId: Long): Flow<Map<String, List<Stretch>>> =
        dao.observeSpans(podcastId).map { list -> list.groupBy({ it.episodeId }, { Stretch(it.startMs, it.endMs) }) }

    /** The text of a part between two moments, in order. */
    suspend fun lines(episodeId: String, fromMs: Long = 0, toMs: Long = Long.MAX_VALUE): List<Segment> = withContext(Dispatchers.Default) {
        dao.get(episodeId).flatMap { TranscriptFormat.fromJson(it.segmentsJson) }.filter { it.startMs in fromMs until toMs }
    }

    suspend fun hasAll(episodeId: String, fromMs: Long, toMs: Long): Boolean =
        BookPlan.missing(dao.spans(episodeId).map { Stretch(it.startMs, it.endMs) }, fromMs, toMs).isEmpty()

    /** Names and terms go along only when she has set some for the book (word fixes): they cost extra. */
    suspend fun keyterms(part: EpisodeWithPodcast): List<String> {
        val feed = app.db.podcasts().get(part.episode.podcastId)?.feedUrl ?: return emptyList()
        app.db.podcastTerms().get(feed) ?: return emptyList()
        return app.podcastTerms.keytermsFor(part.episode)
    }

    // ---- The list of chapters to transcribe ----

    data class Wanted(val podcastId: Long, val chapter: BookChapter)

    private val wantedFile get() = File(app.filesDir, "books/wanted.json").apply { parentFile?.mkdirs() }
    private val _wanted by lazy { MutableStateFlow(readWanted()) }

    /** Chapters waiting or being transcribed, first one first. Kept in a file, so it survives a restart. */
    val wanted: StateFlow<List<Wanted>> get() = _wanted.asStateFlow()

    private val _problem = MutableStateFlow<String?>(null)
    /** Why the last run stopped, until the next one starts. */
    val problem: StateFlow<String?> = _problem.asStateFlow()

    fun setProblem(message: String?) {
        _problem.value = message
    }

    fun request(podcastId: Long, chapters: List<BookChapter>) {
        _problem.value = null
        change { list -> list + chapters.map { Wanted(podcastId, it) }.filter { w -> list.none { it.chapter.key == w.chapter.key } } }
        BookTranscribeWorker.enqueue(app)
    }

    /** Stops a book's transcribing after the piece on its way. What's done is kept. */
    fun cancel(podcastId: Long) {
        _problem.value = null
        change { list -> list.filter { it.podcastId != podcastId } }
    }

    private fun drop(w: Wanted) = change { list -> list.filter { it.chapter.key != w.chapter.key } }

    @Synchronized
    private fun change(f: (List<Wanted>) -> List<Wanted>) {
        _wanted.update(f)
        val a = JSONArray()
        for ((podcast, c) in _wanted.value) {
            a.put(JSONObject().put("podcast", podcast).put("episode", c.episodeId).put("title", c.title).put("start", c.startMs).put("end", c.endMs))
        }
        runCatching { wantedFile.writeText(a.toString()) }.onFailure { Log.w(TAG, "Couldn't save the list of chapters to transcribe", it) }
    }

    private fun readWanted(): List<Wanted> = runCatching {
        val a = JSONArray(wantedFile.takeIf { it.exists() }?.readText() ?: "[]")
        (0 until a.length()).map { i ->
            val o = a.getJSONObject(i)
            Wanted(o.getLong("podcast"), BookChapter(o.getString("episode"), o.getString("title"), o.getLong("start"), o.getLong("end")))
        }
    }.getOrDefault(emptyList())

    // ---- Transcribing ----

    /** Works through [wanted]. Every piece is saved as it arrives, so a stop loses (and pays for) at most one again. */
    suspend fun run(onChapter: suspend (Wanted, left: Int) -> Unit) {
        while (true) {
            val w = wanted.value.firstOrNull() ?: return
            RemoteConfig.require { it.transcribeOn }
            if (!app.sync.canSync) throw IllegalStateException("Sign in (Settings > Sync) to transcribe chapters")
            onChapter(w, wanted.value.size)
            val part = app.db.episodes().getWithPodcast(w.chapter.episodeId)
            if (part != null) transcribe(w, part) // else the book was removed
            drop(w)
        }
    }

    private suspend fun transcribe(w: Wanted, part: EpisodeWithPodcast) {
        val c = w.chapter
        val terms = keyterms(part)
        val query = "piece=1" + terms.joinToString("") { "&keyterm=" + URLEncoder.encode(it, "UTF-8") }
        val done = dao.spans(c.episodeId).map { Stretch(it.startMs, it.endMs) }
        for (gap in BookPlan.missing(done, c.startMs, c.endMs)) {
            var at = gap.startMs
            while (at < gap.endMs) {
                if (wanted.value.none { it.chapter.key == c.key }) return // cancelled
                val piece = withContext(Dispatchers.IO) {
                    BookAudio.cut(app, Uri.parse(part.episode.audioUrl), at, minOf(at + BookPlan.PIECE_MS, gap.endMs))
                }
                if (piece == null || (piece.last && gap.endMs - piece.endMs > ENDS_EARLY_MS)) {
                    if (gap.endMs - (piece?.endMs ?: at) > ENDS_EARLY_MS) {
                        throw ClipAudio.UnreadableException("The book's file ends before this chapter does. Is it a complete copy?")
                    }
                    save(c.episodeId, at, gap.endMs, emptyList())
                    break
                }
                val lines = send(piece, query)
                val final = piece.last || piece.endMs >= gap.endMs
                val next = if (final) gap.endMs else BookPlan.nextStart(lines, at, piece.endMs)
                save(c.episodeId, at, next, if (final) lines else lines.filter { it.startMs < next })
                Log.i(TAG, "Book text \"${c.title}\": ${at / 1000} to ${next / 1000} s, ${lines.size} lines, ${piece.bytes.size / 1024} kB")
                at = next
            }
        }
    }

    private suspend fun save(episodeId: String, fromMs: Long, toMs: Long, lines: List<Segment>) = dao.upsert(
        BookText(episodeId, fromMs, toMs, TranscriptFormat.toJson(lines), TranscriptFormat.plain(lines), System.currentTimeMillis()),
    )

    /** Has [piece] transcribed; the times come back from the start of the part. A server that says it's
     * busy gets one more try. A lost connection doesn't here: Deepgram may have done (and charged for) the work. */
    private suspend fun send(piece: BookAudio.Piece, query: String): List<Segment> {
        var tries = 0
        while (true) {
            try {
                val res = app.sync.supabase.functionWithFile("transcribe", query, piece.type, piece.bytes, readTimeoutMs = 150_000)
                val a = res.optJSONArray("segments") ?: throw IllegalStateException(res.optString("error").ifBlank { "No text came back" })
                return TranscriptFormat.fromJsonArray(a).map { Segment(it.startMs + piece.startMs, it.endMs + piece.startMs, it.text) }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                if (needsServerUpdate(e)) throw IllegalStateException("The \"transcribe\" function in Supabase needs its update first.", e)
                val refused = e is com.earshot.app.data.sync.SupabaseException && (e.status == 429 || e.status == 503)
                if (!refused || ++tries >= 2) throw e
                delay(10_000)
            }
        }
    }

    // ---- What Gemini makes from a chapter ----

    data class ChapterAi(val summary: EpisodeSummary? = null, val people: List<Mention>? = null)

    private fun kindOf(kind: String, c: BookChapter) = "$kind:${c.startMs}"

    fun observeAi(c: BookChapter): Flow<ChapterAi> = app.db.episodeAi().observe(c.episodeId).map { rows ->
        ChapterAi(
            rows.firstOrNull { it.kind == kindOf(AiKinds.SUMMARY, c) }?.let { EpisodeAiStore.parseSummary(it.dataJson, it.model) },
            rows.firstOrNull { it.kind == kindOf(AiKinds.MENTIONS, c) }?.let { EpisodeAiStore.parseMentions(it.dataJson) },
        )
    }

    /** Makes a chapter's summary or who's who ([kind] is one of [AiKinds]) and keeps it on this phone. */
    suspend fun make(c: BookChapter, bookTitle: String, kind: String) {
        val lines = lines(c.episodeId, c.startMs, c.endMs)
        if (lines.isEmpty()) throw IllegalStateException("No words were found in this chapter")
        val res = askServer(c.episodeId, kind, bookTitle, c.title, lines) {}
        val now = System.currentTimeMillis()
        app.db.episodeAi().upsert(EpisodeAi(c.episodeId, kindOf(kind, c), res.getJSONObject("data").toString(), res.optString("model"), now, now))
    }

    /**
     * What she has heard of the book that has text: [parts] are (part, start in the book in ms), [upToMs] how
     * much she has heard, [coveredMs] how much of that has text. Times in [lines] run from the start of the book.
     * [cutAtMs]: earlier lines were left out, because Gemini takes about 4 hours at once; null = none were.
     */
    class Heard(val current: EpisodeWithPodcast, val parts: List<Pair<String, Long>>, val upToMs: Long, val coveredMs: Long, val lines: List<Segment>, val cutAtMs: Long?)

    /** Everything before [positionMs] in part [episodeId], for a recap or a question that gives nothing away. */
    suspend fun heard(episodeId: String, positionMs: Long): Heard? {
        val current = app.db.episodes().getWithPodcast(episodeId) ?: return null
        val offsets = mutableListOf<Pair<String, Long>>()
        val heard = mutableListOf<BookPlan.HeardPart>()
        var at = 0L
        var covered = 0L
        for (p in app.db.episodes().getBookParts(current.episode.podcastId)) {
            val e = p.episode
            offsets += e.id to at
            val until = if (e.id == episodeId) positionMs else e.durationMs
            covered += until - BookPlan.missing(dao.spans(e.id).map { Stretch(it.startMs, it.endMs) }, 0, until).sumOf { it.lengthMs }
            heard += BookPlan.HeardPart(e.id, at, BookPlan.heardUntil(lines(e.id), until))
            if (e.id == episodeId) {
                val lines = BookPlan.heardLines(heard, MAX_CHARS)
                val cut = lines.size < heard.sumOf { it.segments.size }
                return Heard(current, offsets, at + positionMs, covered, lines, lines.firstOrNull()?.startMs?.takeIf { cut })
            }
            at += e.durationMs
        }
        return null
    }

    /** The story so far, or only the [lastMinutes] before her place. */
    suspend fun recap(h: Heard, lastMinutes: Int): EpisodeSummary {
        val from = if (lastMinutes > 0) h.upToMs - lastMinutes * 60_000L else 0L
        val lines = h.lines.filter { it.startMs >= from }
        if (lines.isEmpty()) throw IllegalStateException("The part you've heard has no transcript yet. Transcribe some of its chapters first.")
        val res = askServer(h.current.episode.id, "recap", h.current.podcastTitle, "", lines) {
            put("upToMs", h.upToMs).put("lastMinutes", lastMinutes)
        }
        return EpisodeAiStore.parseSummary(res.getJSONObject("data").toString(), res.optString("model"))
            ?: throw IllegalStateException("The recap wasn't readable. Try again.")
    }

    suspend fun ask(h: Heard, question: String): EpisodeAnswer {
        if (h.lines.isEmpty()) throw IllegalStateException("The part you've heard has no transcript yet. Transcribe some of its chapters first.")
        val res = askServer(h.current.episode.id, "ask", h.current.podcastTitle, "", h.lines) { put("question", question) }
        return EpisodeAiStore.parseAnswer(question, res.getJSONObject("data"), res.optString("model"))
    }

    private suspend fun askServer(
        episodeId: String, kind: String, book: String, chapter: String, lines: List<Segment>, extra: JSONObject.() -> Unit,
    ): JSONObject {
        RemoteConfig.require { it.aiOn }
        if (!app.sync.canSync) throw IllegalStateException("Sign in (Settings > Sync) to use AI features")
        val body = withContext(Dispatchers.Default) {
            val a = JSONArray()
            for (s in lines) a.put(JSONObject().put("s", s.startMs).put("e", s.endMs).put("t", s.text))
            JSONObject().put("episodeId", episodeId).put("kind", kind).put("podcast", book).put("title", chapter).put("segments", a).apply(extra)
        }
        val res = try {
            app.sync.supabase.function("ai", body, readTimeoutMs = 180_000)
        } catch (e: com.earshot.app.data.sync.SupabaseException) {
            if (e.message.orEmpty().contains("This episode has no transcript yet")) {
                throw IllegalStateException("The \"ai\" function in Supabase needs its update first.", e)
            }
            throw e
        }
        if (res.optJSONObject("data") == null) throw IllegalStateException(res.optString("error").ifBlank { "No answer" })
        return res
    }

    companion object {
        private const val TAG = "Earshot"

        /** A file may be a little shorter than its stated length; more than this and it's cut off. */
        private const val ENDS_EARLY_MS = 60_000L

        /** The "ai" function reads 240,000 characters, times included (about 4 hours of a book). */
        private const val MAX_CHARS = 230_000

        /** Worth another try: busy, offline or timed out. A file that can't be read, or no credit left, isn't. */
        fun isBusy(e: Throwable): Boolean = when (e) {
            is com.earshot.app.data.sync.SupabaseException -> e.status == 429 || e.status >= 500
            is ClipAudio.UnreadableException -> false
            else -> e is IOException
        }

        /** The function from before this feature answers a piece of audio with "Send JSON". */
        private fun needsServerUpdate(e: Exception) =
            e is com.earshot.app.data.sync.SupabaseException && e.status == 400 && e.message.orEmpty().contains("Send JSON")
    }
}
