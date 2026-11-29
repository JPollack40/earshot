package com.earshot.app.data

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/** Row 32 (D3): the one search field's rules (the shared cases are in SharedVectorsTest.globalSearch). */
class GlobalSearchTest {
    @Test fun wordsCanBeInAnyField() {
        assertEquals(GlobalSearch.TITLE_SOME, GlobalSearch.rank("The Ezra Klein Show", "New York Times Opinion", "ezra times"))
        assertEquals(0, GlobalSearch.rank("The Ezra Klein Show", "New York Times Opinion", "ezra radiolab"))
    }

    @Test fun showNotesMatchRanksBelowTitle() {
        val episodes = listOf(
            "Notes only" to "We talk about the octomom story",
            "Octomom, ten years on" to "",
        )
        val out = GlobalSearch.ranked(episodes, "octomom", { it.first }, { it.second }).map { it.first }
        assertEquals(listOf("Octomom, ten years on", "Notes only"), out)
    }

    @Test fun curlyQuotesMatchStraight() {
        assertTrue(GlobalSearch.rank("Where’s Waldo", "", "where's") > 0)
        assertTrue(GlobalSearch.rank("Where's Waldo", "", "where’s") > 0)
    }

    @Test fun wordStarts() {
        assertTrue(GlobalSearch.startsWord("the ezra klein show", "klein"))
        assertFalse(GlobalSearch.startsWord("the ezra klein show", "lein"))
        assertTrue(GlobalSearch.startsWord("ai-generated", "generated"))
    }

    @Test fun recentKeepsEight() {
        var list = emptyList<String>()
        for (i in 1..12) list = GlobalSearch.addRecent(list, "q$i")
        assertEquals(GlobalSearch.RECENT_MAX, list.size)
        assertEquals("q12", list.first())
        assertEquals("q5", list.last())
    }
}
