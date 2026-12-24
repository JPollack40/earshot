package com.earshot.app.data.ai

import android.util.Log
import com.earshot.app.EarshotApp
import com.earshot.app.data.db.Episode
import com.earshot.app.data.db.EpisodeAi
import com.earshot.app.data.feed.Chapter
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.withContext
import org.json.JSONArray
import org.json.JSONObject

/** What has been made for one episode so far (each part null until made). */
data class EpisodeAiState(
    val chapters: List<Chapter>? = null,
    val summary: EpisodeSummary? = null,
    val ads: List<AdSpan>? = null,
    val mentions: List<Mention>? = null,
    /** Phase 19 (A6): what the episode was checked for, and where it comes up. */
    val topics: MutedTopics.Result? = null,
    /** Phase 19 (A7): the preview's passages: made from the transcript, else the feed's own clips. */
    val highlights: List<Highlight>? = null,
    /** True when [highlights] are the feed's own clips. */
    val highlightsFromFeed: Boolean = false,
)

/**
 * Phase 11: chapters, summaries and ad spans made from an episode's transcript by the "ai" edge
 * function (Gemini). The function saves each result on the server (public.episode_ai) and sync
 * brings it to the other devices; this phone also keeps it in Room (table episode_ai).
 */
class EpisodeAiStore(private val app: EarshotApp) {
    private val dao get() = app.db.episodeAi()

    /** Kinds being made right now, as "episodeId|kind", so buttons can show progress. */
    private val _running = MutableStateFlow<Set<String>>(emptySet())
    val running: StateFlow<Set<String>> = _running.asStateFlow()

    /** Row 39 (J2): the ads she marked herself (lab) join the found ads. */
    fun observe(episodeId: String): Flow<EpisodeAiState> =
        dao.observe(episodeId).combine(com.earshot.app.data.labs.AdQuestions.markedAds(app)) { rows, marked ->
            val s = stateOf(rows)
            s.copy(ads = com.earshot.app.data.labs.AdQuestions.merge(s.ads, marked.filter { it.episodeId == episodeId }))
        }

    suspend fun ads(episodeId: String): List<AdSpan> = dao.get(episodeId, AiKinds.ADS)?.let { parseAds(it.dataJson) }.orEmpty()

    /** Phase 19 (A6): what the episode was checked for and where it comes up; null = not checked. */
    suspend fun topics(episodeId: String): MutedTopics.Result? = dao.get(episodeId, AiKinds.TOPICS)?.let { parseTopics(it.dataJson) }

    /** Phase 19 (A7): the preview's passages, made or the feed's own clips; empty when there are none yet. */
    suspend fun highlights(episodeId: String): List<Highlight> =
        dao.get(episodeId, AiKinds.HIGHLIGHTS)?.let { parseHighlights(it.dataJson) }?.ifEmpty { null }
            ?: dao.get(episodeId, AiKinds.SOUNDBITES)?.let { parseHighlights(it.dataJson) }.orEmpty()

    /** Generated chapters (the chapter loader's last resort). */
    suspend fun chapters(episodeId: String): List<Chapter> =
        dao.get(episodeId, AiKinds.CHAPTERS)?.let { parseChapters(it.dataJson) }.orEmpty()

    /**
     * Asks the server to make [kind] for [episode] and saves the answer. The transcript is synced
     * first, because the function reads the copy on the server. Throws with a readable message.
     */
    suspend fun generate(episode: Episode, podcastTitle: String, kind: String) {
        // Phase 16: Serena's kill switch says so instead of the feature vanishing.
        com.earshot.app.data.RemoteConfig.require { if (kind == AiKinds.ADS) it.adFindingOn else it.aiOn }
        if (!app.sync.canSync) throw IllegalStateException("Sign in (Settings > Sync) to use AI features")
        val t = app.db.transcripts().get(episode.id)
            ?: throw IllegalStateException("Get a transcript first (Transcript, then Transcribe)")
        if (!t.timed) throw IllegalStateException("This transcript has no timings. Transcribe the episode instead.")
        val key = "${episode.id}|$kind"
        _running.value = _running.value + key
        try {
            if (t.dirty) app.sync.sync("ai")
            val res = app.sync.supabase.function(
                "ai",
                JSONObject()
                    .put("episodeId", episode.id)
                    .put("kind", kind)
                    .put("title", episode.title)
                    .put("podcast", podcastTitle)
                    .apply { if (kind == AiKinds.TOPICS) put("topics", JSONArray(com.earshot.app.data.Settings.mutedTopics(app).value)) },
                readTimeoutMs = 180_000,
            )
            val data = res.optJSONObject("data") ?: throw IllegalStateException(res.optString("error").ifBlank { "No answer" })
            val now = System.currentTimeMillis()
            dao.upsert(EpisodeAi(episode.id, kind, data.toString(), res.optString("model"), now, now))
            if (kind == AiKinds.CHAPTERS) app.chapters.invalidate(episode.id)
            Log.i(TAG, "Made $kind for ${episode.title} (${res.optString("model")}, saved=${res.optBoolean("saved")})")
        } finally {
            _running.value = _running.value - key
        }
    }

