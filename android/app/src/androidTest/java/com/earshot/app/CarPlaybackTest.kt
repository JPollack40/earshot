package com.earshot.app

import android.media.session.PlaybackState
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.earshot.app.playback.EpisodeMedia
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith

/**
 * Car browsing and play / pause on an emulator (.github/workflows/emulator.yml), with a made-up library.
 *
 * It talks to PlaybackService through Android's own MediaBrowser and MediaController, the interface a car
 * uses, so the whole path is real: browse tree, tapping an episode, the queue, the player, saved progress.
 * It isn't Android Auto itself (that still needs the Desktop Head Unit or a car).
 */
@RunWith(AndroidJUnit4::class)
class CarPlaybackTest : PlaybackTestBase() {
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
}
