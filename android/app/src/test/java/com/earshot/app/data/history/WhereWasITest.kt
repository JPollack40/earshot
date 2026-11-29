package com.earshot.app.data.history

import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File
import java.time.ZoneId
import java.time.ZonedDateTime

/**
 * Row 34: Recently played grouping (D2), the History chip's trail (B1) and the jump record's causes
 * and trimming (B2). The grouping and trail cases are shared with web/tests/vectors.test.ts
 * (shared/test-vectors/recentlyPlayed.json and trail.json).
 */
class WhereWasITest {
    private fun vectors(name: String): JSONObject {
        val file = generateSequence(File("").absoluteFile) { it.parentFile }
            .map { File(it, "shared/test-vectors/$name") }
            .first { it.exists() }
        return JSONObject(file.readText())
    }

    private fun JSONArray.objects() = (0 until length()).map { getJSONObject(it) }
    private fun JSONArray.strings() = (0 until length()).map { getString(it) }

    private val utcDay: (Long) -> Long = { Math.floorDiv(it, 86_400_000L) * 86_400_000L }

    @Test
    fun recentlyPlayedVectors() {
        val v = vectors("recentlyPlayed.json")
        val listens = v.getJSONArray("listens").objects().map { o ->
            HistoryListen(
                episodeId = o.getString("episode"),
                episodeTitle = o.getString("title"),
                podcastTitle = o.getString("podcast"),
                feedUrl = o.getString("feed"),
                startedAt = o.getLong("started"),
                endedAt = o.getLong("ended"),
                listenedMs = o.getLong("listened"),
                fromMs = o.getLong("from"),
                toMs = o.getLong("to"),
                device = o.getString("device"),
            )
        }
        for (c in v.getJSONArray("cases").objects()) {
            val query = c.getString("query")
            val expected = c.getJSONArray("days").objects().map { d ->
                d.getLong("day") to d.getJSONArray("episodes").objects().map { e ->
                    listOf(
                        e.getString("id"), e.getLong("last"), e.getLong("position"), e.getLong("furthest"), e.getLong("listened"),
                        e.getJSONArray("devices").strings(),
                    )
                }
            }
            val got = RecentlyPlayed.group(listens, query, utcDay).map { d ->
                d.dayStart to d.episodes.map { listOf(it.episodeId, it.lastAt, it.lastPositionMs, it.furthestMs, it.listenedMs, it.devices) }
            }
            assertEquals("query \"$query\"", expected, got)
        }
        for (c in v.getJSONArray("howFar").objects()) {
            assertEquals(c.getString("out"), RecentlyPlayed.howFar(c.getLong("position"), c.getLong("duration"), c.getBoolean("played")))
        }
        for (c in v.getJSONArray("open").objects()) {
            assertEquals(c.toString(), c.getBoolean("out"), RecentlyPlayed.openByDefault(c.getInt("index"), c.getLong("day"), c.getLong("yesterday")))
        }
    }

    @Test
    fun trailVectors() {
        val v = vectors("trail.json")
        val listens = v.getJSONArray("listens").objects().map { o ->
            HistoryListen(
                episodeId = "e", episodeTitle = "", podcastTitle = "", feedUrl = "",
                startedAt = o.getLong("started"), endedAt = o.getLong("ended"), listenedMs = 0,
                fromMs = o.getLong("from"), toMs = o.getLong("to"), device = o.getString("device"),
            )
        }
        val jumps = v.getJSONArray("jumps").objects().map { o ->
            JumpEntry(at = o.getLong("at"), fromMs = o.getLong("from"), toMs = o.getLong("to"), cause = o.getString("cause"))
        }
        for (c in v.getJSONArray("cases").objects()) {
            val current = if (c.isNull("current")) null else c.getLong("current")
            val expected = (0 until c.getJSONArray("out").length()).map { i ->
                val pair = c.getJSONArray("out").getJSONArray(i)
                pair.getString(0) to pair.getLong(1)
            }
            val got = EpisodeTrail.points(listens, jumps, current, c.getInt("limit")).map { it.kind.name to it.positionMs }
            assertEquals(c.getString("name"), expected, got)
        }
    }

    @Test
    fun aStretchCountsOnTheLocalDayItStarted() {
        val zone = ZoneId.of("America/Los_Angeles")
        val lateNight = ZonedDateTime.of(2026, 11, 27, 23, 50, 0, 0, zone).toInstant().toEpochMilli()
        val l = HistoryListen("e1", "The Election", "The Daily", "", lateNight, lateNight + 30 * 60_000, 30 * 60_000, 0, 1_800_000, "phone")
        val days = RecentlyPlayed.group(listOf(l), "", zone)
        assertEquals(1, days.size)
        assertEquals(ZonedDateTime.of(2026, 11, 27, 0, 0, 0, 0, zone).toInstant().toEpochMilli(), days[0].dayStart)
    }

