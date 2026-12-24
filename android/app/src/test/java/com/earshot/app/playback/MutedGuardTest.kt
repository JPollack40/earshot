package com.earshot.app.playback

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** Row 35 (B5): pause after 10 s at zero volume, back to where the sound stopped. */
class MutedGuardTest {
    @Test fun pausesAfterTenSecondsAtZeroAndGoesBack() {
        val g = MutedGuard(holdMs = 10_000)
        assertNull(g.sample(0, muted = false, episodeId = "e", positionMs = 60_000))
        assertNull(g.sample(1_000, muted = true, episodeId = "e", positionMs = 61_000))
        for (t in 2..10) assertNull(g.sample(t * 1_000L, muted = true, episodeId = "e", positionMs = 60_000L + t * 1_000))
        assertEquals(61_000L, g.sample(11_000, muted = true, episodeId = "e", positionMs = 71_000))
    }

    @Test fun volumeComingBackStartsAgain() {
        val g = MutedGuard(holdMs = 10_000)
        g.sample(0, true, "e", 1_000)
        assertNull(g.sample(9_000, true, "e", 10_000))
        assertNull(g.sample(10_000, false, "e", 11_000))
        assertNull(g.sample(15_000, true, "e", 16_000))
        assertNull(g.sample(24_000, true, "e", 25_000))
        assertEquals(16_000L, g.sample(25_000, true, "e", 26_000))
    }

    @Test fun anotherEpisodeStartsAgain() {
        val g = MutedGuard(holdMs = 10_000)
        g.sample(0, true, "a", 5_000)
        assertNull(g.sample(5_000, true, "b", 0))
        assertNull(g.sample(14_000, true, "b", 9_000))
        assertEquals(0L, g.sample(15_000, true, "b", 10_000))
    }

    @Test fun neverGoesPastWhereItIs() {
        val g = MutedGuard(holdMs = 1_000)
        g.sample(0, true, "e", 50_000)
        // She skipped back meanwhile: go back no further than where it is now.
        assertEquals(20_000L, g.sample(1_000, true, "e", 20_000))
    }

    @Test fun messageSaysWhy() {
        val m = MutedGuard.message("Radiolab: Shell Game", 754_000)
        assertTrue(m, m.contains("volume was at zero") && m.contains("12:34"))
    }
}
