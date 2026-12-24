package com.earshot.app.data.feed

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class FeedMoveTest {
    private val old = "https://old.example/feed"
    private val new = "https://new.example/feed"

    private fun episodes(vararg guids: String) = guids.mapIndexed { i, g ->
        ParsedEpisode(g, g, "", (100 - i).toLong(), "https://a.example/$g.mp3", null, 0, null, null, null, null)
    }

    @Test fun aNewAddressIsWorthChecking() = assertEquals(new, FeedMove.candidate(" $new ", old, old))

    @Test fun nothingToFollow() {
        assertNull(FeedMove.candidate(null, old, old))
        assertNull(FeedMove.candidate(old, old, old))
        assertNull(FeedMove.candidate("not an address", old, old))
        assertNull(FeedMove.candidate("file:///etc/hosts", old, old))
        assertNull(FeedMove.candidate("http://new.example/feed", old, old)) // https to http
    }

    @Test fun twoFeedsNamingEachOtherDontTakeTurns() = assertNull(FeedMove.candidate(old, new, old))

    @Test fun sameShowNeedsMostOfTheSameEpisodeIds() {
        assertTrue(FeedMove.sameShow(episodes("a", "b", "c"), episodes("x", "a", "b")))
        assertFalse(FeedMove.sameShow(episodes("a", "b", "c"), episodes("1", "2", "3", "a")))
        assertFalse(FeedMove.sameShow(emptyList(), episodes("a")))
    }

    @Test fun onlyTheNewestTenCount() {
        val long = episodes(*(1..200).map { "e$it" }.toTypedArray())
        assertTrue(FeedMove.sameShow(long, long.take(12))) // a new host that lists fewer episodes
    }
}
