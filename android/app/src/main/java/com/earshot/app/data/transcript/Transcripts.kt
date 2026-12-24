package com.earshot.app.data.transcript

import androidx.core.content.edit
import android.content.Context
import android.net.Uri
import android.util.Base64
import android.util.Log
import com.earshot.app.EarshotApp
import com.earshot.app.data.EpisodeSearch
import com.earshot.app.data.books.Books
import com.earshot.app.data.books.ClipAudio
import com.earshot.app.data.db.Bookmark
import com.earshot.app.data.db.Episode
import com.earshot.app.data.db.EpisodeWithPodcast
import com.earshot.app.data.db.Transcript
import com.earshot.app.data.net.Http
import com.earshot.app.work.BookmarkTitleWorker
import com.earshot.app.work.TranscribeWorker
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.flowOn
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.util.UUID

private const val TAG = "Earshot"

/** A transcript ready to show: segments parsed from storage. */
data class LoadedTranscript(
    val episodeId: String,
    val segments: List<Segment>,
    val timed: Boolean,
    val source: String,
    /** Row 28 (A18): length of the audio it was made from, 0 = unknown. */
    val audioDurationMs: Long = 0,
) {
    fun info() = MarkdownExport.TranscriptInfo(segments, timed, source)
}

/** Where a Gemini transcription has got to. [part] parts of [parts] are done (parts = 0 if unknown). */
sealed interface TranscribeState {
    data object Waiting : TranscribeState
    data class Running(val part: Int, val parts: Int) : TranscribeState
    data class Failed(val message: String) : TranscribeState
}

/** One episode's search matches: segment start times and their text. */
data class TranscriptHit(
    val episodeId: String,
    val title: String,
    val podcastTitle: String,
    val artworkUrl: String?,
    val matches: List<Segment>,
    /** For opening the podcast (phase 7): its id when the episode is in the library, else its feed. */
    val podcastId: Long? = null,
    val feedUrl: String = "",
)

/**
 * Transcripts and bookmarks (phase 6).
 *
 * Transcripts come from the feed (Podcasting 2.0, free; saved in the background for queued, new and
 * played episodes) or from Gemini 3.5 Transcribe, only when asked ([requestTranscription], which runs
 * [TranscribeWorker]). Both are saved in Room and synced through Supabase.
 * Bookmarks keep a moment, the 60 s of transcript before it, and an optional note. A bookmark in an
 * audiobook has no transcript to quote, so the 15 s either side of it are transcribed on their own.
 */
class Transcripts(private val app: EarshotApp) {
    private val dao get() = app.db.transcripts()
    private val bookmarkDao get() = app.db.bookmarks()
    private val episodeDao get() = app.db.episodes()
    private val prefs = app.getSharedPreferences("transcripts", Context.MODE_PRIVATE)
    private val feedLock = Mutex()
    /** One audiobook clip at a time, so the background job never sends one that's already on its way. */
    private val quoteLock = Mutex()

    // ------------------------------------------------------------ reading

    fun observe(episodeId: String): Flow<LoadedTranscript?> =
        (if (Books.isBook(episodeId)) app.db.bookTexts().observe(episodeId).distinctUntilChanged().map(::loadBook)
        else dao.observe(episodeId).distinctUntilChanged().map { it?.let(::load) })
            .flowOn(Dispatchers.Default)

    suspend fun get(episodeId: String): LoadedTranscript? = withContext(Dispatchers.Default) {
        if (Books.isBook(episodeId)) loadBook(app.db.bookTexts().get(episodeId)) else dao.get(episodeId)?.let(::load)
    }

    /** Audiobooks B4: the chapters transcribed so far as one transcript (with holes where there's no text yet). */
    private fun loadBook(rows: List<com.earshot.app.data.db.BookText>): LoadedTranscript? {
        val lines = rows.flatMap { r -> runCatching { TranscriptFormat.fromJson(r.segmentsJson) }.getOrDefault(emptyList()) }
        return if (lines.isEmpty()) null else LoadedTranscript(rows[0].episodeId, lines, timed = true, source = SOURCE_DEEPGRAM)
    }