    /**
     * Phase 13: "Ask about this episode". The answer comes from the transcript on the server (synced
     * first if needed) and isn't saved. Throws with a readable message.
     */
    suspend fun ask(episode: Episode, podcastTitle: String, question: String): EpisodeAnswer {
        com.earshot.app.data.RemoteConfig.require { it.aiOn }
        if (!app.sync.canSync) throw IllegalStateException("Sign in (Settings > Sync) to use AI features")
        val t = app.db.transcripts().get(episode.id)
            ?: throw IllegalStateException("Get a transcript first (Transcript, then Transcribe)")
        if (!t.timed) throw IllegalStateException("This transcript has no timings. Transcribe the episode instead.")
        if (t.dirty) app.sync.sync("ai")
        val res = app.sync.supabase.function(
            "ai",
            JSONObject()
                .put("episodeId", episode.id)
                .put("kind", "ask")
                .put("question", question)
                .put("title", episode.title)
                .put("podcast", podcastTitle),
            readTimeoutMs = 180_000,
        )
        val data = res.optJSONObject("data") ?: throw IllegalStateException(res.optString("error").ifBlank { "No answer" })
        return parseAnswer(question, data, res.optString("model"))
    }

    /**
     * Phase 19 (A2): "Catch me up": a recap of the episode up to [upToMs] (no spoilers), or of only the
     * [lastMinutes] before it. Not saved: it depends on where you are.
     */
    suspend fun recap(episode: Episode, podcastTitle: String, upToMs: Long, lastMinutes: Int = 0): EpisodeSummary {
        com.earshot.app.data.RemoteConfig.require { it.aiOn }
        if (!app.sync.canSync) throw IllegalStateException("Sign in (Settings > Sync) to use AI features")
        val t = app.db.transcripts().get(episode.id)
            ?: throw IllegalStateException("Get a transcript first (Transcript, then Transcribe)")
        if (!t.timed) throw IllegalStateException("This transcript has no timings. Transcribe the episode instead.")
        if (t.dirty) app.sync.sync("ai")
        val res = app.sync.supabase.function(
            "ai",
            JSONObject()
                .put("episodeId", episode.id)
                .put("kind", "recap")
                .put("upToMs", upToMs)
                .put("lastMinutes", lastMinutes)
                .put("title", episode.title)
                .put("podcast", podcastTitle),
            readTimeoutMs = 180_000,
        )
        val data = res.optJSONObject("data") ?: throw IllegalStateException(res.optString("error").ifBlank { "No recap" })
        val a = data.optJSONArray("points") ?: JSONArray()
        val points = (0 until a.length()).mapNotNull { i ->
            val q = a.optJSONObject(i) ?: return@mapNotNull null
            SummaryPoint(q.optLong("at"), q.optString("text").trim()).takeIf { it.text.isNotEmpty() }
        }
        return EpisodeSummary(data.optString("summary").trim(), points, res.optString("model"))
    }

