package com.earshot.app.data.labs

import android.content.Context
import androidx.core.content.edit
import com.earshot.app.data.ai.AdSpan
import com.earshot.app.data.history.JumpCause
import com.earshot.app.data.history.JumpEntry
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import org.json.JSONArray
import org.json.JSONObject

/** An ad she confirmed by answering Yes (J2). Kept on this phone. */
data class MarkedAd(val episodeId: String, val podcastId: Long, val startMs: Long, val endMs: Long, val at: Long, val podcastTitle: String = "")

/** The question waiting for her after an episode finished. */
data class AdQuestion(
    val episodeId: String,
    val podcastId: Long,
    val episodeTitle: String,
    val podcastTitle: String,
    val fromMs: Long,
    val toMs: Long,
    /** "Ads on this show usually start near 12:00", from earlier Yes answers, or null. */
    val hint: String?,
)

/**
 * Row 39, J2 (lab): her own forward skips teach the ad finder. After an episode finishes (never while it plays)
 * Earshot looks at that episode's jump record (row 34) for one forward skip of an ad's length that the found ads
 * don't already cover, and asks "You skipped 12:10 to 14:05. Was that an ad?" At most one question an episode.
 * Yes adds the span to the episode's found ads (so Skip ad and automatic skipping use it, see [merge]) and to the
 * show's hint; No just dismisses. The pure rules are here; the stores below keep what she answered.
 */
object AdQuestions {
    /** A plausible ad: 15 s to 4 minutes. */
    const val MIN_MS = 15_000L
    const val MAX_MS = 240_000L
    /** Several skip-button presses in a row count as one skip: each from within this of where the last landed... */
    const val CHAIN_GAP_MS = 10_000L
    /** ...and pressed within this of the last press. */
    const val CHAIN_TIME_MS = 30_000L
    /** Already covered when found ads overlap at least this share of the skip. */
    const val COVERED_SHARE = 0.5
    /** A per-show hint needs this many marked ads starting near each other. */
    const val HINT_MIN = 2
    const val HINT_NEAR_MS = 90_000L

    /** Forward skips she made herself by skipping or seeking (not jumps to a chosen point like a chapter). */
    private val SKIPS = setOf(JumpCause.SKIP, JumpCause.SEEK, JumpCause.CAR, JumpCause.EARBUDS)

    /** Her forward skips in [jumps] (any order), with runs of skip presses joined up. Each is (from, to). */
    fun skips(jumps: List<JumpEntry>): List<Pair<Long, Long>> {
        val out = mutableListOf<Pair<Long, Long>>()
        var from = -1L
        var to = -1L
        var lastAt = 0L
        for (j in jumps.sortedBy { it.at }) {
            if (j.cause !in SKIPS || j.toMs <= j.fromMs) {
                if (from >= 0) out += from to to
                from = -1L
                continue
            }
            if (from >= 0 && j.fromMs >= to && j.fromMs - to <= CHAIN_GAP_MS && j.at - lastAt <= CHAIN_TIME_MS) {
                to = j.toMs
            } else {
                if (from >= 0) out += from to to
                from = j.fromMs
                to = j.toMs
            }
            lastAt = j.at
        }
        if (from >= 0) out += from to to
        return out
    }

    /** How much of [from]..[to] the [ads] cover. */
    fun coveredShare(from: Long, to: Long, ads: List<AdSpan>): Double {
        val len = (to - from).coerceAtLeast(1)
        // Ads don't usually overlap; clip each to the skip and add up.
        val covered = ads.sumOf { a -> (minOf(to, a.endMs) - maxOf(from, a.startMs)).coerceAtLeast(0) }
        return (covered.toDouble() / len).coerceAtMost(1.0)
    }

