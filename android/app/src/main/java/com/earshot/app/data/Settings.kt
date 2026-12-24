package com.earshot.app.data

import androidx.core.content.edit
import android.content.Context
import com.earshot.app.data.db.Podcast
import com.earshot.app.playback.SmartSpeedStrength
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow

/** App-wide playback defaults. A podcast can override any of them (see [Podcast]). */
data class PlaybackDefaults(
    val speed: Float = 1.0f,
    val smartSpeed: Boolean = false,
    val voiceBoost: Boolean = false,
    val skipBackMs: Long = 15_000,
    val skipForwardMs: Long = 30_000,
    /** Row 28 (B11): how hard Smart Speed shortens pauses. */
    val smartSpeedStrength: SmartSpeedStrength = SmartSpeedStrength.DEFAULT,
    /** Row 35 (B4): "Counts as finished" with this little left (ms; 0 = at the end only). See [FinishRule]. */
    val finishThresholdMs: Long = FinishRule.DEFAULT_MS,
)

/** The settings that actually apply to an episode: its podcast's overrides, else the defaults. */
data class PlaybackPrefs(
    val speed: Float,
    val smartSpeed: Boolean,
    val voiceBoost: Boolean,
    val skipBackMs: Long,
    val skipForwardMs: Long,
    val smartSpeedStrength: SmartSpeedStrength = SmartSpeedStrength.DEFAULT,
) {
    companion object {
        fun resolve(defaults: PlaybackDefaults, podcast: Podcast?) = PlaybackPrefs(
            speed = podcast?.speed ?: defaults.speed,
            smartSpeed = podcast?.smartSpeed ?: defaults.smartSpeed,
            voiceBoost = podcast?.voiceBoost ?: defaults.voiceBoost,
            skipBackMs = podcast?.skipBackMs ?: defaults.skipBackMs,
            skipForwardMs = podcast?.skipForwardMs ?: defaults.skipForwardMs,
            smartSpeedStrength = SmartSpeedStrength.ofOrNull(podcast?.smartSpeedStrength) ?: defaults.smartSpeedStrength,
        )
    }
}

/** Time saved across all listening, split by what saved it. */
data class TimeSaved(val bySpeedMs: Long = 0, val bySmartSpeedMs: Long = 0) {
    val totalMs get() = bySpeedMs + bySmartSpeedMs
}

/** Small app-wide preferences. Per-podcast settings live in the database. */
object Settings {
    private fun prefs(context: Context) = context.getSharedPreferences("settings", Context.MODE_PRIVATE)

    // ---- New-episode notifications (phase 10): "all", "pinned" or "off". Per phone, sent to the server with its token.

    const val NOTIFY_ALL = "all"
    const val NOTIFY_PINNED = "pinned"
    const val NOTIFY_OFF = "off"

    fun newEpisodeNotify(context: Context): String = prefs(context).getString("new_episode_notify", NOTIFY_ALL) ?: NOTIFY_ALL

    fun setNewEpisodeNotify(context: Context, mode: String) {
        prefs(context).edit { putString("new_episode_notify", mode) }
    }

    /** Skip lengths offered by the long-press picker and the settings screens. */
    val SKIP_CHOICES_MS = listOf(5_000L, 10_000L, 15_000L, 30_000L, 60_000L, 300_000L, 900_000L)

    val SPEED_CHOICES = listOf(0.8f, 1.0f, 1.1f, 1.2f, 1.3f, 1.4f, 1.5f, 1.7f, 2.0f, 2.5f, 3.0f)

    // ---- Playback defaults (observed by the playback service, so changes apply right away) ----

    private var playback: MutableStateFlow<PlaybackDefaults>? = null

    fun playbackDefaults(context: Context): StateFlow<PlaybackDefaults> = playbackFlow(context).asStateFlow()