    /**
     * Phase 19 (A5): the show's usual intro in this episode, learned by comparing its transcript with up to
     * [INTRO_COMPARE] other episodes of the show. Empty without a timed transcript or enough others. Done on the
     * phone; nothing is sent anywhere. Worked out again when the episode's transcript changes.
     */
    fun observeIntro(episodeId: String): Flow<List<com.earshot.app.data.ai.AdSpan>> = observe(episodeId)
        .map { t ->
            if (t == null || !t.timed) return@map emptyList()
            introCache[episodeId]?.takeIf { it.first == t.segments.hashCode() }?.let { return@map it.second }
            val others = dao.othersOfShow(episodeId, INTRO_COMPARE).mapNotNull { load(it)?.segments }
            val found = com.earshot.app.data.ai.RepeatedIntro.find(dao.showOf(episodeId).orEmpty(), t.segments, others)
            // With too few to compare, look again next time: more transcripts may have arrived.
            if (others.size >= com.earshot.app.data.ai.RepeatedIntro.MIN_OTHERS) introCache[episodeId] = t.segments.hashCode() to found
            Log.i(TAG, "Usual intro for $episodeId: compared with ${others.size}, found ${found.joinToString { "${it.startMs}-${it.endMs}" }.ifEmpty { "none" }}")
            found
        }
        .flowOn(Dispatchers.Default)

    private val introCache = java.util.concurrent.ConcurrentHashMap<String, Pair<Int, List<com.earshot.app.data.ai.AdSpan>>>()

    private fun load(t: Transcript): LoadedTranscript? = try {
        LoadedTranscript(t.episodeId, TranscriptFormat.fromJson(t.segmentsJson), t.timed, t.source, t.audioDurationMs)
    } catch (e: Exception) {
        Log.w(TAG, "Unreadable transcript for ${t.episodeId}", e)
        null
    }

    /** Saves a transcript made or fetched on this phone (uploaded by the next sync). */
    suspend fun save(episodeId: String, source: String, segments: List<Segment>, timed: Boolean, audioDurationMs: Long = 0) {
        val json = TranscriptFormat.toJson(segments)
        dao.upsert(
            Transcript(
                episodeId = episodeId,
                source = source,
                timed = timed,
                segmentsJson = json,
                plain = TranscriptFormat.plain(segments),
                dirty = true,
                changedAt = System.currentTimeMillis(),
                audioDurationMs = audioDurationMs,
            ),
        )
        if (timed) titleBookmarksLater(episodeId)
    }

    /** A transcript from another device (not uploaded again). */
    suspend fun applyRemote(episodeId: String, source: String, timed: Boolean, segments: JSONArray, changedAt: Long) {
        val local = dao.get(episodeId)
        if (local != null && local.changedAt >= changedAt) return
        val parsed = TranscriptFormat.fromJsonArray(segments)
        dao.upsert(
            Transcript(
                episodeId = episodeId,
                source = source,
                timed = timed,
                segmentsJson = segments.toString(),
                plain = TranscriptFormat.plain(parsed),
                dirty = false,
                changedAt = changedAt,
                // Row 28 (A18): the length isn't synced; keep this phone's when it's the same transcript coming back.
                audioDurationMs = local?.takeIf { l -> runCatching { TranscriptMatch.sameTranscript(l.source, TranscriptFormat.fromJson(l.segmentsJson), source, parsed) }.getOrDefault(false) }
                    ?.audioDurationMs ?: 0,
            ),
        )
        if (timed) titleBookmarksLater(episodeId)
    }

    // ------------------------------------------------------------ feed transcripts

    /**
     * Fetches and saves the feed's transcript for [episode] if it has one and none is saved yet.
     * Returns true when a transcript is saved now (or already was).
     */
    suspend fun ensureFeedTranscript(episode: Episode): Boolean {
        if (dao.get(episode.id) != null) return true
        val url = episode.transcriptUrl ?: return false
        return feedLock.withLock {
            if (dao.get(episode.id) != null) return@withLock true
            val body = Http.getText(url)
            val parsed = withContext(Dispatchers.Default) { TranscriptFormat.parse(body, episode.transcriptType) }
            if (parsed.segments.isEmpty()) throw IllegalStateException("The feed's transcript is empty")
            save(episode.id, SOURCE_FEED, parsed.segments, parsed.timed)
            Log.i(TAG, "Saved feed transcript for ${episode.title} (${parsed.segments.size} segments)")
            true
        }
    }

