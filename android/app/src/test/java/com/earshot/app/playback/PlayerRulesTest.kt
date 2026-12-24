package com.earshot.app.playback

import android.net.Uri
import androidx.annotation.OptIn
import androidx.media3.common.C
import androidx.media3.common.MediaItem
import androidx.media3.common.PlaybackException
import androidx.media3.common.Player
import androidx.media3.common.util.UnstableApi
import androidx.media3.exoplayer.ExoPlayer
import androidx.media3.test.utils.TestExoPlayerBuilder
import androidx.media3.test.utils.robolectric.RobolectricUtil.runMainLooperUntil
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import org.junit.runner.RunWith
import java.io.File
import java.nio.ByteBuffer
import java.nio.ByteOrder
import kotlin.math.abs

/**
 * Earshot's own player rules on a real ExoPlayer (Media3's test player, whose clock runs as fast as the
 * test does): what skip, next, previous and a tap in the car's queue do, and that an episode stops at its
 * end. A Media3 upgrade that changes any of this fails here. The whole service, with sound and a library,
 * is tested on the emulator (androidTest, PlaybackRulesTest).
 */
@OptIn(UnstableApi::class)
@RunWith(AndroidJUnit4::class)
class PlayerRulesTest {
    @get:Rule val folder = TemporaryFolder()

    private lateinit var exo: ExoPlayer
    private lateinit var player: SkipLengthPlayer
    private lateinit var queue: List<MediaItem>

    @Before
    fun setUp() {
        queue = listOf("one", "two", "three").map { id ->
            MediaItem.Builder().setMediaId(id).setUri(Uri.fromFile(wav(id))).build()
        }
        exo = TestExoPlayerBuilder(ApplicationProvider.getApplicationContext()).build()
        exo.setPauseAtEndOfMediaItems(true) // as PlaybackService does
        player = SkipLengthPlayer(exo)
        player.backMs = 10_000
        player.forwardMs = 20_000
    }

    @After
    fun tearDown() = exo.release()

    @Test
    fun skipsUseTheChosenLengthsAndStayInsideTheEpisode() {
        load(startMs = 30_000)

        player.seekForward()
        assertAt("one", 50_000)
        player.seekForward()
        assertAt("one", EPISODE_MS) // 70 s would be past the end
        player.seekTo(4_000)
        player.seekBack()
        assertAt("one", 0)

        // The lengths follow the podcast, so they can change while it plays.
        player.forwardMs = 5_000
        player.seekForward()
        assertAt("one", 5_000)
        assertEquals(10_000, player.seekBackIncrement)
        assertEquals(5_000, player.seekForwardIncrement)
    }

    @Test
    fun nextAndPreviousButtonsSkipByTimeAndNeverChangeEpisode() {
        load(startMs = 20_000)

        player.seekToNext()
        assertAt("one", 40_000)
        player.seekToPrevious()
        assertAt("one", 30_000)
        player.seekToNextMediaItem()
        assertAt("one", 50_000)
        player.seekToPreviousMediaItem()
        assertAt("one", 40_000)
    }

    @Test
    fun nextDuringAnAdIsLeftToTheService() {
        load(startMs = 20_000)
        var asked = 0
        player.onNext = { asked++; true }

        player.seekToNext()

        assertEquals(1, asked)
        assertAt("one", 20_000)
    }

    @Test
    fun skipBackLandsOnTheSentenceStart() {
        load(startMs = 30_000)
        player.snapBack = { raw, from ->
            assertEquals(20_000, raw)
            assertEquals(30_000, from)
            raw - 1_500
        }

        player.seekBack()

        assertAt("one", 18_500)
    }

    @Test
    fun pickingAnotherEpisodeAsksTheServiceInsteadOfSeeking() {
        load(startMs = 20_000)
        val picked = mutableListOf<Int>()
        player.onJump = { picked += it }

        player.seekTo(2, 0)
        player.seekToDefaultPosition(1)

        assertEquals(listOf(2, 1), picked)
        assertAt("one", 20_000)
        // Within the playing episode it is a plain seek.
        player.seekTo(0, 45_000)
        assertEquals(listOf(2, 1), picked)
        assertAt("one", 45_000)
    }

