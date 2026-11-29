package com.earshot.app.data.social

import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

/** Row 33b: links and send rows. */
class FriendsTest {
    private val id = "3f2b6c1e-8a4d-4c1b-9b9e-2f6a1c0d7e55"

    @Test fun linkRoundTrips() {
        assertEquals(id, Friends.shareIdIn(Friends.link(id)))
        assertEquals("https://jpollack40.github.io/earshot/?share=$id", Friends.link(id))
    }

    @Test fun findsTheIdInSharedText() {
        assertEquals(id, Friends.shareIdIn("Hard Fork\nhttps://jpollack40.github.io/earshot/?x=1&share=${id.uppercase()}"))
        assertNull(Friends.shareIdIn("https://example.com/article"))
        assertNull(Friends.shareIdIn(null))
    }

    @Test fun parsesASendWithAMoment() {
        val o = JSONObject()
            .put("id", id)
            .put("sender_id", "a")
            .put("recipient_id", JSONObject.NULL)
            .put("sender_name", "Serena")
            .put("episode_id", "e1")
            .put("feed_url", "https://example.com/feed")
            .put("guid", "g1")
            .put("episode_title", "The octopus episode")
            .put("podcast_title", "Radiolab")
            .put("image_url", JSONObject.NULL)
            .put("audio_url", "https://example.com/1.mp3")
            .put("start_ms", 754000)
            .put("end_ms", 790000)
            .put("note", "listen to this")
            .put("opened_at", JSONObject.NULL)
        val s = Friends.parse(o)!!
        assertEquals(true, s.isLink)
        assertEquals(754000L, s.startMs)
        assertEquals(790000L, s.endMs)
        assertNull(s.episode.imageUrl)
        assertEquals(0L, s.openedAt)
        assertEquals("Radiolab", s.episode.podcastTitle)
        assertEquals(0L, s.finishedAt) // before 027 there's no finished_at at all
        assertEquals(true, Friends.parse(o.put("finished_at", "2026-11-28T10:00:00+00:00"))!!.finishedAt > 0)
    }

    @Test fun ticksOnlyFinishedSendsToMeNotTickedYet() = kotlinx.coroutines.runBlocking {
        fun share(i: String, to: String? = "me", finishedAt: Long = 0) = Share(
            i, "serena", to, "Serena", EpisodeRef("ep$i", "f", "", "", "", null, "", null, 0, 0), 0, null, "", 0, 0, finishedAt,
        )
        val got = FinishedTick.toTick(
            listOf(share("1"), share("2"), share("3", finishedAt = 5), share("4", to = "someone"), share("5", to = null)),
            "me",
        ) { ref -> ref.episodeId != "ep2" }
        assertEquals(listOf("1"), got)
    }

    @Test fun personKeyMatchesTheServer() {
        assertEquals("ezra klein", Alerts.key("  Ezra   Klein "))
    }
}