    /**
     * Saves feed transcripts for queued, new and played episodes that don't have one yet, a few at a
     * time. A transcript that failed is tried again after 3 days.
     */
    suspend fun fetchMissingFeedTranscripts(limit: Int = 25): Int {
        val now = System.currentTimeMillis()
        var saved = 0
        for (e in dao.missingFeedTranscripts(limit * 2)) {
            if (saved >= limit) break
            val failedAt = prefs.getLong("failed_${e.id}", 0)
            if (now - failedAt < RETRY_FAILED_MS) continue
            try {
                if (ensureFeedTranscript(e)) saved++
            } catch (ex: CancellationException) {
                throw ex
            } catch (ex: Exception) {
                Log.w(TAG, "Couldn't fetch the feed transcript for ${e.title}", ex)
                prefs.edit { putLong("failed_${e.id}", now) }
            }
        }
        if (saved > 0) Log.i(TAG, "Saved $saved feed transcripts")
        return saved
    }

    fun fetchMissingInBackground(reason: String) {
        app.appScope.launch {
            try {
                fetchMissingFeedTranscripts()
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                Log.w(TAG, "Feed transcripts ($reason) failed", e)
            }
        }
    }

    // ------------------------------------------------------------ Gemini

    private val _transcribing = MutableStateFlow<Map<String, TranscribeState>>(emptyMap())
    /** Gemini transcriptions waiting, running or failed, by episode id. */
    val transcribing: StateFlow<Map<String, TranscribeState>> = _transcribing.asStateFlow()

    fun setState(episodeId: String, state: TranscribeState?) {
        _transcribing.update { if (state == null) it - episodeId else it + (episodeId to state) }
    }

    /** Asks for a Gemini transcript of this episode (runs in the background, even if the app closes). */
    fun requestTranscription(episodeId: String) {
        setState(episodeId, TranscribeState.Waiting)
        TranscribeWorker.enqueue(app, episodeId)
    }

    fun cancelTranscription(episodeId: String) {
        TranscribeWorker.cancel(app, episodeId)
        setState(episodeId, null)
    }

    private fun partsFile(episodeId: String) = File(File(app.filesDir, "transcribe").apply { mkdirs() }, "$episodeId.json")