    private fun playbackFlow(context: Context): MutableStateFlow<PlaybackDefaults> = synchronized(this) {
        playback ?: run {
            val p = prefs(context)
            MutableStateFlow(
                PlaybackDefaults(
                    speed = p.getFloat("speed", 1.0f),
                    smartSpeed = p.getBoolean("smart_speed", false),
                    voiceBoost = p.getBoolean("voice_boost", false),
                    skipBackMs = p.getLong("skip_back_ms", 15_000),
                    skipForwardMs = p.getLong("skip_forward_ms", 30_000),
                    smartSpeedStrength = SmartSpeedStrength.of(p.getString("smart_speed_strength", null)),
                    finishThresholdMs = p.getLong("finish_threshold_ms", FinishRule.DEFAULT_MS),
                ),
            ).also { playback = it }
        }
    }

    fun updatePlaybackDefaults(context: Context, change: (PlaybackDefaults) -> PlaybackDefaults) {
        val flow = playbackFlow(context)
        val d = synchronized(this) { change(flow.value).also { flow.value = it } }
        savePlayback(context, d, changedAt = System.currentTimeMillis(), dirty = true)
    }

    private fun savePlayback(context: Context, d: PlaybackDefaults, changedAt: Long, dirty: Boolean) {
        prefs(context).edit()
            .putFloat("speed", d.speed)
            .putBoolean("smart_speed", d.smartSpeed)
            .putBoolean("voice_boost", d.voiceBoost)
            .putLong("skip_back_ms", d.skipBackMs)
            .putLong("skip_forward_ms", d.skipForwardMs)
            .putString("smart_speed_strength", d.smartSpeedStrength.key)
            .putLong("finish_threshold_ms", d.finishThresholdMs)
            .putLong("playback_changed_at", changedAt)
            .putBoolean("playback_dirty", dirty)
            .apply()
    }

    // Sync of the playback defaults (one row on the server).
    fun playbackChangedAt(context: Context): Long = prefs(context).getLong("playback_changed_at", 0)
    fun playbackDirty(context: Context): Boolean = prefs(context).getBoolean("playback_dirty", true)

    fun markPlaybackClean(context: Context, changedAt: Long) {
        if (playbackChangedAt(context) == changedAt) prefs(context).edit { putBoolean("playback_dirty", false) }
    }

    /** Defaults changed on another device. */
    fun applyRemotePlayback(context: Context, d: PlaybackDefaults, changedAt: Long) {
        val flow = playbackFlow(context)
        synchronized(this) { flow.value = d }
        savePlayback(context, d, changedAt, dirty = false)
    }

    // ---- Tidy-up defaults (phase 7), synced in the same settings row as the playback defaults ----

    private var tidy: MutableStateFlow<TidyDefaults>? = null

    fun tidyDefaults(context: Context): StateFlow<TidyDefaults> = tidyFlow(context).asStateFlow()

    private fun tidyFlow(context: Context): MutableStateFlow<TidyDefaults> = synchronized(this) {
        tidy ?: run {
            val p = prefs(context)
            MutableStateFlow(TidyDefaults(p.getInt("inbox_days", 0), p.getInt("inbox_keep", 0), p.getString("skip_types", null) ?: "none")).also { tidy = it }
        }
    }

    /** A change made on this phone: saved, and the settings row is marked for upload. */
    fun updateTidyDefaults(context: Context, change: (TidyDefaults) -> TidyDefaults) {
        val flow = tidyFlow(context)
        val t = synchronized(this) { change(flow.value).also { flow.value = it } }
        prefs(context).edit()
            .putInt("inbox_days", t.inboxDays)
            .putInt("inbox_keep", t.inboxKeep)
            .putString("skip_types", t.skipTypes)
            .putLong("playback_changed_at", System.currentTimeMillis())
            .putBoolean("playback_dirty", true)
            .apply()
    }

    /** Tidy-up defaults changed on another device (called with [applyRemotePlayback]). */
    fun applyRemoteTidy(context: Context, t: TidyDefaults) {
        val flow = tidyFlow(context)
        synchronized(this) { flow.value = t }
        prefs(context).edit { putInt("inbox_days", t.inboxDays).putInt("inbox_keep", t.inboxKeep).putString("skip_types", t.skipTypes) }
    }

