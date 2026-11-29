package com.earshot.app.data.labs

import com.earshot.app.playback.AudioProfile
import com.earshot.app.playback.Output
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class LevelMemoryTest {
    private val day = 24 * 3600 * 1000L
    private val now = 200 * day
    private val plain = AudioProfile(1f, false, false)

    /** [n] sessions spread over [days] days, ending yesterday. */
    private fun sessions(n: Int, days: Int, make: (Long) -> LevelSample): List<LevelSample> =
        (0 until n).map { i -> make(now - day - (days.toLong() * day * (n - 1 - i)) / (n - 1).coerceAtLeast(1)) }

    private fun car(at: Long, speed: Float = 1.3f, vb: Boolean = true) = LevelSample(at, Output.CAR, 1, false, speed, false, vb)
    private fun buds(at: Long, show: Long, speed: Float = 1f, volume: Int = 8) = LevelSample(at, Output.HEADPHONES, show, false, speed, false, false, volume, 15)

    private fun suggest(s: List<LevelSample>, lastAt: Long = 0, declined: Set<String> = emptySet(), carNow: AudioProfile = plain, own: Set<Long> = emptySet()) =
        LevelMemory.suggest(s, now, lastAt, declined, carNow, own, emptySet())

    @Test fun suggestsACarProfileAfterTwoWeeksOfTheSameChoice() {
        val s = suggest(sessions(10, 15) { car(it) })
        assertEquals(LevelSuggestion.CarProfile(AudioProfile(1.3f, false, true), 10, 15), s)
        assertTrue(LevelMemory.text(s!!, "", profilesOn = false).startsWith("In the car you usually listen at 1.3× with Voice Boost on and Smart Speed off (10 drives over 15 days)."))
    }

    @Test fun notTooSoonNotTooFewNotInconsistent() {
        assertNull(suggest(sessions(9, 20) { car(it) }))
        assertNull(suggest(sessions(12, 10) { car(it) }))
        val mixed = sessions(10, 20) { car(it) }.mapIndexed { i, x -> if (i % 3 == 0) x.copy(speed = 1f) else x }
        assertNull(suggest(mixed))
    }

    @Test fun nothingWhenTheCarAlreadyHasItDeclinedOrWithinAMonth() {
        val s = sessions(10, 15) { car(it) }
        assertNull(suggest(s, carNow = AudioProfile(1.3f, false, true)))
        assertNull(suggest(s, declined = setOf(LevelSuggestion.CarProfile(AudioProfile(1.3f, false, true), 0, 0).key)))
        assertNull(suggest(s, lastAt = now - 29 * day))
        assertTrue(suggest(s, lastAt = now - 31 * day) is LevelSuggestion.CarProfile)
    }

    @Test fun suggestsAShowsOwnSettingWhenItDiffersFromTheRest() {
        val s = sessions(12, 20) { buds(it, show = 5, speed = 1.5f) } + sessions(12, 20) { buds(it + 1000, show = 6) }
        val got = suggest(s)
        assertEquals(LevelSuggestion.ShowSettings(5, AudioProfile(1.5f, false, false), 12, 20), got)
        assertTrue(LevelMemory.text(got!!, "Hard Fork", true).contains("Keep that as Hard Fork's own setting?"))
        // Not for a show that already has its own settings (its sessions are recorded as such).
        val owned = s.map { if (it.podcastId == 5L) it.copy(ownAudio = true) else it }
        assertNull(suggest(owned, own = setOf(5)))
    }

    @Test fun suggestsVoiceBoostForAShowSheAlwaysTurnsUp() {
        val s = sessions(12, 20) { buds(it, show = 5, volume = 11) } + sessions(12, 20) { buds(it + 1000, show = 6, volume = 8) }
        val got = suggest(s)
        assertEquals(LevelSuggestion.ShowLouder(5, 3, 12, 20), got)
        assertTrue(LevelMemory.text(got!!, "Radiolab", true).startsWith("You turn Radiolab up about 3 volume steps"))
        // Already boosted: nothing.
        assertNull(LevelMemory.suggest(s, now, 0, emptySet(), plain, emptySet(), setOf(5L)))
    }

    @Test fun carVolumeIsIgnored() {
        val s = sessions(12, 20) { LevelSample(it, Output.CAR, 5, true, 1f, false, false, 15, 15) } +
            sessions(12, 20) { buds(it + 1000, show = 6, volume = 8) }
        assertNull(suggest(s))
    }

    @Test fun samplesRoundTrip() {
        val list = listOf(car(5), buds(9, 3, 1.25f, 11))
        assertEquals(list, LevelMemory.fromJson(LevelMemory.toJson(list)))
        assertEquals(emptyList<LevelSample>(), LevelMemory.fromJson("[{\"o\":\"BOAT\"}]"))
        assertEquals("1.25× with Voice Boost off and Smart Speed on", LevelMemory.describe(AudioProfile(1.25f, true, false)))
    }
}