    /**
     * Transcribes [episode] with Deepgram through the "transcribe" Edge Function, then saves it. The
     * function answers in parts (one, with Deepgram); parts already done are kept in a file for a retry.
     */
    suspend fun transcribeWithGemini(episode: Episode, onPart: suspend (done: Int, parts: Int) -> Unit) {
        com.earshot.app.data.RemoteConfig.require { it.transcribeOn } // phase 16 kill switch
        // Audiobooks go a chapter at a time, from the phone (data/books/BookTexts.kt).
        if (Books.isBook(episode.id)) throw IllegalStateException("Pick the chapters to transcribe on the book's page")
        val supabase = app.sync.supabase
        if (!app.sync.canSync) throw IllegalStateException("Sign in (Settings > Sync) to transcribe episodes")
        // Own transcript: replacing one already saved (usually the feed's) means its ads are found again after.
        val replacing = dao.get(episode.id) != null
        val file = partsFile(episode.id)
        val saved = withContext(Dispatchers.IO) { if (file.exists()) runCatching { JSONObject(file.readText()) }.getOrNull() else null }
        val segments = JSONArray()
        var part = 0
        // Parts saved by the first (Gemini) build are ignored: they used a different engine.
        if (saved != null && saved.optString("audioUrl") == episode.audioUrl && saved.optString("engine") == SOURCE_DEEPGRAM) {
            val s = saved.optJSONArray("segments") ?: JSONArray()
            for (i in 0 until s.length()) segments.put(s.get(i))
            part = saved.optInt("next", 0)
        }
        var parts = 1 // Deepgram does the whole episode in one call; the function says if there are more
        // Row 28 (A18): the length of the audio Deepgram heard ("endMs" of its answer).
        var audioMs = saved?.takeIf { part > 0 }?.optLong("audioMs", 0L) ?: 0L
        // Row 33 (E1): the show's Names and terms go to Deepgram as key terms, so names come out spelt right.
        val keyterms = runCatching { app.podcastTerms.keytermsFor(episode) }.getOrDefault(emptyList())
        onPart(part, parts)
        while (true) {
            val res = supabase.function(
                "transcribe",
                JSONObject()
                    .put("audioUrl", episode.audioUrl)
                    .put("mimeType", episode.mimeType ?: JSONObject.NULL)
                    .put("durationMs", episode.durationMs)
                    .put("part", part)
                    .put("keyterms", JSONArray(keyterms)),
                readTimeoutMs = 240_000,
            )
            val got = res.optJSONArray("segments") ?: JSONArray()
            if (part == 0) audioMs = res.optLong("endMs", 0L).coerceAtLeast(0L)
            for (i in 0 until got.length()) segments.put(got.get(i))
            val reported = res.optInt("parts", 0)
            if (reported > 0) parts = reported
            part++
            val done = res.optBoolean("done", false)
            withContext(Dispatchers.IO) {
                file.writeText(JSONObject().put("audioUrl", episode.audioUrl).put("engine", SOURCE_DEEPGRAM).put("next", part).put("audioMs", audioMs).put("segments", segments).toString())
            }
            onPart(part, if (done) part else maxOf(parts, part + 1))
            if (done) break
            if (part > 200) throw IllegalStateException("The episode seems endless; stopped after 200 parts")
        }
        val list = TranscriptFormat.fromJsonArray(segments)
        if (list.isEmpty()) throw IllegalStateException("No speech was found in this episode")
        save(episode.id, SOURCE_DEEPGRAM, list, timed = true, audioDurationMs = audioMs)
        withContext(Dispatchers.IO) { file.delete() }
        Log.i(TAG, "Deepgram transcript saved for ${episode.title}: ${list.size} segments in $part parts")
        app.sync.request("transcript")
        if (replacing) {
            setState(episode.id, null) // the transcript is done; the AI panel shows the ads being found
            val podcastTitle = episodeDao.getWithPodcast(episode.id)?.podcastTitle.orEmpty()
            app.ai.remakeAfterNewTranscript(episode, podcastTitle)
        }
    }

    // ------------------------------------------------------------ search

    /** Search across every saved transcript (words in any order; "quoted phrases" as written). */
    suspend fun search(query: String, maxEpisodes: Int = 50): List<TranscriptHit> = withContext(Dispatchers.Default) {
        val terms = EpisodeSearch.terms(query.replace('’', '\'').replace('‘', '\'').replace('“', '"').replace('”', '"'))
        if (terms.isEmpty()) return@withContext emptyList()
        val sorted = terms.sortedByDescending { it.length }
        val like = (sorted.take(6) + List(6) { "" }).take(6).map { it.replace("\\", "").replace("%", "").replace("_", "") }
        val rows = dao.search(like[0], like[1], like[2], like[3], like[4], like[5], maxEpisodes * 2)
        val bookmarksByEpisode = bookmarkDao.getAll().associateBy { it.episodeId }
        val out = mutableListOf<TranscriptHit>()
        for (t in rows) {
            if (out.size >= maxEpisodes) break
            val loaded = load(t) ?: continue
            val idx = TranscriptFormat.matchingSegments(loaded.segments, terms)
            if (idx.isEmpty()) continue
            val ep = episodeDao.getWithPodcast(t.episodeId)
            val b = bookmarksByEpisode[t.episodeId]
            val title = ep?.episode?.title ?: b?.episodeTitle ?: continue
            out += TranscriptHit(
                episodeId = t.episodeId,
                title = title,
                podcastTitle = ep?.podcastTitle ?: b?.podcastTitle.orEmpty(),
                artworkUrl = ep?.artworkUrl ?: b?.imageUrl,
                matches = idx.take(20).map { loaded.segments[it] },
                podcastId = ep?.episode?.podcastId,
                feedUrl = b?.feedUrl.orEmpty(),
            )
        }
        // Audiobooks B4: the chapters that have text, one result per file.
        val pieces = app.db.bookTexts().search(like[0], like[1], like[2], like[3], like[4], like[5], 200)
        for ((id, rows) in pieces.groupBy { it.episodeId }) {
            if (out.size >= maxEpisodes) break
            val lines = loadBook(rows)?.segments ?: continue
            val idx = TranscriptFormat.matchingSegments(lines, terms)
            if (idx.isEmpty()) continue
            val ep = episodeDao.getWithPodcast(id) ?: continue // the book was removed
            out += TranscriptHit(id, ep.episode.title, ep.podcastTitle, ep.artworkUrl, idx.take(20).map { lines[it] }, ep.episode.podcastId)
        }
        out
    }

