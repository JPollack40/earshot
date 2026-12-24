package com.earshot.app.data.labs

import com.earshot.app.data.ai.AdSpan
import com.earshot.app.data.history.JumpCause
import com.earshot.app.data.history.JumpEntry
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class AdQuestionsTest {
    private fun s(m: Int, sec: Int) = (m * 60L + sec) * 1000
    private fun j(at: Long, from: Long, to: Long, cause: String = JumpCause.SKIP) = JumpEntry(at, from, to, cause)

    @Test fun asksAboutOneSkipOfAnAdsLength() {
        val jumps = listOf(j(1_000, s(12, 10), s(14, 5), JumpCause.SEEK))
        assertEquals(s(12, 10) to s(14, 5), AdQuestions.pick(jumps, emptyList()))
        assertEquals("You skipped 12:10 to 14:05. Was that an ad?", AdQuestions.question(AdQuestion("e", 1, "", "", s(12, 10), s(14, 5), null)))
    }

    @Test fun skipPressesInARowAreOneSkip() {
        // Four 30 s presses, a couple of seconds apart, each from just after where the last one landed.
        val jumps = (0 until 4).map { i -> j(10_000L + i * 2_000, s(20, 0) + i * 31_000L, s(20, 30) + i * 31_000L) }
        val (from, to) = AdQuestions.pick(jumps, emptyList())!!
        assertEquals(s(20, 0), from)
        assertEquals(s(20, 30) + 3 * 31_000L, to)
    }

    @Test fun tooShortTooLongBackwardsOrNotHerOwnAreLeftOut() {
        assertNull(AdQuestions.pick(listOf(j(1, s(5, 0), s(5, 10))), emptyList()), "10 s")
        assertNull(AdQuestions.pick(listOf(j(1, s(5, 0), s(40, 0))), emptyList()), "35 minutes")
        assertNull(AdQuestions.pick(listOf(j(1, s(14, 5), s(12, 10))), emptyList()), "backwards")
        assertNull(AdQuestions.pick(listOf(j(1, s(12, 10), s(14, 5), JumpCause.CHAPTER)), emptyList()), "a chapter")
        assertNull(AdQuestions.pick(listOf(j(1, s(12, 10), s(14, 5), JumpCause.AD)), emptyList()), "Earshot's own ad skip")
    }

    @Test fun leavesOutSkipsFoundAdsCoverOrAlreadyAnswered() {
        val jumps = listOf(j(1, s(12, 10), s(14, 5)))
        assertNull(AdQuestions.pick(jumps, listOf(AdSpan(s(12, 0), s(14, 0), "Ad"))))
        assertEquals(s(12, 10) to s(14, 5), AdQuestions.pick(jumps, listOf(AdSpan(s(13, 50), s(15, 0), "Ad"))))
        assertNull(AdQuestions.pick(jumps, emptyList(), answered = listOf(s(12, 10) to s(14, 5))))
    }

    @Test fun theLongestCandidateWins() {
        val jumps = listOf(j(1, s(2, 0), s(2, 40)), j(100_000, s(30, 0), s(32, 30)))
        assertEquals(s(30, 0) to s(32, 30), AdQuestions.pick(jumps, emptyList()))
    }

    @Test fun markedAdsJoinTheFoundAds() {
        val found = listOf(AdSpan(s(40, 0), s(41, 0), "Ad"))
        val marked = listOf(MarkedAd("e", 1, s(12, 10), s(14, 5), 0))
        val merged = AdQuestions.merge(found, marked)!!
        assertEquals(listOf(s(12, 10), s(40, 0)), merged.map { it.startMs })
        assertEquals(AdQuestions.LABEL, merged[0].label)
        assertNull(AdQuestions.merge(null, emptyList()))
        assertEquals(1, AdQuestions.merge(null, marked)!!.size)
    }

    @Test fun aShowHintNeedsTwoMarkedAdsNearEachOther() {
        fun m(start: Long) = MarkedAd("e$start", 1, start, start + 60_000, 0, "Hard Fork")
        assertNull(AdQuestions.hintText("Hard Fork", listOf(m(s(12, 0)))))
        assertNull(AdQuestions.hintStart(listOf(m(s(12, 0)), m(s(30, 0)))))
        val three = listOf(m(s(11, 40)), m(s(12, 0)), m(s(12, 30)), m(s(45, 0)))
        assertEquals("Ads on Hard Fork usually start near 12:00.", AdQuestions.hintText("Hard Fork", three))
        assertEquals(listOf("Ads on Hard Fork usually start near 12:00."), AdQuestions.hints(three))
    }

    @Test fun storedShapesRoundTrip() {
        val list = listOf(MarkedAd("e1", 7, 1_000, 61_000, 5, "99% Invisible"))
        assertEquals(list, AdQuestions.markedFromJson(AdQuestions.markedToJson(list)))
        val q = AdQuestion("e1", 7, "Episode", "Radiolab", 10_000, 70_000, null)
        assertEquals(q, AdQuestions.questionFromJson(AdQuestions.questionToJson(q)))
        assertEquals(emptyList<MarkedAd>(), AdQuestions.markedFromJson("not json"))
    }

    private fun assertNull(v: Any?, @Suppress("UNUSED_PARAMETER") why: String) = org.junit.Assert.assertNull(why, v)
}