    // ---- Found ads (phase 11), synced in the same settings row: "auto", "button" or "off" ----

    private var adSkipFlow: MutableStateFlow<String>? = null

    fun adSkip(context: Context): StateFlow<String> = adSkipState(context).asStateFlow()

    private fun adSkipState(context: Context): MutableStateFlow<String> = synchronized(this) {
        adSkipFlow ?: MutableStateFlow(prefs(context).getString("ad_skip", "button") ?: "button").also { adSkipFlow = it }
    }

    // ---- Row 28 (A6): video episodes she chose to download anyway, after seeing the size ----

    fun allowVideoDownload(context: Context, episodeId: String) {
        val cur = prefs(context).getStringSet("video_downloads_ok", emptySet()).orEmpty()
        // Kept small: the newest 50 are plenty (an id is only needed while its download runs or retries).
        val next = (cur.toList().takeLast(49) + episodeId).toSet()
        prefs(context).edit { putStringSet("video_downloads_ok", next) }
    }

    fun videoDownloadAllowed(context: Context, episodeId: String): Boolean =
        prefs(context).getStringSet("video_downloads_ok", emptySet()).orEmpty().contains(episodeId)

    fun setAdSkip(context: Context, mode: String) {
        adSkipState(context).value = mode
        prefs(context).edit()
            .putString("ad_skip", mode)
            .putLong("playback_changed_at", System.currentTimeMillis())
            .putBoolean("playback_dirty", true)
            .apply()
    }

    /**
     * Phase 13 (Serena, 2026-11-27): "Show a Skip ad button" became the default. Run once per phone:
     * a phone still on "auto" (the old default) switches to "button", and the change syncs.
     */
    fun adoptSkipAdButtonDefault(context: Context) {
        val p = prefs(context)
        if (p.getBoolean("ad_skip_button_default", false)) return
        if (adSkip(context).value == "auto") setAdSkip(context, "button")
        p.edit { putBoolean("ad_skip_button_default", true) }
    }

    /** Changed on another device (called with [applyRemotePlayback]). */
    fun applyRemoteAdSkip(context: Context, mode: String) {
        if (mode !in listOf("auto", "button", "off")) return
        adSkipState(context).value = mode
        prefs(context).edit { putString("ad_skip", mode) }
    }

    // ---- Phase 19: the Skip intro button (A5) and muted topics (A6), synced in the same settings row ----

    private var skipIntroFlow: MutableStateFlow<Boolean>? = null
    private var mutedTopicsFlow: MutableStateFlow<List<String>>? = null

    fun skipIntro(context: Context): StateFlow<Boolean> = skipIntroState(context).asStateFlow()

    private fun skipIntroState(context: Context): MutableStateFlow<Boolean> = synchronized(this) {
        skipIntroFlow ?: MutableStateFlow(prefs(context).getBoolean("skip_intro", true)).also { skipIntroFlow = it }
    }

    fun mutedTopics(context: Context): StateFlow<List<String>> = mutedTopicsState(context).asStateFlow()

    private fun mutedTopicsState(context: Context): MutableStateFlow<List<String>> = synchronized(this) {
        mutedTopicsFlow ?: MutableStateFlow(com.earshot.app.data.ai.MutedTopics.parse(prefs(context).getString("muted_topics", "") ?: ""))
            .also { mutedTopicsFlow = it }
    }

    fun setSkipIntro(context: Context, on: Boolean) {
        applyRemoteSkipIntro(context, on)
        markPlaybackChanged(context)
    }

    fun setMutedTopics(context: Context, topics: List<String>) {
        applyRemoteMutedTopics(context, topics)
        markPlaybackChanged(context)
    }

    private fun markPlaybackChanged(context: Context) {
        prefs(context).edit { putLong("playback_changed_at", System.currentTimeMillis()).putBoolean("playback_dirty", true) }
    }