    @Test
    fun anEpisodeStopsAtItsEndInsteadOfRunningIntoTheNext() {
        load(startMs = 50_000)
        val reasons = mutableListOf<Int>()
        exo.addListener(object : Player.Listener {
            override fun onPlayWhenReadyChanged(playWhenReady: Boolean, reason: Int) {
                if (!playWhenReady) reasons += reason
            }
        })

        player.play()
        runMainLooperUntil { !exo.playWhenReady }

        // The service hears this reason, marks the episode played and loads the next at its saved place.
        assertEquals(listOf(Player.PLAY_WHEN_READY_CHANGE_REASON_END_OF_MEDIA_ITEM), reasons)
        assertEquals("one", exo.currentMediaItem?.mediaId)
        assertTrue("Stopped at ${exo.currentPosition}", abs(exo.currentPosition - EPISODE_MS) < 100)
    }

    @Test
    fun aSpeedOrChapterFromTheCarsListDoesNotReloadTheEpisode() {
        load(startMs = 20_000)
        player.play()

        // A speed: the same episodes, at the same place. Nothing happens to the audio.
        player.keepLoadedOnce = true
        player.setMediaItems(queue, 0, player.currentPosition)
        assertEquals(Player.STATE_READY, exo.playbackState)
        assertFalse("Used once", player.keepLoadedOnce)

        // A chapter: the same episodes, elsewhere. It seeks and goes on playing.
        player.keepLoadedOnce = true
        player.setMediaItems(queue, 0, 45_000)
        assertAt("one", 45_000)
        assertTrue(exo.playWhenReady)

        // Another episode is loaded as usual, even with the flag set.
        player.keepLoadedOnce = true
        player.setMediaItems(queue.reversed(), 0, 5_000)
        assertEquals("three", exo.currentMediaItem?.mediaId)
        assertEquals(5_000, exo.currentPosition)
    }

    @Test
    fun aMissingFileGivesThePlainSentenceAndKeepsThePlace() {
        val gone = MediaItem.Builder().setMediaId("gone").setUri(Uri.fromFile(File(folder.root, "gone.wav"))).build()
        player.friendlyError = { e ->
            PlaybackErrors.message(PlaybackErrors.classify(e.errorCode, httpStatus = null, unsupported = false))
        }

        player.setMediaItems(listOf(gone), 0, 25_000)
        player.prepare()
        runMainLooperUntil { exo.playerError != null }

        val shown = checkNotNull(player.playerError)
        assertEquals(PlaybackException.ERROR_CODE_IO_FILE_NOT_FOUND, shown.errorCode)
        assertEquals(PlaybackErrors.message(PlaybackErrors.Kind.LOCAL_FILE), shown.message)
        assertNotNull("The real cause stays for the problem report", shown.cause)
        assertEquals(Player.STATE_IDLE, exo.playbackState)
        assertEquals(25_000, exo.currentPosition)
    }

    private fun load(startMs: Long) {
        player.setMediaItems(queue, 0, startMs)
        player.prepare()
        runMainLooperUntil { exo.playbackState == Player.STATE_READY && exo.duration != C.TIME_UNSET }
        assertEquals(EPISODE_MS, exo.duration)
        assertAt("one", startMs)
    }

    private fun assertAt(id: String, positionMs: Long) {
        assertEquals(id, exo.currentMediaItem?.mediaId)
        // Media3 keeps a seek to the very end 1 ms inside the episode.
        assertTrue("At ${exo.currentPosition}, not $positionMs", exo.currentPosition in positionMs - 1..positionMs)
    }

    /** One minute of 8 kHz mono silence; only its length matters here. */
    private fun wav(id: String): File {
        val bytes = (EPISODE_MS / 1000 * RATE * 2).toInt()
        val b = ByteBuffer.allocate(44 + bytes).order(ByteOrder.LITTLE_ENDIAN)
        b.put("RIFF".toByteArray()).putInt(36 + bytes).put("WAVE".toByteArray())
        b.put("fmt ".toByteArray()).putInt(16).putShort(1).putShort(1)
        b.putInt(RATE).putInt(RATE * 2).putShort(2).putShort(16)
        b.put("data".toByteArray()).putInt(bytes)
        return folder.newFile("$id.wav").apply { writeBytes(b.array()) }
    }

    private companion object {
        const val RATE = 8_000
        const val EPISODE_MS = 60_000L
    }
}