    /**
     * Phase 18: "Describe a playlist in words": a name and smart-playlist filters from a sentence, for the
     * playlist editor to show before saving. [podcasts] are (feed address, title) of the library.
     */
    suspend fun describePlaylist(description: String, podcasts: List<Pair<String, String>>): Pair<String, com.earshot.app.data.PlaylistFilters> {
        com.earshot.app.data.RemoteConfig.require { it.aiOn }
        if (!app.sync.canSync) throw IllegalStateException("Sign in (Settings > Sync) to use AI features")
        val list = JSONArray()
        podcasts.forEach { (feed, title) -> list.put(JSONObject().put("feed", feed).put("title", title)) }
        val res = app.sync.supabase.function(
            "ai",
            JSONObject().put("kind", "playlist").put("description", description).put("podcasts", list),
            readTimeoutMs = 90_000,
        )
        val data = res.optJSONObject("data") ?: throw IllegalStateException(res.optString("error").ifBlank { "No playlist" })
        val known = podcasts.map { it.first }.toSet()
        val f = com.earshot.app.data.PlaylistJson.parse(data.optJSONObject("filters") ?: JSONObject())
        return data.optString("name").ifBlank { "Playlist" } to f.copy(podcasts = f.podcasts.filter { it in known })
    }

    /**
     * Own transcript: after a Deepgram transcript replaces an older one (usually the feed's, which can
     * leave out the ads and has timings from before the ads were inserted), finds the ads again, and
     * makes the chapters and summary again when they had been made from the old transcript. Each kind
     * that fails is logged and the rest carry on.
     */
    suspend fun remakeAfterNewTranscript(episode: Episode, podcastTitle: String) {
        val kinds = buildList {
            add(AiKinds.ADS)
            if (dao.get(episode.id, AiKinds.CHAPTERS) != null) add(AiKinds.CHAPTERS)
            if (dao.get(episode.id, AiKinds.SUMMARY) != null) add(AiKinds.SUMMARY)
            if (dao.get(episode.id, AiKinds.MENTIONS) != null) add(AiKinds.MENTIONS)
            if (dao.get(episode.id, AiKinds.TOPICS) != null && com.earshot.app.data.Settings.mutedTopics(app).value.isNotEmpty()) add(AiKinds.TOPICS)
            if (dao.get(episode.id, AiKinds.HIGHLIGHTS) != null) add(AiKinds.HIGHLIGHTS)
        }
        for (kind in kinds) {
            try {
                generate(episode, podcastTitle, kind)
            } catch (e: kotlinx.coroutines.CancellationException) {
                throw e
            } catch (e: Exception) {
                Log.w(TAG, "Couldn't make $kind again for ${episode.title}: ${e.message}")
            }
        }
    }

    /** A row from sync (public.episode_ai). Newer rows win. */
    suspend fun applyRemote(o: JSONObject) {
        val episodeId = o.getString("episode_id")
        val kind = o.getString("kind")
        val changedAt = o.optLong("changed_at")
        val mine = dao.get(episodeId, kind)
        if (mine != null && mine.changedAt >= changedAt) return
        val data = o.optJSONObject("data") ?: return
        dao.upsert(EpisodeAi(episodeId, kind, data.toString(), o.optString("model"), o.optLong("created_at"), changedAt))
        if (kind == AiKinds.CHAPTERS) app.chapters.invalidate(episodeId)
    }

    private suspend fun stateOf(rows: List<EpisodeAi>): EpisodeAiState = withContext(Dispatchers.Default) {
        var s = EpisodeAiState()
        for (r in rows) {
            s = when (r.kind) {
                AiKinds.CHAPTERS -> s.copy(chapters = parseChapters(r.dataJson))
                AiKinds.SUMMARY -> s.copy(summary = parseSummary(r.dataJson, r.model))
                AiKinds.ADS -> s.copy(ads = parseAds(r.dataJson))
                AiKinds.MENTIONS -> s.copy(mentions = parseMentions(r.dataJson))
                AiKinds.TOPICS -> s.copy(topics = parseTopics(r.dataJson))
                AiKinds.HIGHLIGHTS -> parseHighlights(r.dataJson).let { if (it.isEmpty()) s else s.copy(highlights = it, highlightsFromFeed = false) }
                AiKinds.SOUNDBITES -> if (s.highlights != null) s else parseHighlights(r.dataJson).let { if (it.isEmpty()) s else s.copy(highlights = it, highlightsFromFeed = true) }
                else -> s
            }
        }
        // Phase 14: without Find ads, the ad breaks in generated chapters count as found ads.
        if (s.ads == null && s.chapters != null) s = s.copy(ads = AdSkip.fromChapters(s.chapters.map { it.startMs to it.title }))
        s
    }

