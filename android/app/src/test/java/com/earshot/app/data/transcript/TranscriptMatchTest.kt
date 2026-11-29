package com.earshot.app.data.transcript

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/** Row 28 (A18): ad times from another copy of the audio. */
class TranscriptMatchTest {
    @Test fun knownLengthWithinTwoSecondsMatches() {
        assertFalse(TranscriptMatch.timingsOff(madeFromMs = 3_600_000, lastSegmentEndMs = 3_590_000, playedMs = 3_601_500))
    }

    @Test fun knownLengthOffByAnAdIsOff() {
        assertTrue(TranscriptMatch.timingsOff(madeFromMs = 3_600_000, lastSegmentEndMs = 3_590_000, playedMs = 3_630_000))
        assertTrue(TranscriptMatch.timingsOff(madeFromMs = 3_630_000, lastSegmentEndMs = 3_620_000, playedMs = 3_600_000))
    }

    @Test fun unknownLengthOnlyFlagsSpeechPastTheEnd() {
        // A feed transcript whose speech ends before this copy ends: can't tell, not flagged.
        assertFalse(TranscriptMatch.timingsOff(0, lastSegmentEndMs = 3_500_000, playedMs = 3_600_000))
        // Speech running 30 s past this copy's end: surely another copy.
        assertTrue(TranscriptMatch.timingsOff(0, lastSegmentEndMs = 3_630_000, playedMs = 3_600_000))
    }

    @Test fun unknownPlayedLengthIsNeverOff() {
        assertFalse(TranscriptMatch.timingsOff(3_600_000, 3_600_000, 0))
    }

    @Test fun sameTranscriptComingBack() {
        val a = listOf(Segment(0, 1_000, "hi"), Segment(1_000, 2_000, "there"))
        assertTrue(TranscriptMatch.sameTranscript("deepgram", a, "deepgram", a.map { it.copy() }))
        assertFalse(TranscriptMatch.sameTranscript("feed", a, "deepgram", a))
        assertFalse(TranscriptMatch.sameTranscript("deepgram", a, "deepgram", a.take(1)))
    }
}
