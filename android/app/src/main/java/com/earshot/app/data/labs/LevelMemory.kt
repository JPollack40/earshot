package com.earshot.app.data.labs

import android.content.Context
import androidx.core.content.edit
import com.earshot.app.playback.AudioProfile
import com.earshot.app.playback.Output
import org.json.JSONArray
import org.json.JSONObject
import kotlin.math.roundToInt

/**
 * One listening session (at least [LevelMemory.MIN_SESSION_MS] of playing) and the levels in effect when it ended:
 * what she chose, or kept. [ownAudio]: the show had its own speed / Smart Speed / Voice Boost then. [volume] and
 * [maxVolume] are the phone's media volume steps (0 / 0 when unknown; in the car the car sets its own volume).
 */
data class LevelSample(
    val at: Long,
    val output: Output,
    val podcastId: Long,
    val ownAudio: Boolean,
    val speed: Float,
    val smartSpeed: Boolean,
    val voiceBoost: Boolean,
    val volume: Int = 0,
    val maxVolume: Int = 0,
) {
    val levels: AudioProfile get() = AudioProfile(LevelMemory.roundSpeed(speed), smartSpeed, voiceBoost)
}

/** What level memory offers, at most once a month. Nothing changes until she says Yes. */
sealed class LevelSuggestion {
    abstract val key: String
    abstract val sessions: Int
    abstract val days: Int

    /** The car gets [profile]. */
    data class CarProfile(val profile: AudioProfile, override val sessions: Int, override val days: Int) : LevelSuggestion() {
        override val key get() = "car|${profile.speed}|${profile.smartSpeed}|${profile.voiceBoost}"
    }

    /** The show [podcastId] gets [profile] as its own settings ("Just for this podcast"). */
    data class ShowSettings(val podcastId: Long, val profile: AudioProfile, override val sessions: Int, override val days: Int) : LevelSuggestion() {
        override val key get() = "show|$podcastId|${profile.speed}|${profile.smartSpeed}|${profile.voiceBoost}"
    }

    /** She turns [podcastId] up about [steps] volume steps: Voice Boost for that show is the trim on offer. */
    data class ShowLouder(val podcastId: Long, val steps: Int, override val sessions: Int, override val days: Int) : LevelSuggestion() {
        override val key get() = "louder|$podcastId"
    }
}

/**
 * Row 39, J5 (lab): level memory. The playback service records the levels of each session per output (phone,
 * earbuds, speaker, car) and show; after a few weeks of consistent choices ([MIN_SESSIONS] sessions over
 * [MIN_DAYS] days, [MIN_SHARE] of them the same) it suggests a Car profile, a show's own settings, or Voice Boost
 * for a show she always turns up. At most one suggestion every [GAP_DAYS] days; No means that one never again.
 * Kept on this phone only. The rules are pure and unit-tested; the store is below.
 */
object LevelMemory {
    const val MIN_SESSION_MS = 5 * 60_000L
    const val MIN_SESSIONS = 10
    const val MIN_DAYS = 14
    const val MIN_SHARE = 0.8
    const val GAP_DAYS = 30
    /** Turned up by at least this many steps more than her other shows on the same output. */
    const val LOUDER_STEPS = 2
    /** Other shows' sessions on that output needed to know her usual volume there. */
    const val MIN_BASELINE = 5
    const val KEEP_DAYS = 120L
    const val MAX_SAMPLES = 500
    private const val DAY_MS = 24 * 3600 * 1000L

    fun roundSpeed(s: Float): Float = (s * 20).roundToInt() / 20f

    /** Days between the first and last of [s]. */
    private fun span(s: List<LevelSample>): Int = if (s.isEmpty()) 0 else ((s.maxOf { it.at } - s.minOf { it.at }) / DAY_MS).toInt()

    /** The levels most of [s] share, if [MIN_SESSIONS] of them span [MIN_DAYS] days and [MIN_SHARE] agree. */
    fun consistent(s: List<LevelSample>): AudioProfile? {
        if (s.size < MIN_SESSIONS || span(s) < MIN_DAYS) return null
        val (top, n) = s.groupingBy { it.levels }.eachCount().maxByOrNull { it.value } ?: return null
        return if (n >= s.size * MIN_SHARE) top else null
    }

    private fun median(v: List<Int>): Int = v.sorted().let { it[it.size / 2] }

