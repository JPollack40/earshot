package com.earshot.app.data.ai

import com.earshot.app.data.transcript.Segment
import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

/** Phase 19: learned intros, muted topics and highlights, against the cases the web player also runs (shared/test-vectors/). */
class SkipSpansTest {
    private fun vectors(name: String): JSONObject {
        val file = generateSequence(File("").absoluteFile) { it.parentFile }
            .map { File(it, "shared/test-vectors/$name") }
            .first { it.exists() }
        return JSONObject(file.readText())
    }

    private fun JSONArray.strings() = (0 until length()).map { getString(it) }
    private fun JSONArray.objects() = (0 until length()).map { getJSONObject(it) }
    private fun JSONArray.arrays() = (0 until length()).map { getJSONArray(it) }
    private fun JSONArray.segments() = objects().map { Segment(it.getLong("s"), it.getLong("e"), it.getString("t")) }

    @Test fun repeatedIntro() {
        for (c in vectors("repeatedIntro.json").getJSONArray("cases").objects()) {
            val found = RepeatedIntro.find(c.getString("show"), c.getJSONArray("episode").segments(), c.getJSONArray("others").arrays().map { it.segments() })
            assertEquals(c.getString("name"), c.getJSONArray("spans").arrays().map { it.getLong(0) to it.getLong(1) }, found.map { it.startMs to it.endMs })
            assertTrue(found.all { it.type == AdSpan.INTRO })
        }
    }

    @Test fun mutedTopics() {
        val v = vectors("mutedTopics.json")
        for (c in v.getJSONArray("parse").objects()) assertEquals(c.getJSONArray("out").strings(), MutedTopics.parse(c.getString("in")))
        for (c in v.getJSONArray("unchecked").objects()) {
            assertEquals(c.getJSONArray("out").strings(), MutedTopics.unchecked(c.getJSONArray("muted").strings(), c.getJSONArray("asked").strings()))
        }
    }

    @Test fun aTopicTakenOffTheListLosesItsButton() {
        val r = MutedTopics.Result(listOf("Election", "crypto"), listOf(AdSpan(0, 60_000, "Election", AdSpan.TOPIC), AdSpan(90_000, 120_000, "crypto", AdSpan.TOPIC)))
        assertEquals(listOf("Election"), MutedTopics.active(r, listOf("election")).map { it.label })
        assertEquals(emptyList<AdSpan>(), MutedTopics.active(null, listOf("election")))
    }

    @Test fun highlightsPreview() {
        val v = vectors("highlights.json")
        val ranges = v.getJSONArray("ranges").arrays().map { Highlight(it.getLong(0), it.getLong(1), "") }
        for (c in v.getJSONArray("cases").objects()) {
            val name = c.getString("name")
            assertEquals(name, if (c.isNull("to")) null else c.getLong("to"), HighlightsPlan.step(ranges, c.getLong("at")))
            assertEquals(name, c.getInt("index"), HighlightsPlan.index(ranges, c.getLong("at")))
        }
    }

    @Test fun soundbitesInOrderWithoutOverlapsOrOddLengths() {
        val clips = listOf(
            Triple(90_000L, 30_000L, "Second"), Triple(10_000L, 20_000L, " First "), Triple(100_000L, 30_000L, "Overlaps"),
            Triple(200_000L, 1_000L, "Too short"), Triple(300_000L, 900_000L, "Too long"), Triple(400_000L, 15_000L, ""),
        )
        assertEquals(
            listOf(Highlight(10_000, 30_000, "First"), Highlight(90_000, 120_000, "Second"), Highlight(400_000, 415_000, "Clip")),
            HighlightsPlan.fromSoundbites(clips),
        )
        assertEquals("one clip is no preview", emptyList<Highlight>(), HighlightsPlan.fromSoundbites(clips.take(1)))
    }

    @Test fun storedShapes() {
        val made = listOf(Highlight(1_000, 21_000, "One"), Highlight(60_000, 90_000, "Two"))
        assertEquals(made, EpisodeAiStore.parseHighlights(EpisodeAiStore.highlightsJson(made)))
        val t = EpisodeAiStore.parseTopics("""{"asked":["election"],"topics":[{"start":5000,"end":65000,"label":"election"},{"start":9,"end":3,"label":"election"}]}""")
        assertEquals(MutedTopics.Result(listOf("election"), listOf(AdSpan(5_000, 65_000, "election", AdSpan.TOPIC))), t)
    }
}