    // ------------------------------------------------------------ bookmarks

    fun observeBookmarks(): Flow<List<Bookmark>> = bookmarkDao.observeAll()
    fun observeBookmarks(episodeId: String): Flow<List<Bookmark>> = bookmarkDao.observeForEpisode(episodeId)
    suspend fun bookmarksFor(episodeId: String) = bookmarkDao.getForEpisode(episodeId)
    suspend fun allBookmarks() = bookmarkDao.getAll()

    /**
     * Bookmarks [positionMs] in an episode: the quote runs from 60 s before to 5 s after. Also fetches
     * the feed's transcript (free) if there is one and it isn't saved yet. In an audiobook it runs from
     * 15 s before to 15 s after, and those 30 s are transcribed (see [transcribeQuote]).
     */
    suspend fun addBookmark(episodeId: String, positionMs: Long): Bookmark? {
        val ep = episodeDao.getWithPodcast(episodeId) ?: return null
        val podcast = app.repository.podcasts.get(ep.episode.podcastId)
        val now = System.currentTimeMillis()
        val pos = positionMs.coerceAtLeast(0)
        val book = Books.isBook(episodeId)
        val b = Bookmark(
            id = UUID.randomUUID().toString(),
            episodeId = episodeId,
            feedUrl = podcast?.feedUrl.orEmpty(),
            episodeTitle = ep.episode.title,
            podcastTitle = ep.podcastTitle,
            imageUrl = ep.artworkUrl,
            audioUrl = ep.episode.audioUrl,
            positionMs = pos,
            startMs = (pos - if (book) BOOK_QUOTE_BEFORE_MS else QUOTE_BEFORE_MS).coerceAtLeast(0),
            endMs = pos + if (book) BOOK_QUOTE_AFTER_MS else QUOTE_AFTER_MS,
            createdAt = now,
            dirty = true,
            changedAt = now,
        )
        bookmarkDao.upsert(b)
        if (book) {
            quoteBookLater(b)
            return b
        }
        app.appScope.launch {
            try {
                ensureFeedTranscript(ep.episode)
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                Log.w(TAG, "Couldn't fetch the feed transcript after bookmarking", e)
            }
            // Phase 13: a short title from the passage, when there's a timed transcript to read it from.
            // Phase 14: if that fails (Gemini busy, no network), the background job tries again; if
            // there's no timed transcript yet, it runs when one arrives (see save / applyRemote).
            try {
                autoTitle(b, force = false)
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                Log.w(TAG, "Couldn't title the bookmark, trying again in the background", e)
                BookmarkTitleWorker.enqueue(app)
            }
        }
        return b
    }

    /**
     * Transcribes and titles an audiobook bookmark now, in the background. Whatever doesn't work (no
     * network, Deepgram or Gemini busy) is left to [BookmarkTitleWorker].
     */
    private fun quoteBookLater(b: Bookmark) {
        app.appScope.launch {
            try {
                if (transcribeQuote(b)) bookmarkDao.get(b.id)?.let { autoTitle(it, force = false) }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                Log.w(TAG, "Couldn't get the text of the audiobook bookmark, trying again in the background", e)
                BookmarkTitleWorker.enqueue(app)
            }
        }
    }