    /** Changed on another device (called with [applyRemotePlayback]). */
    fun applyRemoteSkipIntro(context: Context, on: Boolean) {
        skipIntroState(context).value = on
        prefs(context).edit { putBoolean("skip_intro", on) }
    }

    fun applyRemoteMutedTopics(context: Context, topics: List<String>) {
        val clean = com.earshot.app.data.ai.MutedTopics.parse(topics.joinToString("\n"))
        mutedTopicsState(context).value = clean
        prefs(context).edit { putString("muted_topics", clean.joinToString("\n")) }
    }

    // ---- Rewind after a pause or interruption (phase 13), synced in the same settings row ----

    private var resumeRewindFlow: MutableStateFlow<Boolean>? = null

    fun resumeRewind(context: Context): StateFlow<Boolean> = resumeRewindState(context).asStateFlow()

    private fun resumeRewindState(context: Context): MutableStateFlow<Boolean> = synchronized(this) {
        resumeRewindFlow ?: MutableStateFlow(prefs(context).getBoolean("resume_rewind", true)).also { resumeRewindFlow = it }
    }

    fun setResumeRewind(context: Context, on: Boolean) {
        resumeRewindState(context).value = on
        prefs(context).edit()
            .putBoolean("resume_rewind", on)
            .putLong("playback_changed_at", System.currentTimeMillis())
            .putBoolean("playback_dirty", true)
            .apply()
    }

    /** Changed on another device (called with [applyRemotePlayback]). */
    fun applyRemoteResumeRewind(context: Context, on: Boolean) {
        resumeRewindState(context).value = on
        prefs(context).edit { putBoolean("resume_rewind", on) }
    }

    // ---- Row 35 (B5): pause when the media volume is at zero (this phone only) ----

    private var mutedGuardFlow: MutableStateFlow<Boolean>? = null

    fun mutedGuard(context: Context): StateFlow<Boolean> = mutedGuardState(context).asStateFlow()

    private fun mutedGuardState(context: Context): MutableStateFlow<Boolean> = synchronized(this) {
        mutedGuardFlow ?: MutableStateFlow(prefs(context).getBoolean("muted_guard", true)).also { mutedGuardFlow = it }
    }

    fun setMutedGuard(context: Context, on: Boolean) {
        mutedGuardState(context).value = on
        prefs(context).edit { putBoolean("muted_guard", on) }
    }

    // ---- Time saved ----

    private var timeSaved: MutableStateFlow<TimeSaved>? = null

    fun timeSaved(context: Context): StateFlow<TimeSaved> = timeSavedFlow(context).asStateFlow()

    private fun timeSavedFlow(context: Context): MutableStateFlow<TimeSaved> = synchronized(this) {
        timeSaved ?: run {
            val p = prefs(context)
            MutableStateFlow(TimeSaved(p.getLong("saved_speed_ms", 0), p.getLong("saved_smart_ms", 0)))
                .also { timeSaved = it }
        }
    }

    fun addTimeSaved(context: Context, bySpeedMs: Long, bySmartSpeedMs: Long) {
        if (bySpeedMs == 0L && bySmartSpeedMs == 0L) return
        val flow = timeSavedFlow(context)
        val t = synchronized(this) {
            val o = flow.value
            TimeSaved(o.bySpeedMs + bySpeedMs, o.bySmartSpeedMs + bySmartSpeedMs).also { flow.value = it }
        }
        prefs(context).edit { putLong("saved_speed_ms", t.bySpeedMs).putLong("saved_smart_ms", t.bySmartSpeedMs) }
        com.earshot.app.data.stats.SmartSavedLog.record(context, bySmartSpeedMs) // phase 22: per day, for Stats
    }

    // ---- Appearance (this phone only; not synced) ----

    /** "glow" (default while Serena reviews it) or "classic" (the look before phase 5c). */
    const val THEME_GLOW = "glow"
    const val THEME_CLASSIC = "classic"