    /**
     * The one suggestion to make now, or null. [carNow]: the levels the car gets today. [ownAudio]: shows that
     * have their own audio settings; [ownVoiceBoost]: shows with Voice Boost on of their own. [lastAt]: when the
     * last suggestion was made; [declined]: keys she said No to.
     */
    fun suggest(
        samples: List<LevelSample>,
        now: Long,
        lastAt: Long,
        declined: Set<String>,
        carNow: AudioProfile,
        ownAudio: Set<Long>,
        ownVoiceBoost: Set<Long>,
    ): LevelSuggestion? {
        if (lastAt > 0 && now - lastAt < GAP_DAYS * DAY_MS) return null
        val recent = samples.filter { now - it.at <= KEEP_DAYS * DAY_MS }

        // 1. A Car profile, from drives on shows without their own settings.
        val car = recent.filter { it.output == Output.CAR && !it.ownAudio }
        consistent(car)?.let { p ->
            val now0 = AudioProfile(roundSpeed(carNow.speed), carNow.smartSpeed, carNow.voiceBoost)
            val s = LevelSuggestion.CarProfile(p, car.size, span(car))
            if (p != now0 && s.key !in declined) return s
        }

        // 2. A show's own settings, when she listens to it differently from everything else.
        val free = recent.filter { !it.ownAudio }
        free.groupBy { it.podcastId }.filterKeys { it !in ownAudio }
            .mapNotNull { (pid, list) ->
                val p = consistent(list) ?: return@mapNotNull null
                val usual = free.filter { it.podcastId != pid }.let { o -> if (o.size >= MIN_SESSIONS) o.groupingBy { it.levels }.eachCount().maxByOrNull { it.value }?.key else null }
                if (usual == null || usual == p) null else LevelSuggestion.ShowSettings(pid, p, list.size, span(list))
            }
            .filter { it.key !in declined }
            .maxByOrNull { it.sessions }
            ?.let { return it }

        // 3. A show she always turns up (phone volume, not in the car): Voice Boost for it.
        val vol = recent.filter { it.output != Output.CAR && it.maxVolume > 0 }
        vol.groupBy { it.podcastId }.filterKeys { it !in ownVoiceBoost }
            .mapNotNull { (pid, list) ->
                if (list.size < MIN_SESSIONS || span(list) < MIN_DAYS) return@mapNotNull null
                if (list.count { it.voiceBoost } * 2 > list.size) return@mapNotNull null // already boosted mostly
                val baseline = vol.filter { it.podcastId != pid }.groupBy { it.output }
                    .filterValues { it.size >= MIN_BASELINE }.mapValues { (_, o) -> median(o.map { it.volume }) }
                val diffs = list.mapNotNull { s -> baseline[s.output]?.let { s.volume - it } }
                if (diffs.size < MIN_SESSIONS || diffs.count { it >= LOUDER_STEPS } < diffs.size * MIN_SHARE) return@mapNotNull null
                LevelSuggestion.ShowLouder(pid, median(diffs), list.size, span(list))
            }
            .filter { it.key !in declined }
            .maxByOrNull { it.sessions }
            ?.let { return it }
        return null
    }

    fun describe(p: AudioProfile): String {
        val sp = if (p.speed == p.speed.toInt().toFloat()) "${p.speed.toInt()}×" else "${"%.2f".format(p.speed).trimEnd('0')}×"
        return "$sp with Voice Boost ${if (p.voiceBoost) "on" else "off"} and Smart Speed ${if (p.smartSpeed) "on" else "off"}"
    }

    private fun weeks(days: Int) = if (days >= 21) "${days / 7} weeks" else "$days days"

    /** The card's text. [showTitle] for the show suggestions; [profilesOn]: per-output profiles are on. */
    fun text(s: LevelSuggestion, showTitle: String, profilesOn: Boolean): String = when (s) {
        is LevelSuggestion.CarProfile ->
            "In the car you usually listen at ${describe(s.profile)} (${s.sessions} drives over ${weeks(s.days)}). Make that the Car profile?" +
                if (profilesOn) "" else " This also turns on per-output profiles (Settings > Playback)."
        is LevelSuggestion.ShowSettings ->
            "You've listened to $showTitle at ${describe(s.profile)} ${s.sessions} times over ${weeks(s.days)}, unlike your other shows. Keep that as $showTitle's own setting?"
        is LevelSuggestion.ShowLouder ->
            "You turn $showTitle up about ${s.steps} volume steps more than your other shows. Turn on Voice Boost for $showTitle? It evens out loudness and lifts quiet voices."
    }