    /**
     * Has the stretch of an audiobook bookmark transcribed and saves the words with the bookmark. The
     * phone cuts those seconds out of the book's file ([ClipAudio]) and sends only them. Returns false
     * when there's nothing to do or it can't be done now (signed out, or transcribing switched off).
     */
    private suspend fun transcribeQuote(bookmark: Bookmark): Boolean = quoteLock.withLock {
        val b = bookmarkDao.get(bookmark.id) ?: return@withLock false // it may have changed while waiting
        if (b.deleted || b.quote != null || !Books.isBook(b.episodeId)) return@withLock false
        // B4: in a transcribed chapter the words are already here, so nothing needs sending.
        if (app.bookTexts.hasAll(b.episodeId, b.startMs, b.endMs)) {
            val here = TranscriptFormat.quote(app.bookTexts.lines(b.episodeId), true, b.startMs, b.endMs).orEmpty()
            return@withLock bookmarkDao.setQuote(b.id, b.startMs, b.endMs, here, System.currentTimeMillis()) > 0
        }
        if (!app.sync.canSync || !com.earshot.app.data.RemoteConfig.current.transcribeOn) return@withLock false
        val file = episodeDao.getWithPodcast(b.episodeId)?.episode?.audioUrl ?: b.audioUrl
            ?: throw IllegalStateException("The book's file isn't known any more")
        val end = b.endMs.coerceAtMost(b.startMs + BOOK_QUOTE_MAX_MS)
        val wav = withContext(Dispatchers.IO) { ClipAudio.wav(app, Uri.parse(file), b.startMs, end) }
        val body = withContext(Dispatchers.Default) { JSONObject().put("clipBase64", Base64.encodeToString(wav, Base64.NO_WRAP)) }
        val res = app.sync.supabase.function("transcribe", body, readTimeoutMs = 90_000)
        if (!res.has("text")) throw IllegalStateException(res.optString("error").ifBlank { "No text came back" })
        val text = res.getString("text").trim()
        Log.i(TAG, "Audiobook bookmark ${b.id}: ${text.length} characters from ${(end - b.startMs) / 1000} s")
        bookmarkDao.setQuote(b.id, b.startMs, b.endMs, text, System.currentTimeMillis()) > 0
    }

    /**
     * Phase 13: asks the "ai" function for a short title for [b]'s passage and saves it. Needs a
     * sign-in and a timed transcript; returns null (or, when [force], throws) without them.
     * Without [force], a bookmark that already has a title keeps it.
     */
    suspend fun autoTitle(b: Bookmark, force: Boolean): String? {
        if (!force && !b.title.isNullOrBlank()) return b.title
        if (!com.earshot.app.data.RemoteConfig.current.aiOn) { // phase 16 kill switch
            if (force) throw com.earshot.app.data.FeaturePausedException(com.earshot.app.data.RemoteConfig.current.pausedMessage)
            return null
        }
        if (!app.sync.canSync) {
            if (force) throw IllegalStateException("Sign in (Settings > Sync) to make titles")
            return null
        }
        val ask = JSONObject()
            .put("episodeId", b.episodeId)
            .put("kind", "title")
            .put("startMs", b.startMs)
            .put("endMs", b.endMs)
            .put("title", b.episodeTitle)
            .put("podcast", b.podcastTitle)
        if (Books.isBook(b.episodeId)) {
            // The server has no transcript of a book, so the bookmark's own words go along.
            if (b.quote.isNullOrBlank()) {
                if (force) throw IllegalStateException("This bookmark has no text to make a title from yet")
                return null
            }
            ask.put("passage", b.quote)
        } else {
            val t = dao.get(b.episodeId)
            if (t == null || !t.timed) {
                if (force) throw IllegalStateException("This episode needs a timed transcript first (Transcript, then Transcribe)")
                return null
            }
            if (t.dirty) app.sync.sync("bookmark title")
        }
        val res = app.sync.supabase.function("ai", ask)
        val title = res.optJSONObject("data")?.optString("title")?.trim().orEmpty()
        Log.i(TAG, "Bookmark title for ${b.id}: ${title.ifEmpty { "(none) " + res.toString().take(300) }}")
        if (title.isEmpty()) throw IllegalStateException(res.optString("error").ifBlank { "No title came back" })
        val cur = bookmarkDao.get(b.id) ?: return null
        if (cur.deleted) return null
        bookmarkDao.upsert(cur.copy(title = title, dirty = true, changedAt = System.currentTimeMillis()))
        return title
    }