    /**
     * The one skip to ask about, or null: a forward skip of [MIN_MS] to [MAX_MS] that [ads] (found and marked)
     * don't already cover, and that isn't one she already answered ([answered], as (from, to)). The longest wins.
     */
    fun pick(jumps: List<JumpEntry>, ads: List<AdSpan>, answered: List<Pair<Long, Long>> = emptyList()): Pair<Long, Long>? =
        skips(jumps)
            .filter { (f, t) -> t - f in MIN_MS..MAX_MS }
            .filter { (f, t) -> coveredShare(f, t, ads) < COVERED_SHARE }
            .filter { (f, t) -> answered.none { (af, at) -> minOf(t, at) - maxOf(f, af) > (t - f) / 2 } }
            .maxByOrNull { (f, t) -> t - f }

    /** Found ads with the ones she marked added, start order. Null stays null when she marked none. */
    fun merge(found: List<AdSpan>?, marked: List<MarkedAd>): List<AdSpan>? {
        if (marked.isEmpty()) return found
        return (found.orEmpty() + marked.map { AdSpan(it.startMs, it.endMs, LABEL) }).sortedBy { it.startMs }
    }

    const val LABEL = "Ad (you marked it)"

    /**
     * The show's hint from the ads she marked on it: the middle start of the biggest group of at least [HINT_MIN]
     * that start within [HINT_NEAR_MS] of each other. Null without one.
     */
    fun hintStart(marked: List<MarkedAd>): Long? {
        val starts = marked.map { it.startMs }.sorted()
        if (starts.size < HINT_MIN) return null
        var best: List<Long> = emptyList()
        for (s in starts) {
            val group = starts.filter { it >= s && it - s <= HINT_NEAR_MS }
            if (group.size > best.size) best = group
        }
        return if (best.size >= HINT_MIN) best[best.size / 2] else null
    }

    fun hintText(podcastTitle: String, marked: List<MarkedAd>): String? =
        hintStart(marked)?.let { "Ads on ${podcastTitle.ifBlank { "this show" }} usually start near ${clock(it)}." }

    fun clock(ms: Long): String {
        val s = ms.coerceAtLeast(0) / 1000
        val h = s / 3600
        val m = (s % 3600) / 60
        return if (h > 0) "%d:%02d:%02d".format(h, m, s % 60) else "%d:%02d".format(m, s % 60)
    }

    /** Settings > Labs: each show's hint, by show title, for shows that have one. */
    fun hints(marked: List<MarkedAd>): List<String> =
        marked.groupBy { it.podcastId }.values.mapNotNull { list -> hintText(list.last().podcastTitle, list) }

    fun question(q: AdQuestion): String = "You skipped ${clock(q.fromMs)} to ${clock(q.toMs)}. Was that an ad?"

    // ---- Stores (this phone only) ----

    private const val KEY_MARKED = "lab_marked_ads"
    private const val KEY_ASKED = "lab_ad_asked"      // episode ids already asked about (one question each)
    private const val KEY_NO = "lab_ad_no"            // "episodeId|from|to" she said No to
    private const val KEY_PENDING = "lab_ad_pending"
    private const val MAX_MARKED = 500
    private const val MAX_ASKED = 300

    private fun prefs(context: Context) = context.getSharedPreferences("settings", Context.MODE_PRIVATE)

    private var markedFlow: MutableStateFlow<List<MarkedAd>>? = null
    private var pendingFlow: MutableStateFlow<AdQuestion?>? = null

    private fun marked(context: Context) = synchronized(this) {
        markedFlow ?: MutableStateFlow(markedFromJson(prefs(context).getString(KEY_MARKED, null))).also { markedFlow = it }
    }

    private fun pending(context: Context) = synchronized(this) {
        pendingFlow ?: MutableStateFlow(questionFromJson(prefs(context).getString(KEY_PENDING, null))).also { pendingFlow = it }
    }

    /** Every ad she marked, for the player and Settings > Labs. */
    fun markedAds(context: Context): StateFlow<List<MarkedAd>> = marked(context).asStateFlow()

    /** The question waiting to be asked, if any. */
    fun waiting(context: Context): StateFlow<AdQuestion?> = pending(context).asStateFlow()

    fun alreadyAsked(context: Context, episodeId: String): Boolean =
        prefs(context).getString(KEY_ASKED, "").orEmpty().split('\n').contains(episodeId)