    @Test
    fun blankTitlesFallBackToAnEarlierStretch() {
        val a = HistoryListen("e1", "AI Week", "Hard Fork", "https://example.com/hf.xml", 1_000, 2_000, 1_000, 0, 60_000, "phone")
        val b = a.copy(episodeTitle = "", podcastTitle = "", feedUrl = "", startedAt = 3_000, endedAt = 4_000, toMs = 90_000, device = "web")
        val e = RecentlyPlayed.group(listOf(a, b), "", utcDay).single().episodes.single()
        assertEquals("AI Week", e.episodeTitle)
        assertEquals("Hard Fork", e.podcastTitle)
        assertEquals(90_000, e.lastPositionMs)
        assertEquals(listOf("web", "phone"), e.devices)
    }

    @Test
    fun causeResolution() {
        // Earshot's own seek wins over everything.
        assertEquals(JumpCause.AD, JumpCause.resolve(JumpCause.AD, JumpCause.SEEK, JumpCause.SKIP, inCar = true, mediaButton = true))
        // The app says what was tapped (a chapter), even though the session saw a plain seek.
        assertEquals(JumpCause.CHAPTER, JumpCause.resolve(null, JumpCause.CHAPTER, JumpCause.SEEK, inCar = false, mediaButton = false))
        // A chapter from the car's list stays a chapter.
        assertEquals(JumpCause.CHAPTER, JumpCause.resolve(null, null, JumpCause.CHAPTER, inCar = true, mediaButton = false))
        // A plain skip or seek in the car is the car's.
        assertEquals(JumpCause.CAR, JumpCause.resolve(null, null, JumpCause.SKIP, inCar = true, mediaButton = false))
        assertEquals(JumpCause.CAR, JumpCause.resolve(null, null, JumpCause.SKIP, inCar = true, mediaButton = true))
        // Earbuds outside the car.
        assertEquals(JumpCause.EARBUDS, JumpCause.resolve(null, null, JumpCause.SKIP, inCar = false, mediaButton = true))
        // The notification's skip buttons.
        assertEquals(JumpCause.SKIP, JumpCause.resolve(null, null, JumpCause.SKIP, inCar = false, mediaButton = false))
        // Nothing known.
        assertEquals(JumpCause.SEEK, JumpCause.resolve(null, null, null, inCar = false, mediaButton = false))
    }

    @Test
    fun jumpsAreKeptNinetyDays() {
        val now = 200L * 24 * 3600 * 1000
        val day = 24L * 3600 * 1000
        assertEquals(now - 90 * day, JumpKeep.cutoff(now))
        val ats = listOf(now - 91 * day, now - 90 * day, now - 89 * day, now - day, now)
        assertEquals(listOf(now, now - day, now - 89 * day, now - 90 * day), JumpKeep.kept(ats, now))
        assertEquals(listOf(now, now - day), JumpKeep.kept(ats, now, maxRows = 2))
    }

    @Test
    fun tinyMovesAreNotRecorded() {
        assertFalse(JumpKeep.worthRecording(10_000, 10_400))
        assertTrue(JumpKeep.worthRecording(10_000, 9_000))
        assertTrue(JumpKeep.worthRecording(10_000, 40_000))
    }

    @Test
    fun earshotsOwnJumpsAreNotPlaces() {
        val jumps = listOf(
            JumpEntry(at = 3_000, fromMs = 600_000, toMs = 700_000, cause = JumpCause.RESUME),
            JumpEntry(at = 2_000, fromMs = 900_000, toMs = 1_000_000, cause = JumpCause.CHAPTER_SKIP),
            JumpEntry(at = 1_000, fromMs = 1_500_000, toMs = 300_000, cause = JumpCause.CAR),
        )
        val points = EpisodeTrail.points(emptyList(), jumps, currentMs = null)
        assertEquals(listOf(TrailPoint(1_000, 1_500_000, TrailPoint.Kind.LEFT, JumpCause.CAR, 300_000)), points)
    }

    @Test
    fun theTrailStopsAtItsLimit() {
        val listens = (1..30).map { i ->
            HistoryListen("e", "", "", "", i * 100_000L, i * 100_000L + 50_000, 50_000, i * 60_000L, i * 60_000L + 30_000, "phone")
        }
        val points = EpisodeTrail.points(listens, emptyList(), currentMs = null)
        assertEquals(EpisodeTrail.LIMIT, points.size)
        assertEquals(30 * 60_000L + 30_000, points.first().positionMs)
        // Newest first.
        assertEquals(points.sortedByDescending { it.at }, points)
    }

    @Test
    fun howFarAndDeviceLabels() {
        assertEquals("Finished", RecentlyPlayed.howFar(0, 0, played = true))
        assertEquals("0 of 5 min", RecentlyPlayed.howFar(10_000, 300_000, played = false))
        assertEquals("Car", RecentlyPlayed.deviceLabel("car"))
        assertEquals("Web", RecentlyPlayed.deviceLabel("web"))
        assertEquals("Phone", RecentlyPlayed.deviceLabel("phone"))
        assertEquals("Tablet", RecentlyPlayed.deviceLabel("tablet"))
    }
}
