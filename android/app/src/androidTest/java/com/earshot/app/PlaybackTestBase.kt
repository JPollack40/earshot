package com.earshot.app

import android.content.ComponentName
import android.media.browse.MediaBrowser
import android.media.session.MediaController
import android.media.session.PlaybackState
import androidx.test.platform.app.InstrumentationRegistry
import com.earshot.app.data.PlaybackDefaults
import com.earshot.app.data.Settings
import com.earshot.app.data.db.DownloadState
import com.earshot.app.data.db.Episode
import com.earshot.app.data.db.Playlist
import com.earshot.app.data.db.Podcast
import com.earshot.app.playback.PlaybackService
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertTrue
import org.junit.Before
import java.io.File
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import kotlin.math.PI
import kotlin.math.sin

/**
 * What the emulator tests share: a made-up library, and the car's side of a connection to PlaybackService
 * through Android's own MediaBrowser and MediaController.
 */
abstract class PlaybackTestBase {
    private val instrumentation = InstrumentationRegistry.getInstrumentation()
    protected val app get() = instrumentation.targetContext.applicationContext as EarshotApp
    protected lateinit var browser: MediaBrowser
    protected var controller: MediaController? = null

    @Before
    fun setUp() {
        // It empties the library first, so it must never run in the real app, only in its own copy.
        check(app.packageName.endsWith(".emulatortest")) { "Refusing to run in ${app.packageName}" }
        makeLibrary()
        connect()
    }

    @After
    fun tearDown() {
        controller?.transportControls?.pause()
        Thread.sleep(500) // the pause saves the place; let that finish before the next test's library
        if (::browser.isInitialized) instrumentation.runOnMainSync { browser.disconnect() }
    }

    // ---- Made-up library ----

    private fun makeLibrary() = runBlocking {
        val db = app.db
        Settings.updatePlaybackDefaults(app) { PlaybackDefaults() } // a test may have changed the speed
        db.podcasts().getAllIncludingHidden().forEach { db.podcasts().delete(it.id) }
        db.playlists().getAll().forEach { db.playlists().upsert(it.copy(deleted = true)) }

        val zebra = db.podcasts().insert(
            Podcast(feedUrl = "https://feeds.example.invalid/zebra.xml", title = "Zebra Hour", pinned = true),
        )
        val aardvark = db.podcasts().insert(
            Podcast(feedUrl = "https://feeds.example.invalid/aardvark.xml", title = "Aardvark Almanac"),
        )
        val now = System.currentTimeMillis()
        fun episode(id: String, podcastId: Long, title: String) = Episode(
            id = id,
            podcastId = podcastId,
            guid = id,
            title = title,
            pubDate = now - 3_600_000,
            audioUrl = "https://audio.example.invalid/$id.wav",
            mimeType = "audio/wav",
            durationMs = AUDIO_SECONDS * 1_000L,
        )
        fun Episode.downloaded(): Episode {
            val file = File(app.filesDir, "test-$id.wav")
            writeTone(file)
            return copy(downloadState = DownloadState.DONE, downloadProgress = 100, localPath = file.path, downloadedAt = now)
        }
        db.episodes().insertAll(
            listOf(
                episode("one", zebra, "Episode One").copy(queuePosition = 1_000).downloaded(),
                episode("two", zebra, "Episode Two")
                    .copy(queuePosition = 2_000, positionMs = START_MS, lastPlayedAt = now).downloaded(),
                // Its audio can't be reached: not downloaded, at an address that doesn't exist.
                episode("broken", aardvark, "Broken Episode"),
                episode("fresh", aardvark, "Fresh Episode").copy(inInbox = true),
            ),
        )
        db.playlists().upsert(Playlist(id = "all", name = "Everything", filtersJson = "{}"))
    }

    /** A quiet tone (not silence, which Smart Speed may shorten): 16-bit mono WAV. */
    private fun writeTone(file: File) {
        val samples = AUDIO_SECONDS * SAMPLE_RATE
        val b = ByteBuffer.allocate(44 + samples * 2).order(ByteOrder.LITTLE_ENDIAN)
        b.put("RIFF".toByteArray()).putInt(36 + samples * 2).put("WAVE".toByteArray())
        b.put("fmt ".toByteArray()).putInt(16).putShort(1).putShort(1)
        b.putInt(SAMPLE_RATE).putInt(SAMPLE_RATE * 2).putShort(2).putShort(16)
        b.put("data".toByteArray()).putInt(samples * 2)
        for (i in 0 until samples) b.putShort((8_000 * sin(2 * PI * 220 * i / SAMPLE_RATE)).toInt().toShort())
        file.writeBytes(b.array())
    }

    protected fun savedPosition(id: String): Long =
        runBlocking { app.repository.episodes.getWithPodcast(id)?.episode?.positionMs ?: 0 }

    // ---- The car's side ----

    private fun connect() {
        val connected = CountDownLatch(1)
        instrumentation.runOnMainSync {
            browser = MediaBrowser(
                app,
                ComponentName(app, PlaybackService::class.java),
                object : MediaBrowser.ConnectionCallback() {
                    override fun onConnected() {
                        controller = MediaController(app, browser.sessionToken)
                        connected.countDown()
                    }
                },
                null,
            )
            browser.connect()
        }
        assertTrue("The car couldn't connect to Earshot", connected.await(TIMEOUT_S, TimeUnit.SECONDS))
    }

    protected fun children(parentId: String): List<MediaBrowser.MediaItem> {
        val done = CountDownLatch(1)
        var result: List<MediaBrowser.MediaItem>? = null
        val callback = object : MediaBrowser.SubscriptionCallback() {
            override fun onChildrenLoaded(parentId: String, children: MutableList<MediaBrowser.MediaItem>) {
                result = children.toList()
                done.countDown()
            }

            override fun onError(parentId: String) = done.countDown()
        }
        instrumentation.runOnMainSync { browser.subscribe(parentId, callback) }
        val answered = done.await(TIMEOUT_S, TimeUnit.SECONDS)
        instrumentation.runOnMainSync { browser.unsubscribe(parentId, callback) }
        assertTrue("No answer for the list \"$parentId\"", answered)
        return checkNotNull(result) { "Earshot refused the list \"$parentId\"" }
    }

    protected fun titles(parentId: String): List<String> = children(parentId).map { it.description.title.toString() }

    protected val MediaController.state: Int? get() = playbackState?.state

    /** Where playback is now: a playing session reports a position and when it was true. */
    protected fun MediaController.positionNow(): Long {
        val s = playbackState ?: return 0
        if (s.state != PlaybackState.STATE_PLAYING) return s.position
        val since = android.os.SystemClock.elapsedRealtime() - s.lastPositionUpdateTime
        return s.position + (since * s.playbackSpeed).toLong()
    }

    protected fun waitFor(what: String, condition: () -> Boolean) {
        val deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(TIMEOUT_S)
        while (System.nanoTime() < deadline) {
            if (condition()) return
            Thread.sleep(100)
        }
        throw AssertionError("Waited ${TIMEOUT_S}s for $what (state ${controller?.playbackState})")
    }

    protected companion object {
        const val TIMEOUT_S = 30L
        const val SAMPLE_RATE = 16_000
        const val AUDIO_SECONDS = 120
        const val START_MS = 20_000L
    }
}