    private var theme: MutableStateFlow<String>? = null

    fun appTheme(context: Context): StateFlow<String> = themeFlow(context).asStateFlow()

    private fun themeFlow(context: Context): MutableStateFlow<String> = synchronized(this) {
        theme ?: MutableStateFlow(prefs(context).getString("app_theme", THEME_GLOW) ?: THEME_GLOW).also { theme = it }
    }

    fun setAppTheme(context: Context, value: String) {
        themeFlow(context).value = value
        prefs(context).edit { putString("app_theme", value) }
    }

    // Phase 22: what swiping a New Episodes row does. Right: end of queue or play next; left: archive or mark played.
    const val SWIPE_QUEUE_LAST = "queue_last"
    const val SWIPE_QUEUE_NEXT = "queue_next"
    const val SWIPE_ARCHIVE = "archive"
    const val SWIPE_MARK_PLAYED = "mark_played"

    private var swipes: MutableStateFlow<Pair<String, String>>? = null

    fun inboxSwipes(context: Context): StateFlow<Pair<String, String>> = synchronized(this) {
        swipes ?: MutableStateFlow(
            (prefs(context).getString("swipe_right", SWIPE_QUEUE_LAST) ?: SWIPE_QUEUE_LAST) to
                (prefs(context).getString("swipe_left", SWIPE_ARCHIVE) ?: SWIPE_ARCHIVE),
        ).also { swipes = it }
    }.asStateFlow()

    fun setInboxSwipes(context: Context, right: String, left: String) {
        inboxSwipes(context)
        swipes?.value = right to left
        prefs(context).edit { putString("swipe_right", right).putString("swipe_left", left) }
    }

    // Phase 22: true black backgrounds (OLED) and text size, this phone only.
    const val TEXT_COMPACT = "compact"
    const val TEXT_COMFORTABLE = "comfortable"
    /** How much bigger Comfortable makes all text, on top of the phone's own font size. */
    const val COMFORTABLE_SCALE = 1.12f

    private var trueBlack: MutableStateFlow<Boolean>? = null
    private var textSize: MutableStateFlow<String>? = null

    fun trueBlack(context: Context): StateFlow<Boolean> = synchronized(this) {
        trueBlack ?: MutableStateFlow(prefs(context).getBoolean("true_black", false)).also { trueBlack = it }
    }.asStateFlow()

    fun setTrueBlack(context: Context, on: Boolean) {
        trueBlack(context)
        trueBlack?.value = on
        prefs(context).edit { putBoolean("true_black", on) }
    }

    /** Fold layouts: the library and a page side by side when unfolded, this phone only. */
    private var twoPanes: MutableStateFlow<Boolean>? = null

    fun twoPanes(context: Context): StateFlow<Boolean> = synchronized(this) {
        twoPanes ?: MutableStateFlow(prefs(context).getBoolean("two_panes", true)).also { twoPanes = it }
    }

    fun setTwoPanes(context: Context, on: Boolean) {
        twoPanes(context)
        twoPanes?.value = on
        prefs(context).edit { putBoolean("two_panes", on) }
    }

    /** The app's accent colours come from the phone's wallpaper (Android 12 and later), this phone only. */
    private var wallpaperColors: MutableStateFlow<Boolean>? = null

    fun wallpaperColors(context: Context): StateFlow<Boolean> = synchronized(this) {
        wallpaperColors ?: MutableStateFlow(prefs(context).getBoolean("wallpaper_colors", false)).also { wallpaperColors = it }
    }.asStateFlow()

    fun setWallpaperColors(context: Context, on: Boolean) {
        wallpaperColors(context)
        wallpaperColors?.value = on
        prefs(context).edit { putBoolean("wallpaper_colors", on) }
    }

    fun textSize(context: Context): StateFlow<String> = synchronized(this) {
        textSize ?: MutableStateFlow(prefs(context).getString("text_size", TEXT_COMPACT) ?: TEXT_COMPACT).also { textSize = it }
    }.asStateFlow()

