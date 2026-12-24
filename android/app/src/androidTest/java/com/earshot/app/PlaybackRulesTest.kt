package com.earshot.app

import android.media.session.MediaController
import android.media.session.PlaybackState
import android.os.Bundle
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.earshot.app.playback.EpisodeMedia
import com.earshot.app.playback.PlaybackErrors
import com.earshot.app.playback.PlayerButtons
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith

/**
 * Earshot's playback rules in the real service, with real sound: the queue moving on, skips, the extra
 * buttons, speed, the small rewind after a pause, and an episode that can't be reached. These are what a
 * Media3 upgrade is most likely to change without a build error.
 */
@RunWith(AndroidJUnit4::class)
class PlaybackRulesTest : PlaybackTestBase() {
    private val car: MediaController get() = checkNotNull(controller)

    @Test
    fun aFinishedEpisodeIsPlayedAndTheNextStartsAtItsOwnPlace() {
        setPosition("two", LENGTH_MS - 8_000)
        setPosition("one", 40_000)
        play("two")

        waitFor("the next episode") { title() == "Episode One" && car.state == PlaybackState.STATE_PLAYING }

        assertTrue("Started near its saved place, not at ${car.positionNow()}", car.positionNow() in 35_000..55_000)
        waitFor("the finished episode to be marked played") { episode("two").played }
        assertEquals(listOf("one"), queue())
        assertEquals("The new one isn't played yet", false, episode("one").played)
    }

    @Test
    fun theLastEpisodeInTheQueueEndsAndNothingElsePlays() {
        runBlocking { app.repository.removeFromQueue("one") }
        setPosition("two", LENGTH_MS - 8_000)
        play("two")

        waitFor("the episode to be marked played") { episode("two").played }
        waitFor("the sound to stop") { car.state != PlaybackState.STATE_PLAYING }
        Thread.sleep(2_000)

        assertTrue("Nothing starts by itself", car.state != PlaybackState.STATE_PLAYING)
        assertEquals(emptyList<String>(), queue())
    }

    @Test
    fun skipButtonsMoveByTheChosenLengthsAndNextNeverChangesEpisode() {
        play("two")
        pause()
        val from = car.playbackState!!.position

        car.transportControls.fastForward()
        waitForPosition(from + 30_000)
        car.transportControls.rewind()
        waitForPosition(from + 15_000)
        // Steering wheel and earbuds: next and previous skip by time too.
        car.transportControls.skipToNext()
        waitForPosition(from + 45_000)
        car.transportControls.skipToPrevious()
        waitForPosition(from + 30_000)

        assertEquals("Episode Two", title())
        assertEquals(PlaybackState.STATE_PAUSED, car.state)
    }

    @Test
    fun resumingAfterAPauseGoesBackALittle() {
        play("two")
        waitFor("some listening") { car.positionNow() > START_MS + 4_000 }
        pause()
        val pausedAt = car.playbackState!!.position
        Thread.sleep(1_500)

        car.transportControls.play()

        // Two seconds back after a short pause, so it starts before the place it was paused at.
        waitFor("the rewind") { car.state == PlaybackState.STATE_PLAYING && car.positionNow() < pausedAt - 500 }
        assertTrue("Only a little: ${car.positionNow()}, paused at $pausedAt", car.positionNow() > pausedAt - 4_000)
    }

    @Test
    fun bookmarkAndMarkPlayedButtonsWork() {
        play("two")
        car.transportControls.sendCustomAction(PlayerButtons.BOOKMARK, Bundle())
        waitFor("the bookmark") { bookmarks("two").isNotEmpty() }
        val at = bookmarks("two").single().positionMs
        assertTrue("Bookmarked where it played, not at $at", at in START_MS - 3_000..START_MS + 15_000)

        car.transportControls.sendCustomAction(PlayerButtons.MARK_PLAYED, Bundle())
        waitFor("the episode to be marked played") { episode("two").played }
        waitFor("the next episode") { title() == "Episode One" && car.state == PlaybackState.STATE_PLAYING }
        assertEquals(listOf("one"), queue())
    }

    @Test
    fun aSpeedFromTheCarsListChangesTheSpeedAndNothingElse() {
        play("two")
        waitFor("some listening") { car.positionNow() > START_MS + 2_000 }
        val before = car.positionNow()

        car.transportControls.playFromMediaId(EpisodeMedia.SPEED_PREFIX + 1.5f, null)

        waitFor("the new speed") { car.playbackState?.playbackSpeed == 1.5f && car.state == PlaybackState.STATE_PLAYING }
        assertEquals("Episode Two", title())
        assertTrue("It carries on from $before, not from ${car.positionNow()}", car.positionNow() >= before - 500)
        assertEquals(listOf("two", "one"), queue())
    }

    @Test
    fun anEpisodeThatCannotBeReachedSaysSoAndTheNextTapStillPlays() {
        car.transportControls.playFromMediaId("broken", null)
        waitFor("the error") { car.state == PlaybackState.STATE_ERROR }
        val said = car.playbackState?.errorMessage?.toString()
        assertEquals(PlaybackErrors.message(PlaybackErrors.Kind.NETWORK), said)
        assertEquals("It isn't marked played", false, episode("broken").played)

        play("two")
        assertEquals("Episode Two", title())
    }

    private fun play(id: String) {
        car.transportControls.playFromMediaId(id, null)
        waitFor("\"$id\" to play") { car.state == PlaybackState.STATE_PLAYING && title() == episode(id).title }
    }

    private fun pause() {
        car.transportControls.pause()
        waitFor("the pause") { car.state == PlaybackState.STATE_PAUSED }
    }

    /** Paused, so the place is exact but for rounding. */
    private fun waitForPosition(ms: Long) = waitFor("the place to be $ms") { kotlin.math.abs(car.positionNow() - ms) < 200 }

    private fun title() = car.metadata?.description?.title?.toString()

    private fun episode(id: String) = runBlocking { checkNotNull(app.repository.episodes.get(id)) }

    private fun queue() = runBlocking { app.repository.episodes.queueIds() }

    private fun bookmarks(id: String) = runBlocking { app.db.bookmarks().getForEpisode(id) }

    private fun setPosition(id: String, ms: Long) = runBlocking {
        app.repository.episodes.savePosition(id, ms, System.currentTimeMillis())
    }

    private companion object {
        const val LENGTH_MS = AUDIO_SECONDS * 1_000L
    }
}
