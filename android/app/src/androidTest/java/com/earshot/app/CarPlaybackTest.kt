package com.earshot.app

import android.content.ComponentName
import android.media.browse.MediaBrowser
import android.media.session.MediaController
import android.media.session.PlaybackState
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.earshot.app.data.db.DownloadState
import com.earshot.app.data.db.Episode
import com.earshot.app.data.db.Playlist
import com.earshot.app.data.db.Podcast
import com.earshot.app.playback.EpisodeMedia
import com.earshot.app.playback.PlaybackService
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import java.io.File
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import kotlin.math.PI
import kotlin.math.sin

/**
 * Car browsing and play / pause on an emulator (.github/workflows/emulator.yml), with a made-up library.
 *
 * It talks to PlaybackService through Android's own MediaBrowser and MediaController, the interface a car
 * uses, so the whole path is real: browse tree, tapping an episode, the queue, the player, saved progress.
 * It isn't Android Auto itself (that still needs the Desktop Head Unit or a car).
 */
@RunWith(AndroidJUnit4::class)
class CarPlaybackTest {
    private val instrumentation = InstrumentationRegistry.getInstrumentation()
    private val app get() = instrumentation.targetContext.applicationContext as EarshotApp
    private lateinit var browser: MediaBrowser
    private var controller: MediaController? = null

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
        if (::browser.isInitialized) instrumentation.runOnMainSync { browser.disconnect() }
    }

    @Test
    fun carShowsTheFourTabsAndWhatIsInThem() {
        assertEquals(EpisodeMedia.ROOT, browser.root)
        assertEquals(listOf("Queue", "New Episodes", "Playlists", "Podcasts"), titles(EpisodeMedia.ROOT))

        // The Queue tab: folders such as Speed may come first or last; the episodes keep the queue's order.
        assertEquals(listOf("one", "two"), children(EpisodeMedia.QUEUE).filter { it.isPlayable }.map { it.mediaId })
        assertEquals(listOf("Fresh Episode"), titles(EpisodeMedia.INBOX))
        assertEquals(listOf("Everything"), titles(EpisodeMedia.PLAYLISTS))

        // Pinned first, then by title.
        val shows = children(EpisodeMedia.PODCASTS)
        assertEquals(listOf("Zebra Hour", "Aardvark Almanac"), shows.map { it.description.title.toString() })
        assertTrue("Shows open as folders", shows.all { it.isBrowsable })
        assertEquals(setOf("one", "two"), children(shows.first().mediaId!!).map { it.mediaId }.toSet())
    }

    @Test
    fun tappingAnEpisodePlaysPausesResumesAndSavesThePlace() {
        val car = checkNotNull(controller)

        car.transportControls.playFromMediaId("two", null)
        waitFor("the episode to play") { car.state == PlaybackState.STATE_PLAYING }
        assertEquals("Episode Two", car.metadata?.description?.title?.toString())
        // It was left at 0:20, so it carries on from about there (never from the start).
        waitFor("the audio to move past 0:21") { car.positionNow() > START_MS + 1_000 }
        assertTrue("Started near its saved place, not at ${car.positionNow()}", car.positionNow() < START_MS + 15_000)

        car.transportControls.pause()
        waitFor("the pause") { car.state == PlaybackState.STATE_PAUSED }
        val pausedAt = car.playbackState!!.position
        Thread.sleep(1_500)
        assertEquals("Paused audio stays where it is", pausedAt, car.playbackState!!.position)
        waitFor("the place to be saved") { savedPosition("two") > START_MS }

        // Tapping an episode moves it to the top of the queue.
        assertEquals(listOf("two", "one"), runBlocking { app.repository.episodes.queueIds() })

        car.transportControls.play()
        waitFor("playing again") { car.state == PlaybackState.STATE_PLAYING }
        waitFor("the audio to move on after the pause") { car.positionNow() > pausedAt + 500 }
    }

    // ---- Made-up library ----

    private fun makeLibrary() = runBlocking {
        val db = app.db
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

    private fun savedPosition(id: String): Long =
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

    private fun children(parentId: String): List<MediaBrowser.MediaItem> {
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

    private fun titles(parentId: String): List<String> = children(parentId).map { it.description.title.toString() }

    private val MediaController.state: Int? get() = playbackState?.state

    /** Where playback is now: a playing session reports a position and when it was true. */
    private fun MediaController.positionNow(): Long {
        val s = playbackState ?: return 0
        if (s.state != PlaybackState.STATE_PLAYING) return s.position
        val since = android.os.SystemClock.elapsedRealtime() - s.lastPositionUpdateTime
        return s.position + (since * s.playbackSpeed).toLong()
    }

    private fun waitFor(what: String, condition: () -> Boolean) {
        val deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(TIMEOUT_S)
        while (System.nanoTime() < deadline) {
            if (condition()) return
            Thread.sleep(100)
        }
        throw AssertionError("Waited ${TIMEOUT_S}s for $what (state ${controller?.playbackState})")
    }

    private companion object {
        const val TIMEOUT_S = 30L
        const val SAMPLE_RATE = 16_000
        const val AUDIO_SECONDS = 120
        const val START_MS = 20_000L
    }
}