    fun setTextSize(context: Context, value: String) {
        textSize(context)
        textSize?.value = value
        prefs(context).edit { putString("text_size", value) }
    }

    // ---- Row 36: triage extras (this phone only) ----

    /** D7: when New Episodes was last left (ms); rows released after it are "new since you last looked". 0 = never. */
    fun inboxLastLooked(context: Context): Long = prefs(context).getLong("inbox_last_looked", 0)

    fun setInboxLastLooked(context: Context, at: Long) = prefs(context).edit { putLong("inbox_last_looked", at) }

    private var autoAdvance: MutableStateFlow<Boolean>? = null

    /** D8: Queue or Archive in an episode's details (opened from New Episodes) moves on to the next one. */
    fun autoAdvance(context: Context): StateFlow<Boolean> = synchronized(this) {
        autoAdvance ?: MutableStateFlow(prefs(context).getBoolean("auto_advance", true)).also { autoAdvance = it }
    }.asStateFlow()

    fun setAutoAdvance(context: Context, on: Boolean) {
        autoAdvance(context)
        autoAdvance?.value = on
        prefs(context).edit { putBoolean("auto_advance", on) }
    }

    private var whyHere: MutableStateFlow<Boolean>? = null

    /** D13: the quiet "why it's here" line under New Episodes rows. */
    fun whyHere(context: Context): StateFlow<Boolean> = synchronized(this) {
        whyHere ?: MutableStateFlow(prefs(context).getBoolean("why_here", true)).also { whyHere = it }
    }.asStateFlow()

    fun setWhyHere(context: Context, on: Boolean) {
        whyHere(context)
        whyHere?.value = on
        prefs(context).edit { putBoolean("why_here", on) }
    }

    /** D6: how New Episodes is shown. */
    data class InboxView(val byShow: Boolean = false, val pinned: Boolean = false, val short: Boolean = false, val downloaded: Boolean = false)

    private var inboxView: MutableStateFlow<InboxView>? = null

    fun inboxView(context: Context): StateFlow<InboxView> = synchronized(this) {
        inboxView ?: MutableStateFlow(
            prefs(context).let {
                InboxView(it.getBoolean("inbox_by_show", false), it.getBoolean("inbox_f_pinned", false), it.getBoolean("inbox_f_short", false), it.getBoolean("inbox_f_downloaded", false))
            },
        ).also { inboxView = it }
    }.asStateFlow()

    fun setInboxView(context: Context, v: InboxView) {
        inboxView(context)
        inboxView?.value = v
        prefs(context).edit {
            putBoolean("inbox_by_show", v.byShow).putBoolean("inbox_f_pinned", v.pinned)
                .putBoolean("inbox_f_short", v.short).putBoolean("inbox_f_downloaded", v.downloaded)
        }
    }

    /** D9: the filter chip last chosen on each podcast's page, by feed address. */
    fun podcastFilter(context: Context, feedUrl: String): String? = prefs(context).getString("pf_" + feedUrl, null)

    fun setPodcastFilter(context: Context, feedUrl: String, key: String) = prefs(context).edit {
        if (key == Triage.PageFilter.ALL.key) remove("pf_$feedUrl") else putString("pf_$feedUrl", key)
    }

    private var letGo: MutableStateFlow<Set<String>>? = null

    /** D14: loose ends she let go (episode ids), no longer offered in Continue listening's Loose ends row. */
    fun looseEndsLetGo(context: Context): StateFlow<Set<String>> = synchronized(this) {
        letGo ?: MutableStateFlow(prefs(context).getStringSet("loose_ends_let_go", emptySet())!!.toSet()).also { letGo = it }
    }.asStateFlow()

    fun setLooseEndsLetGo(context: Context, ids: Set<String>) {
        looseEndsLetGo(context)
        // Kept short: only the newest 200 (older ones have long left Continue listening).
        val kept = ids.toList().takeLast(200).toSet()
        letGo?.value = kept
        prefs(context).edit { putStringSet("loose_ends_let_go", kept) }
    }