    companion object {
        private const val TAG = "EpisodeAi"

        fun parseChapters(json: String): List<Chapter> = runCatching {
            val a = JSONObject(json).optJSONArray("chapters") ?: JSONArray()
            (0 until a.length()).mapNotNull { i ->
                val o = a.optJSONObject(i) ?: return@mapNotNull null
                val title = o.optString("title").trim()
                if (title.isEmpty()) null else Chapter(startMs = o.optLong("start"), title = title, imageUrl = null, generated = true)
            }.sortedBy { it.startMs }
        }.getOrDefault(emptyList())

        fun parseSummary(json: String, model: String): EpisodeSummary? = runCatching {
            val o = JSONObject(json)
            val a = o.optJSONArray("points") ?: JSONArray()
            val points = (0 until a.length()).mapNotNull { i ->
                val p = a.optJSONObject(i) ?: return@mapNotNull null
                SummaryPoint(p.optLong("at"), p.optString("text").trim()).takeIf { it.text.isNotEmpty() }
            }
            EpisodeSummary(o.optString("summary").trim(), points, model)
        }.getOrNull()

        fun parseAnswer(question: String, data: JSONObject, model: String): EpisodeAnswer {
            val a = data.optJSONArray("quotes") ?: JSONArray()
            val quotes = (0 until a.length()).mapNotNull { i ->
                val q = a.optJSONObject(i) ?: return@mapNotNull null
                val found = if (q.opt("found") is Boolean) q.getBoolean("found") else null
                AnswerQuote(q.optLong("at"), q.optString("text").trim(), found).takeIf { it.text.isNotEmpty() }
            }
            return EpisodeAnswer(question, data.optString("answer").trim(), quotes, model)
        }

        fun parseMentions(json: String): List<Mention> = runCatching {
            val a = JSONObject(json).optJSONArray("mentions") ?: JSONArray()
            (0 until a.length()).mapNotNull { i ->
                val o = a.optJSONObject(i) ?: return@mapNotNull null
                val name = o.optString("name").trim()
                if (name.isEmpty()) null else Mention(o.optLong("at"), name, o.optString("type").ifBlank { "other" }, o.optString("note").trim())
            }.sortedBy { it.atMs }
        }.getOrDefault(emptyList())

        fun parseTopics(json: String): MutedTopics.Result? = runCatching {
            val o = JSONObject(json)
            val asked = o.optJSONArray("asked") ?: JSONArray()
            val a = o.optJSONArray("topics") ?: JSONArray()
            MutedTopics.Result(
                (0 until asked.length()).map { asked.optString(it) }.filter { it.isNotBlank() },
                (0 until a.length()).mapNotNull { i ->
                    val t = a.optJSONObject(i) ?: return@mapNotNull null
                    val s = t.optLong("start")
                    val e = t.optLong("end")
                    val label = t.optString("label").trim()
                    if (e > s && label.isNotEmpty()) AdSpan(s, e, label, AdSpan.TOPIC) else null
                }.sortedBy { it.startMs },
            )
        }.getOrNull()

        fun parseHighlights(json: String): List<Highlight> = runCatching {
            val a = JSONObject(json).optJSONArray("highlights") ?: JSONArray()
            (0 until a.length()).mapNotNull { i ->
                val o = a.optJSONObject(i) ?: return@mapNotNull null
                val s = o.optLong("start")
                val e = o.optLong("end")
                if (e > s) Highlight(s, e, o.optString("label").trim()) else null
            }.sortedBy { it.startMs }
        }.getOrDefault(emptyList())

        /** The stored shape of [highlights], as the "ai" function saves it. */
        fun highlightsJson(highlights: List<Highlight>): String = JSONObject().put(
            "highlights",
            JSONArray().apply { highlights.forEach { put(JSONObject().put("start", it.startMs).put("end", it.endMs).put("label", it.label)) } },
        ).toString()

        fun parseAds(json: String): List<AdSpan> = runCatching {
            val a = JSONObject(json).optJSONArray("ads") ?: JSONArray()
            (0 until a.length()).mapNotNull { i ->
                val o = a.optJSONObject(i) ?: return@mapNotNull null
                val s = o.optLong("start")
                val e = o.optLong("end")
                if (e > s) AdSpan(s, e, o.optString("label").ifBlank { "Ad" }) else null
            }.sortedBy { it.startMs }
        }.getOrDefault(emptyList())
    }
}