    /** Spans already answered for [episodeId] (Yes or No), so the same skip isn't asked again. */
    fun answered(context: Context, episodeId: String): List<Pair<Long, Long>> {
        val no = prefs(context).getStringSet(KEY_NO, emptySet()).orEmpty().mapNotNull { k ->
            val p = k.split('|')
            if (p.size == 3 && p[0] == episodeId) (p[1].toLongOrNull() ?: return@mapNotNull null) to (p[2].toLongOrNull() ?: return@mapNotNull null) else null
        }
        return no + marked(context).value.filter { it.episodeId == episodeId }.map { it.startMs to it.endMs }
    }

    /** Puts [q] up to be asked (one at a time: a newer one replaces an unanswered older one). */
    fun ask(context: Context, q: AdQuestion) {
        val asked = (prefs(context).getString(KEY_ASKED, "").orEmpty().split('\n').filter { it.isNotBlank() } + q.episodeId).takeLast(MAX_ASKED)
        pending(context).value = q
        prefs(context).edit {
            putString(KEY_ASKED, asked.joinToString("\n"))
            putString(KEY_PENDING, questionToJson(q))
        }
    }

    /** Her answer. Yes marks the span as an ad; No remembers not to ask about it again. Either way it's gone. */
    fun answer(context: Context, q: AdQuestion, wasAd: Boolean, now: Long = System.currentTimeMillis()) {
        if (wasAd) {
            val list = (marked(context).value + MarkedAd(q.episodeId, q.podcastId, q.fromMs, q.toMs, now, q.podcastTitle)).takeLast(MAX_MARKED)
            marked(context).value = list
            prefs(context).edit { putString(KEY_MARKED, markedToJson(list)) }
        } else {
            val no = (prefs(context).getStringSet(KEY_NO, emptySet()).orEmpty() + "${q.episodeId}|${q.fromMs}|${q.toMs}").toList().takeLast(MAX_ASKED).toSet()
            prefs(context).edit { putStringSet(KEY_NO, no) }
        }
        if (pending(context).value == q) {
            pending(context).value = null
            prefs(context).edit { remove(KEY_PENDING) }
        }
    }

    /** Settings > Labs: forget every marked ad (they stop being skipped). */
    fun forgetMarked(context: Context) {
        marked(context).value = emptyList()
        prefs(context).edit { remove(KEY_MARKED) }
    }

    fun markedToJson(list: List<MarkedAd>): String = JSONArray().apply {
        list.forEach { put(JSONObject().put("e", it.episodeId).put("p", it.podcastId).put("s", it.startMs).put("t", it.endMs).put("at", it.at).put("pt", it.podcastTitle)) }
    }.toString()

    fun markedFromJson(json: String?): List<MarkedAd> {
        if (json.isNullOrBlank()) return emptyList()
        return runCatching {
            val a = JSONArray(json)
            (0 until a.length()).mapNotNull { i ->
                val o = a.optJSONObject(i) ?: return@mapNotNull null
                val e = o.optString("e").ifBlank { return@mapNotNull null }
                MarkedAd(e, o.optLong("p"), o.optLong("s"), o.optLong("t"), o.optLong("at"), o.optString("pt")).takeIf { it.endMs > it.startMs }
            }
        }.getOrDefault(emptyList())
    }

    fun questionToJson(q: AdQuestion): String = JSONObject()
        .put("e", q.episodeId).put("p", q.podcastId).put("et", q.episodeTitle).put("pt", q.podcastTitle)
        .put("f", q.fromMs).put("t", q.toMs).put("h", q.hint ?: "").toString()

    fun questionFromJson(json: String?): AdQuestion? {
        if (json.isNullOrBlank()) return null
        return runCatching {
            val o = JSONObject(json)
            AdQuestion(o.getString("e"), o.optLong("p"), o.optString("et"), o.optString("pt"), o.optLong("f"), o.optLong("t"), o.optString("h").ifBlank { null })
        }.getOrNull()
    }
}
