package com.earshot.app.playback

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** Row 25 (A17): the sleep timer survives a restart, and episodes ending under it are held. */
class SleepTimerStoreTest {
    private val now = 1_800_000_000_000L
    private val hour = 60L * 60 * 1000

    @Test fun runningTimerComesBackWithItsEndTime() {
        val s = SavedSleepTimer(SavedSleepTimer.KIND_AT, endsAtMs = now + 12 * 60_000, setAtMs = now - 18 * 60_000)
        assertEquals(SleepTimer.At(now + 12 * 60_000), SavedSleepTimer.restore(s, now))
    }

    @Test fun expiredTimerIsOff() {
        val s = SavedSleepTimer(SavedSleepTimer.KIND_AT, endsAtMs = now - 1, setAtMs = now - hour)
        assertEquals(SleepTimer.Off, SavedSleepTimer.restore(s, now))
        assertEquals(SleepTimer.Off, SavedSleepTimer.restore(null, now))
        assertEquals(SleepTimer.Off, SavedSleepTimer.restore(SavedSleepTimer("nonsense", now + hour, now), now))
    }

    @Test fun endOfEpisodeComesBackOnlyTheSameNight() {
        val recent = SavedSleepTimer(SavedSleepTimer.KIND_END_OF_EPISODE, setAtMs = now - 2 * hour)
        val old = SavedSleepTimer(SavedSleepTimer.KIND_END_OF_EPISODE, setAtMs = now - 13 * hour)
        val future = SavedSleepTimer(SavedSleepTimer.KIND_END_OF_EPISODE, setAtMs = now + hour) // clock changed
        assertEquals(SleepTimer.EndOfEpisode, SavedSleepTimer.restore(recent, now))
        assertEquals(SleepTimer.Off, SavedSleepTimer.restore(old, now))
        assertEquals(SleepTimer.Off, SavedSleepTimer.restore(future, now))
    }

    @Test fun savedTimerRoundTrips() {
        val s = SavedSleepTimer(SavedSleepTimer.KIND_AT, now + 5, now, "ep-1", 1_234_000)
        assertEquals(s, SavedSleepTimer.fromJson(SavedSleepTimer.toJson(s)))
        val noEpisode = SavedSleepTimer(SavedSleepTimer.KIND_END_OF_EPISODE, 0, now, null, 0)
        assertEquals(noEpisode, SavedSleepTimer.fromJson(SavedSleepTimer.toJson(noEpisode)))
        assertNull(SavedSleepTimer.fromJson(null))
        assertNull(SavedSleepTimer.fromJson("not json"))
    }

    @Test fun onlyAnEndUnderARunningTimerIsHeld() {
        assertTrue(SleepHold.shouldHold(atEnd = true, timer = SleepTimer.At(now + 1)))
        assertTrue(SleepHold.shouldHold(atEnd = true, timer = SleepTimer.EndOfEpisode))
        assertFalse(SleepHold.shouldHold(atEnd = true, timer = SleepTimer.Off))
        // Marked played, skipped to the end, or an ad skip past the end: her own action, not held.
        assertFalse(SleepHold.shouldHold(atEnd = false, timer = SleepTimer.At(now + 1)))
    }

    @Test fun notFinishedGoesBackToWhereTheTimerWasSet() {
        val s = SavedSleepTimer(SavedSleepTimer.KIND_AT, now + 1, now, "ep-1", 2_400_000)
        assertEquals(2_400_000L, SleepHold.resumePosition("ep-1", s))
        assertEquals(0L, SleepHold.resumePosition("ep-2", s)) // started after the timer was set
        assertEquals(0L, SleepHold.resumePosition("ep-1", null))
    }

    @Test fun heldListRoundTripsWithoutDuplicates() {
        val a = HeldEpisode("ep-1", "The \"Big\" One", "Radiolab", 60_000)
        val b = HeldEpisode("ep-2", "Hard Fork 101", "Hard Fork", 0)
        val list = SleepHold.add(SleepHold.add(SleepHold.add(emptyList(), a), b), a.copy(resumeMs = 5))
        assertEquals(listOf(b, a.copy(resumeMs = 5)), list)
        assertEquals(list, SleepHold.listFromJson(SleepHold.listToJson(list)))
        assertEquals(emptyList<HeldEpisode>(), SleepHold.listFromJson("[{\"title\":\"no id\"}]"))
        assertEquals(emptyList<HeldEpisode>(), SleepHold.listFromJson("{"))
    }

    @Test fun endOfChapterComesBackOnlyTheSameNight() {
        val recent = SavedSleepTimer(SavedSleepTimer.KIND_END_OF_CHAPTER, setAtMs = now - 2 * hour)
        val old = SavedSleepTimer(SavedSleepTimer.KIND_END_OF_CHAPTER, setAtMs = now - 13 * hour)
        assertEquals(SleepTimer.EndOfChapter, SavedSleepTimer.restore(recent, now))
        assertEquals(SleepTimer.Off, SavedSleepTimer.restore(old, now))
        val back = SavedSleepTimer.fromJson(SavedSleepTimer.toJson(recent))
        assertEquals(recent, back)
    }
}