    // ---- Store (this phone only) ----

    private const val KEY_SAMPLES = "lab_level_samples"
    private const val KEY_LAST = "lab_level_last"
    private const val KEY_DECLINED = "lab_level_declined"

    private fun prefs(context: Context) = context.getSharedPreferences("settings", Context.MODE_PRIVATE)

    fun samples(context: Context): List<LevelSample> = fromJson(prefs(context).getString(KEY_SAMPLES, null))

    fun record(context: Context, s: LevelSample, now: Long = System.currentTimeMillis()) {
        val list = (samples(context) + s).filter { now - it.at <= KEEP_DAYS * DAY_MS }.takeLast(MAX_SAMPLES)
        prefs(context).edit { putString(KEY_SAMPLES, toJson(list)) }
    }

    fun lastSuggestedAt(context: Context): Long = prefs(context).getLong(KEY_LAST, 0L)
    fun declined(context: Context): Set<String> = prefs(context).getStringSet(KEY_DECLINED, emptySet()).orEmpty()

    /** Shown: the month starts now, whatever she answers. */
    fun shown(context: Context, now: Long = System.currentTimeMillis()) = prefs(context).edit { putLong(KEY_LAST, now) }

    /** Debug builds: lets the next suggestion come now instead of after the monthly wait. */
    fun clearWait(context: Context) = prefs(context).edit { remove(KEY_LAST) }

    fun decline(context: Context, s: LevelSuggestion) = prefs(context).edit { putStringSet(KEY_DECLINED, declined(context) + s.key) }

    /** Settings > Labs: forget the history and the answers. */
    fun forget(context: Context) = prefs(context).edit { remove(KEY_SAMPLES); remove(KEY_LAST); remove(KEY_DECLINED) }

    /**
     * Debug builds only (Settings > Labs): three weeks of made-up sessions so the suggestions can be tried now:
     * 12 drives at 1.3× with Voice Boost on, and 12 sessions of [podcastId] on earbuds at 1.5× three steps louder
     * than 12 sessions of [otherPodcastId] at 1×. Also clears the monthly wait.
     */
    fun fakeHistory(context: Context, podcastId: Long, otherPodcastId: Long, now: Long = System.currentTimeMillis()) {
        val fake = (0 until 12).flatMap { i ->
            val at = now - (21 - i * 1.7).toLong().coerceAtLeast(0L) * DAY_MS - 3_600_000L
            listOf(
                LevelSample(at, Output.CAR, otherPodcastId, false, 1.3f, false, true),
                LevelSample(at + 600_000, Output.HEADPHONES, podcastId, false, 1.5f, false, false, 11, 15),
                LevelSample(at + 1_200_000, Output.HEADPHONES, otherPodcastId, false, 1f, false, false, 8, 15),
            )
        }
        prefs(context).edit {
            putString(KEY_SAMPLES, toJson((samples(context) + fake).sortedBy { it.at }.takeLast(MAX_SAMPLES)))
            remove(KEY_LAST)
        }
    }

    fun toJson(list: List<LevelSample>): String = JSONArray().apply {
        list.forEach {
            put(
                JSONObject().put("at", it.at).put("o", it.output.name).put("p", it.podcastId).put("own", it.ownAudio)
                    .put("sp", it.speed.toDouble()).put("ss", it.smartSpeed).put("vb", it.voiceBoost).put("v", it.volume).put("vm", it.maxVolume),
            )
        }
    }.toString()

    fun fromJson(json: String?): List<LevelSample> {
        if (json.isNullOrBlank()) return emptyList()
        return runCatching {
            val a = JSONArray(json)
            (0 until a.length()).mapNotNull { i ->
                val o = a.optJSONObject(i) ?: return@mapNotNull null
                val out = runCatching { Output.valueOf(o.optString("o")) }.getOrNull() ?: return@mapNotNull null
                LevelSample(
                    o.optLong("at"), out, o.optLong("p"), o.optBoolean("own"), o.optDouble("sp", 1.0).toFloat(),
                    o.optBoolean("ss"), o.optBoolean("vb"), o.optInt("v"), o.optInt("vm"),
                )
            }
        }.getOrDefault(emptyList())
    }
}
