package com.earshot.app.data.feed

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/** Row 28: replaced audio (A19) and conditional feed fetches (K2). */
class FeedChangesTest {
    @Test fun sameFileAndSizeIsNotReplaced() {
        assertFalse(AudioReplaced.replaced("https://a.example/ep1.mp3", 50_000_000, "https://a.example/ep1.mp3", 50_000_000))
    }

    @Test fun trackingPrefixOrTokenAloneIsNotReplaced() {
        assertFalse(AudioReplaced.replaced(
            "https://pfx.example/redirect/a.example/ep1.mp3?updated=1", 50_000_000,
            "https://other.example/x/a.example/ep1.mp3?updated=2", 50_000_000,
        ))
        // No sizes stated: only the file name counts.
        assertFalse(AudioReplaced.replaced("https://a.example/ep1.mp3?t=1", 0, "https://a.example/ep1.mp3?t=2", 0))
    }

    @Test fun newFileNameIsReplaced() {
        assertTrue(AudioReplaced.replaced("https://a.example/preview.mp3", 0, "https://a.example/full.mp3", 0))
    }

    @Test fun sizeChangeIsReplaced() {
        assertTrue(AudioReplaced.replaced("https://a.example/ep1.mp3?u=1", 5_000_000, "https://a.example/ep1.mp3?u=2", 60_000_000))
        // A few bytes (a tag edit) is not.
        assertFalse(AudioReplaced.replaced("https://a.example/ep1.mp3", 60_000_000, "https://a.example/ep1.mp3", 60_000_400))
        // One side without a size: unknown, not replaced.
        assertFalse(AudioReplaced.replaced("https://a.example/ep1.mp3", 0, "https://a.example/ep1.mp3", 60_000_000))
    }

    @Test fun fileName() {
        assertEquals("ep1.mp3", AudioReplaced.fileName("https://a.example/x/EP1.mp3?x=1#t=5"))
        assertEquals("", AudioReplaced.fileName(""))
    }

    @Test fun labelForAWeek() {
        val day = 24L * 60 * 60 * 1000
        assertFalse(AudioReplaced.showLabel(0, 10 * day))
        assertTrue(AudioReplaced.showLabel(10 * day, 12 * day))
        assertFalse(AudioReplaced.showLabel(10 * day, 18 * day))
    }

    @Test fun conditionalHeaders() {
        assertEquals(emptyMap<String, String>(), FeedValidators.requestHeaders(null, " "))
        assertEquals(
            mapOf("If-None-Match" to "\"abc\"", "If-Modified-Since" to "Sat, 28 Nov 2026 10:00:00 GMT"),
            FeedValidators.requestHeaders(" \"abc\" ", "Sat, 28 Nov 2026 10:00:00 GMT"),
        )
        assertEquals(null, FeedValidators.keep("x".repeat(600)))
        assertEquals("W/\"1\"", FeedValidators.keep(" W/\"1\" "))
    }
}