    /**
     * Phase 14: when a timed transcript arrives for [episodeId] (fetched, transcribed or synced) and
     * it has untitled bookmarks, titles them in the background.
     */
    private suspend fun titleBookmarksLater(episodeId: String) {
        if (!app.sync.canSync) return
        if (bookmarkDao.untitledCount(episodeId) > 0) BookmarkTitleWorker.enqueue(app)
    }

    /** What [titleUntitled] did: titles made, failures worth another try soon, failures that aren't. */
    data class TitleRun(val titled: Int, val retryable: Int, val failed: Int)

    /**
     * Phase 14: titles every untitled bookmark that has a timed transcript, up to [limit]. A bookmark
     * whose title failed for good (for example no transcript text at that moment) isn't tried again
     * until its transcript changes. Busy or offline failures count as retryable.
     * Audiobook bookmarks still without their words are transcribed first.
     */
    suspend fun titleUntitled(limit: Int = 20): TitleRun {
        if (!app.sync.canSync) return TitleRun(0, 0, 0)
        var titled = 0
        var retryable = 0
        var failed = 0
        for (b in bookmarkDao.booksWithoutQuote(limit)) {
            try {
                transcribeQuote(b)
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                // Anything else (say, the book's file was moved) gets another look at the next refresh.
                Log.w(TAG, "No text for audiobook bookmark ${b.id} yet: ${e.message}")
                if (isRetryable(e)) retryable++
                // Offline, busy, or a server without the clip update ("... audioUrl"): the rest would fail
                // the same way, so don't upload them all to find out.
                if (isRetryable(e) || e.message.orEmpty().contains("audioUrl")) break
            }
        }
        for (b in bookmarkDao.untitledWithQuote(limit) + bookmarkDao.untitledWithTranscript(limit * 2)) {
            if (titled + retryable + failed >= limit) break
            // What the title is made from: a failed one is tried again only once this changes.
            val stamp = b.quote?.hashCode()?.toLong() ?: dao.get(b.episodeId)?.changedAt ?: continue
            if (prefs.getLong("title_failed_${b.id}", -1) == stamp) continue
            try {
                if (autoTitle(b, force = false) != null) titled++
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                if (isRetryable(e)) {
                    retryable++
                    Log.w(TAG, "Bookmark title for ${b.id} failed, will try again: ${e.message}")
                } else {
                    failed++
                    prefs.edit { putLong("title_failed_${b.id}", stamp) }
                    Log.w(TAG, "Bookmark title for ${b.id} failed: ${e.message}")
                }
            }
        }
        if (titled + retryable + failed > 0) Log.i(TAG, "Bookmark titles: $titled made, $retryable to retry, $failed failed")
        return TitleRun(titled, retryable, failed)
    }

    /** Busy (429, 5xx), timeouts and network trouble are worth another go; a 400 (no text there) isn't. */
    private fun isRetryable(e: Exception): Boolean {
        if (e is com.earshot.app.data.sync.SupabaseException) {
            // "no transcript yet" means the server hasn't got this phone's transcript (sync pending).
            return e.status == 429 || e.status >= 500 || e.status == 401 ||
                e.message.orEmpty().contains("no transcript yet", ignoreCase = true)
        }
        if (e is ClipAudio.UnreadableException) return false
        if (e is java.io.IOException) return true
        val m = e.message.orEmpty()
        return m.contains("No title came back") || m.contains("Try again", ignoreCase = true)
    }