    // ---- Row 32: the one search field's recent searches (this phone only, newest first) ----

    fun recentSearches(context: Context): List<String> = runCatching {
        val a = org.json.JSONArray(prefs(context).getString("recent_searches", "[]") ?: "[]")
        (0 until a.length()).mapNotNull { a.optString(it).takeIf { s -> s.isNotBlank() } }.take(GlobalSearch.RECENT_MAX)
    }.getOrDefault(emptyList())

    fun setRecentSearches(context: Context, list: List<String>) {
        prefs(context).edit {
            if (list.isEmpty()) remove("recent_searches") else putString("recent_searches", org.json.JSONArray(list).toString())
        }
    }

    // ---- Downloads ----

    /** Choices offered for [expireDays]; 0 means never. */
    val EXPIRE_DAY_CHOICES = listOf(0, 3, 7, 14, 30)

    /** Delete an episode's download as soon as it's finished (played). */
    fun deleteWhenFinished(context: Context): Boolean = prefs(context).getBoolean("delete_when_finished", true)

    fun setDeleteWhenFinished(context: Context, enabled: Boolean) {
        prefs(context).edit { putBoolean("delete_when_finished", enabled) }
    }

    /**
     * Unfinished downloads are deleted this many days after the later of download time and last
     * play. 0 means never.
     */
    fun expireDays(context: Context): Int = prefs(context).getInt("expire_days", 7)

    fun setExpireDays(context: Context, days: Int) {
        prefs(context).edit { putInt("expire_days", days) }
    }

    /**
     * Phase 14b: download only over Wi-Fi (an unmetered network). Off by default: any network.
     * Streaming is never limited. This phone only, kept in backups with the other settings.
     */
    fun downloadWifiOnly(context: Context): Boolean = prefs(context).getBoolean("download_wifi_only", false)

    fun setDownloadWifiOnly(context: Context, wifiOnly: Boolean) {
        prefs(context).edit { putBoolean("download_wifi_only", wifiOnly) }
    }

    /** Phase 19 (B5): the playlist to carry on from when the queue runs out, or null to stop (as before). */
    fun queueEndPlaylistId(context: Context): String? = prefs(context).getString("queue_end_playlist", null)

    fun setQueueEndPlaylistId(context: Context, id: String?) {
        prefs(context).edit { if (id == null) remove("queue_end_playlist") else putString("queue_end_playlist", id) }
    }

    /** Phase 17: the automatic sleep timer ([SleepSchedule]). This phone only. */
    fun sleepSchedule(context: Context): SleepSchedule = SleepSchedule.fromJson(prefs(context).getString("sleep_schedule", null))

    fun setSleepSchedule(context: Context, s: SleepSchedule) {
        prefs(context).edit { putString("sleep_schedule", s.toJson()) }
    }

    /** Phase 17: the most space downloads may take, in GB (0 = no limit). See [StorageCap]. */
    fun storageCapGb(context: Context): Int = prefs(context).getInt("storage_cap_gb", 0)

    fun setStorageCapGb(context: Context, gb: Int) {
        prefs(context).edit { putInt("storage_cap_gb", gb) }
    }

    /** Download an episode as soon as it's added to the queue. */
    fun autoDownloadQueued(context: Context): Boolean = prefs(context).getBoolean("auto_download_queued", true)

    fun setAutoDownloadQueued(context: Context, enabled: Boolean) {
        prefs(context).edit { putBoolean("auto_download_queued", enabled) }
    }

    /** Audiobooks phase 1: the watched Audiobooks folder (a document tree address), or null. This phone only. */
    fun booksFolder(context: Context): String? = prefs(context).getString("books_folder", null)

    fun setBooksFolder(context: Context, uri: String?) {
        prefs(context).edit { if (uri == null) remove("books_folder") else putString("books_folder", uri) }
    }
}
