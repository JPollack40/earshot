package com.earshot.app

import android.app.Application
import android.app.NotificationChannel
import android.app.NotificationManager
import android.util.Log
import androidx.core.content.edit
import com.earshot.app.data.OpmlImporter
import com.earshot.app.data.Repository
import com.earshot.app.data.db.AppDatabase
import com.earshot.app.data.sync.SyncEngine
import com.earshot.app.data.transcript.Transcripts
import com.earshot.app.playback.PlaybackService
import com.earshot.app.playback.PlayerConnection
import com.earshot.app.work.CleanupWorker
import com.earshot.app.work.RefreshWorker
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.launch

/** Open only for the screenshot tests, which start it with a WorkManager that runs nothing. */
open class EarshotApp : Application() {
    lateinit var db: AppDatabase
        private set
    lateinit var repository: Repository
        private set
    lateinit var importer: OpmlImporter
        private set

    /** Survives screen changes; used for work that must finish even if the UI goes away. */
    val appScope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)

    val player: PlayerConnection by lazy { PlayerConnection(this) }

    /** Two-way sync with Supabase (phase 5b). */
    val sync: SyncEngine by lazy { SyncEngine(this) }

    /** Chapters from the feed, the audio file, or (phase 11) the transcript (phase 10). */
    val chapters: com.earshot.app.data.ChapterLoader by lazy { com.earshot.app.data.ChapterLoader(this) }

    /** Audiobooks phase 1: books from the watched folder or added one at a time. */
    val books: com.earshot.app.data.books.BookLibrary by lazy { com.earshot.app.data.books.BookLibrary(this) }

    /** Chapters, summaries and ad spans made from transcripts (phase 11). */
    val ai: com.earshot.app.data.ai.EpisodeAiStore by lazy { com.earshot.app.data.ai.EpisodeAiStore(this) }

    /** Transcripts and bookmarks (phase 6). */
    val transcripts: Transcripts by lazy { Transcripts(this) }

    /** Audiobooks B4: transcripts of chosen chapters, kept on this phone. */
    val bookTexts: com.earshot.app.data.books.BookTexts by lazy { com.earshot.app.data.books.BookTexts(this) }

    /** Row 33: each show's Names and terms and word fixes. */
    val podcastTerms: com.earshot.app.data.transcript.PodcastTermsStore by lazy { com.earshot.app.data.transcript.PodcastTermsStore(this) }

    override fun onCreate() {
        super.onCreate()
        // Phase 16: crash reports first, so a crash anywhere below is caught; then Serena's switches
        // (last good copy) before anything reads them.
        com.earshot.app.data.CrashReports.install(this)
        com.earshot.app.data.RemoteConfig.load(this)
        // Row 25 (A1): keeps a copy before an upgrade, and finishes (or undoes) a restore.
        db = com.earshot.app.data.LibrarySafety.open(this)
        repository = Repository(this, db)
        // Generated chapters (phase 11) are used when the feed and the audio file have none.
        chapters.fallback = { ep -> ai.chapters(ep.id) }
        importer = OpmlImporter(repository, appScope)
        getSystemService(NotificationManager::class.java)?.run {
            createNotificationChannel(NotificationChannel(CHANNEL_DOWNLOADS, "Downloads", NotificationManager.IMPORTANCE_LOW))
            createNotificationChannel(NotificationChannel(CHANNEL_TRANSCRIPTS, "Transcribing", NotificationManager.IMPORTANCE_LOW))
            createNotificationChannel(NotificationChannel(CHANNEL_DRIVE, "After a drive", NotificationManager.IMPORTANCE_LOW)) // phase 20
            createNotificationChannel(NotificationChannel(CHANNEL_PLAYBACK, "Playback notices", NotificationManager.IMPORTANCE_LOW)) // row 35 (B5)
        }
        RefreshWorker.schedule(this)
        CleanupWorker.schedule(this)
        com.earshot.app.work.SnoozeWorker.check(this)
        com.earshot.app.data.AutoBackup.start(this)
        sync.start()
        cleanupDownloads("app start")
        transcripts.fetchMissingInBackground("app start")
        checkSerialShowsOnce()
        com.earshot.app.data.notes.NotesFolder.watch(this) // row 38 (H6): keep the notes folder up to date
        com.earshot.app.push.Push.init(this)
        // Audiobooks phase 1: books copied into the watched folder since the last start appear in Books.
        appScope.launch { books.scanWatched() }
        // Row 26 (A9): earbuds may start a closed Earshot only when the queue has something to resume.
        appScope.launch {
            repository.episodes.observeQueue()
                .map { it.isNotEmpty() }
                .distinctUntilChanged()
                .collect { com.earshot.app.playback.MediaButtonStart.noteQueue(this@EarshotApp, it) }
        }
        refreshRemoteConfig(force = true)
        appScope.launch {
            try {
                com.earshot.app.data.CrashReports.collectExitReasons(this@EarshotApp)
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                Log.w("Earshot", "Exit reasons failed", e)
            }
            sendCrashReports()
        }
    }

    /** Phase 16: reads Serena's app_config (at most hourly unless [force]); a failure keeps the last copy. */
    fun refreshRemoteConfig(force: Boolean = false) {
        appScope.launch { com.earshot.app.data.RemoteConfig.refresh(this@EarshotApp, sync.supabase, force) }
    }

    /** Phase 16: sends waiting crash reports if signed in (otherwise they wait). */
    suspend fun sendCrashReports(): Int = try {
        com.earshot.app.data.CrashReports.sendPending(this, sync.supabase, sync.canSync)
    } catch (e: CancellationException) {
        throw e
    } catch (e: Exception) {
        Log.w("Earshot", "Sending crash reports failed", e)
        0
    }

    /** Phase 20 (B3): after the v12 upgrade, marks serial shows from their feeds once (retried next start if a feed failed). */
    private fun checkSerialShowsOnce() {
        val prefs = getSharedPreferences("settings", MODE_PRIVATE)
        if (prefs.getBoolean("serialChecked", false)) return
        appScope.launch {
            try {
                if (repository.checkSerialShows()) prefs.edit { putBoolean("serialChecked", true) }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                Log.w("Earshot", "Serial check failed", e)
            }
        }
    }

    /** Applies the download-retention rules now, never touching the episode loaded in the player. */
    fun cleanupDownloads(trigger: String) {
        appScope.launch {
            try {
                val n = repository.cleanupDownloads(PlaybackService.protectedEpisodeId)
                if (n > 0) Log.i("Earshot", "Download cleanup ($trigger): $n deleted")
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                Log.w("Earshot", "Download cleanup ($trigger) failed", e)
            }
        }
    }

    companion object {
        const val CHANNEL_DOWNLOADS = "downloads"
        const val CHANNEL_TRANSCRIPTS = "transcripts"
        const val CHANNEL_DRIVE = "drive"
        const val CHANNEL_PLAYBACK = "playback_notices"
    }
}
