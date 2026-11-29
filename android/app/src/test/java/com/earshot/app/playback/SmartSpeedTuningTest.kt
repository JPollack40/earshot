package com.earshot.app.playback

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/** Row 28 (B11): Smart Speed strengths, and more of each pause kept at high speed. */
class SmartSpeedTuningTest {
    @Test fun normalIsTheOldSetting() {
        val p = SmartSpeedTuning.params(SmartSpeedStrength.NORMAL, fast = false)
        assertEquals(150_000L, p.minimumSilenceUs)
        assertEquals(0.25f, p.retentionRatio, 0.0001f)
        assertEquals(500_000L, p.maxKeepUs)
    }

    @Test fun strengthsOrderFromGentleToStrong() {
        val g = SmartSpeedTuning.params(SmartSpeedStrength.GENTLE, false)
        val n = SmartSpeedTuning.params(SmartSpeedStrength.NORMAL, false)
        val s = SmartSpeedTuning.params(SmartSpeedStrength.STRONG, false)
        assertTrue(g.retentionRatio > n.retentionRatio && n.retentionRatio > s.retentionRatio)
        assertTrue(g.minimumSilenceUs > n.minimumSilenceUs && n.minimumSilenceUs > s.minimumSilenceUs)
        assertTrue(g.maxKeepUs > n.maxKeepUs && n.maxKeepUs > s.maxKeepUs)
    }

    @Test fun highSpeedKeepsMoreOfEachPause() {
        for (st in SmartSpeedStrength.entries) {
            val slow = SmartSpeedTuning.params(st, false)
            val fast = SmartSpeedTuning.params(st, true)
            assertTrue(fast.retentionRatio > slow.retentionRatio)
            assertTrue(fast.retentionRatio <= 1f)
            assertTrue(fast.maxKeepUs > slow.maxKeepUs)
            assertEquals(slow.minimumSilenceUs, fast.minimumSilenceUs)
        }
    }

    @Test fun fastFromOnePointFive() {
        assertFalse(SmartSpeedTuning.isFast(1.4f))
        assertTrue(SmartSpeedTuning.isFast(1.5f))
        assertTrue(SmartSpeedTuning.isFast(2.0f))
    }

    @Test fun indexPicksTheMatchingVariant() {
        assertEquals(6, SmartSpeedTuning.variants.size)
        for (st in SmartSpeedStrength.entries) for (speed in listOf(1.0f, 2.0f)) {
            assertEquals(SmartSpeedTuning.params(st, SmartSpeedTuning.isFast(speed)), SmartSpeedTuning.variants[SmartSpeedTuning.index(st, speed)])
        }
    }

    @Test fun keysRoundTripAndUnknownIsNormal() {
        for (st in SmartSpeedStrength.entries) assertEquals(st, SmartSpeedStrength.of(st.key))
        assertEquals(SmartSpeedStrength.NORMAL, SmartSpeedStrength.of(null))
        assertEquals(SmartSpeedStrength.NORMAL, SmartSpeedStrength.of("turbo"))
        assertEquals(null, SmartSpeedStrength.ofOrNull(null))
        assertEquals(SmartSpeedStrength.STRONG, SmartSpeedStrength.ofOrNull("strong"))
    }
}