    /**
     * Saves an edited bookmark. [b] may have been opened before its title or text arrived, so those are
     * kept. An audiobook bookmark whose stretch changed is transcribed again.
     */
    suspend fun updateBookmark(b: Bookmark) {
        val cur = bookmarkDao.get(b.id)
        val sameStretch = cur == null || (cur.startMs == b.startMs && cur.endMs == b.endMs)
        val saved = b.copy(
            title = b.title ?: cur?.title,
            // A book this phone doesn't have can't be transcribed again here, so its words stay.
            quote = if (sameStretch || Books.keyOfRemote(b.episodeId) != null) b.quote ?: cur?.quote else null,
            dirty = true,
            changedAt = System.currentTimeMillis(),
        )
        bookmarkDao.upsert(saved)
        if (!saved.deleted && saved.quote == null && Books.isBook(saved.episodeId)) quoteBookLater(saved)
    }

    suspend fun deleteBookmark(b: Bookmark) {
        bookmarkDao.upsert(b.copy(deleted = true, dirty = true, changedAt = System.currentTimeMillis()))
    }

    /** What an export needs about an episode, from the library or (if it's gone) the bookmark. */
    suspend fun episodeInfo(episodeId: String): MarkdownExport.EpisodeInfo? {
        episodeDao.getWithPodcast(episodeId)?.let { return infoOf(it) }
        val b = bookmarkDao.getForEpisode(episodeId).firstOrNull() ?: return null
        return MarkdownExport.EpisodeInfo(episodeId, b.episodeTitle, b.podcastTitle, b.audioUrl)
    }

    fun infoOf(e: EpisodeWithPodcast) =
        MarkdownExport.EpisodeInfo(e.episode.id, e.episode.title, e.podcastTitle, e.episode.audioUrl, e.episode.pubDate)

    suspend fun exportEpisodeBookmarks(episodeId: String): Pair<String, String>? {
        val info = episodeInfo(episodeId) ?: return null
        val md = MarkdownExport.episodeBookmarks(info, bookmarkDao.getForEpisode(episodeId), get(episodeId)?.info())
        return MarkdownExport.fileName("${info.title} bookmarks") to md
    }

    suspend fun exportTranscript(episodeId: String): Pair<String, String>? {
        val info = episodeInfo(episodeId) ?: return null
        val t = get(episodeId) ?: return null
        val md = MarkdownExport.fullTranscript(info, t.info(), bookmarkDao.getForEpisode(episodeId))
        return MarkdownExport.fileName("${info.title} transcript") to md
    }

    suspend fun exportAllBookmarks(): Pair<String, String> {
        val all = bookmarkDao.getAll() // newest first
        val groups = all.groupBy { it.episodeId }.map { (id, list) ->
            val info = episodeDao.getWithPodcast(id)?.let(::infoOf)
                ?: list.first().let { MarkdownExport.EpisodeInfo(id, it.episodeTitle, it.podcastTitle, it.audioUrl) }
            Triple(info, list, get(id)?.info())
        }
        return MarkdownExport.fileName("Earshot bookmarks") to MarkdownExport.allBookmarks(groups, System.currentTimeMillis())
    }

    companion object {
        const val SOURCE_FEED = "feed"
        const val SOURCE_GEMINI = "gemini" // earlier transcripts (phase 6 first build)
        const val SOURCE_DEEPGRAM = "deepgram"

        /** Where a transcript came from, for the transcript page. */
        /** Phase 19 (A5): how many other episodes the usual intro is learned from. */
        private const val INTRO_COMPARE = 12 // enough to hold two more bonus or weekly episodes between the regular ones

        fun sourceLabel(source: String) = when (source) {
            SOURCE_DEEPGRAM -> "Transcribed by Deepgram"
            SOURCE_GEMINI -> "Transcribed by Gemini"
            else -> "From the podcast's feed"
        }
        const val QUOTE_BEFORE_MS = 60_000L
        const val QUOTE_AFTER_MS = 5_000L

        /** Audiobooks (Serena, 2026-12-23): 15 s before the bookmark through 15 s after it. */
        const val BOOK_QUOTE_BEFORE_MS = 15_000L
        const val BOOK_QUOTE_AFTER_MS = 15_000L
        /** The longest stretch of a book one bookmark can have transcribed. */
        const val BOOK_QUOTE_MAX_MS = 3 * 60_000L
        const val PART_MS = 15 * 60 * 1000L
        private const val RETRY_FAILED_MS = 3L * 24 * 60 * 60 * 1000
    }
}
