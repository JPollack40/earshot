package com.earshot.app.data.transcript

import com.earshot.app.EarshotApp
import com.earshot.app.data.db.Episode
import com.earshot.app.data.db.Podcast
import com.earshot.app.data.db.PodcastTerms
import com.earshot.app.data.feed.Persons
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.withContext
import org.json.JSONArray
import org.json.JSONObject

/**
 * Row 33 (E1, E2): each show's "Names and terms" list and word fixes (Room table podcast_terms, synced
 * with Supabase's podcast_terms by [com.earshot.app.data.sync.SyncEngine]). Rules in [Spelling].
 */
class PodcastTermsStore(private val app: EarshotApp) {
    private val dao get() = app.db.podcastTerms()

    /** One show's list as shown and sent: [terms] is the saved list, or the suggestion when never edited. */
    data class ShowTerms(val terms: List<String>, val fixes: List<Spelling.Fix>, val edited: Boolean, val suggested: List<String>)

    fun observe(feedUrl: String): Flow<PodcastTerms?> = dao.observe(feedUrl)

    fun suggested(p: Podcast): List<String> =
        Spelling.suggest(p.title, p.author, Persons.parse(p.personsJson).map { it.name })

    fun showTerms(p: Podcast, row: PodcastTerms?): ShowTerms {
        val suggested = suggested(p)
        val saved = Spelling.termsFromJson(row?.termsJson)
        return ShowTerms(saved ?: suggested, Spelling.fixesFromJson(row?.fixesJson), saved != null, suggested)
    }

    suspend fun showTerms(p: Podcast): ShowTerms = showTerms(p, dao.get(p.feedUrl))

    /** The fixes for the show [feedUrl] (empty when none). */
    suspend fun fixes(feedUrl: String): List<Spelling.Fix> = Spelling.fixesFromJson(dao.get(feedUrl)?.fixesJson)

    private suspend fun save(feedUrl: String, terms: List<String>?, fixes: List<Spelling.Fix>) {
        val old = dao.get(feedUrl)
        dao.upsert(
            PodcastTerms(
                feedUrl = feedUrl,
                termsJson = terms?.let(Spelling::termsToJson),
                fixesJson = Spelling.fixesToJson(fixes),
                dirty = true,
                changedAt = maxOf(System.currentTimeMillis(), (old?.changedAt ?: 0) + 1),
            ),
        )
        app.sync.request("names and terms")
    }

    /** Saves the edited list (blank lines and repeats dropped). */
    suspend fun setTerms(p: Podcast, terms: List<String>) {
        save(p.feedUrl, Spelling.mergeTerms(emptyList(), terms), fixes(p.feedUrl))
    }

    /** Back to the suggested list (the fixes stay). */
    suspend fun resetTerms(p: Podcast) {
        save(p.feedUrl, null, fixes(p.feedUrl))
    }

    /** "Correct to…": the fix is kept for the show and its right spelling joins the list. */
    suspend fun addFix(p: Podcast, from: String, to: String) {
        val cur = showTerms(p)
        save(p.feedUrl, Spelling.mergeTerms(cur.terms, listOf(to)), Spelling.addFix(cur.fixes, from, to))
    }

    suspend fun removeFix(p: Podcast, from: String) {
        val row = dao.get(p.feedUrl)
        save(p.feedUrl, Spelling.termsFromJson(row?.termsJson), Spelling.removeFix(Spelling.fixesFromJson(row?.fixesJson), from))
    }

    /** "37 places in this episode, 212 in this show": the show's count covers every saved transcript of it. */
    suspend fun countInShow(podcastId: Long, from: String): Int = withContext(Dispatchers.Default) {
        // The stored text has straight quotes (TranscriptFormat.plain), so the word is matched the same way.
        val word = from.replace('’', '\'').replace('‘', '\'').replace('“', '"').replace('”', '"')
        dao.transcriptTexts(podcastId).sumOf { Spelling.count(it, word) }
    }

    /** The key terms to send to Deepgram for [episode]: the show's list, its fixes and the episode's people. */
    suspend fun keytermsFor(episode: Episode): List<String> {
        val p = app.db.podcasts().get(episode.podcastId) ?: return emptyList()
        val show = showTerms(p)
        return Spelling.keyterms(show.terms, show.fixes, Persons.parse(episode.personsJson).map { it.name })
    }

    // ------------------------------------------------------------ sync

    suspend fun dirty(limit: Int): List<PodcastTerms> = dao.dirty(limit)

    suspend fun markClean(feedUrl: String, changedAt: Long) = dao.markClean(feedUrl, changedAt)

    fun toJson(t: PodcastTerms): JSONObject = JSONObject()
        .put("feed_url", t.feedUrl)
        .put("terms", t.termsJson?.let { JSONArray(it) } ?: JSONObject.NULL)
        .put("fixes", JSONArray(t.fixesJson))
        .put("changed_at", t.changedAt)

    /** A row from the server, kept when it's newer than this phone's. */
    suspend fun applyRemote(o: JSONObject) {
        val feedUrl = o.getString("feed_url")
        val changedAt = o.optLong("changed_at")
        val local = dao.get(feedUrl)
        if (local != null && local.changedAt >= changedAt) return
        val terms = o.optJSONArray("terms")
        dao.upsert(
            PodcastTerms(
                feedUrl = feedUrl,
                termsJson = if (o.isNull("terms") || terms == null) null else terms.toString(),
                fixesJson = (o.optJSONArray("fixes") ?: JSONArray()).toString(),
                dirty = false,
                changedAt = changedAt,
            ),
        )
    }
}
