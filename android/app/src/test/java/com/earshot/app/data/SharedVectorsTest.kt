package com.earshot.app.data

import com.earshot.app.data.db.Episode
import com.earshot.app.data.transcript.Spelling
import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Test
import java.io.File

/**
 * Phase 15: the phone's copies of rules the web player also has, checked against the same cases
 * as web/tests/vectors.test.ts (shared/test-vectors/), so the two can't drift apart.
 */
class SharedVectorsTest {
    private fun vectors(name: String): JSONObject {
        // Unit tests run in android/app; the vectors are at the repository's top level.
        val file = generateSequence(File("").absoluteFile) { it.parentFile }
            .map { File(it, "shared/test-vectors/$name") }
            .first { it.exists() }
        return JSONObject(file.readText())
    }

    private fun JSONArray.strings() = (0 until length()).map { getString(it) }
    private fun JSONArray.objects() = (0 until length()).map { getJSONObject(it) }

    @Test
    fun feedKey() {
        for (c in vectors("feedKey.json").getJSONArray("cases").objects()) {
            val same = Repository.feedKey(c.getString("a")) == Repository.feedKey(c.getString("b"))
            assertEquals("${c.getString("a")} vs ${c.getString("b")}", c.getBoolean("same"), same)
        }
    }

    @Test
    fun keywords() {
        val v = vectors("keywords.json")
        for (c in v.getJSONArray("normalize").objects()) assertEquals(c.getString("out"), Automation.normalize(c.getString("in")))
        for (c in v.getJSONArray("words").objects()) assertEquals(c.getJSONArray("out").strings(), Automation.words(c.getString("in")))
    }

    @Test
    fun markRange() {
        val v = vectors("markRange.json")
        val podcastIds = mutableMapOf<String, Long>()
        val episodes = v.getJSONArray("episodes").objects().map { o ->
            Episode(
                id = o.getString("id"),
                podcastId = podcastIds.getOrPut(o.getString("podcast")) { podcastIds.size + 1L },
                guid = o.getString("id"),
                title = o.getString("id"),
                pubDate = o.getLong("pub"),
                audioUrl = "https://example.com/${o.getString("id")}.mp3",
                played = o.optBoolean("played"),
                queuePosition = if (o.has("queue")) o.getLong("queue") else null,
            )
        }
        for (c in v.getJSONArray("cases").objects()) {
            val anchor = episodes.first { it.id == c.getString("anchor") }
            val direction = if (c.getString("direction") == "older") MarkRange.Direction.OLDER else MarkRange.Direction.NEWER
            val loaded = if (c.isNull("loaded")) null else c.getString("loaded")
            val r = MarkRange.pick(episodes, anchor, direction, loaded)
            val label = "${c.getString("anchor")} ${c.getString("direction")}"
            assertEquals(label, c.getJSONArray("ids").strings(), r.ids)
            assertEquals(label, c.getInt("skipped"), r.skipped)
        }
    }

    @Test
    fun smartPlaylists() {
        val v = vectors("playlists.json")
        val subscribed = v.getJSONArray("subscribed").strings().toSet()
        // The phone's database query already limits candidates to subscribed podcasts.
        val candidates = v.getJSONArray("episodes").objects()
            .filter { it.getString("feed") in subscribed }
            .map { o ->
                PlaylistCandidate(
                    id = o.getString("id"),
                    feedKey = Repository.feedKey(o.getString("feed")),
                    title = o.getString("title"),
                    pubDate = o.getLong("pub"),
                    durationMs = o.getLong("durationMs"),
                    positionMs = o.getLong("positionMs"),
                    played = o.optBoolean("played"),
                    downloaded = o.optBoolean("downloaded"),
                    starred = o.optBoolean("starred"),
                )
            }
        for (c in v.getJSONArray("cases").objects()) {
            val filters = PlaylistJson.parse(c.getJSONObject("filters").toString())
            val ids = SmartPlaylists.select(filters, candidates, v.getLong("now"), Repository::feedKey)
            assertEquals(c.getString("name"), c.getJSONArray("ids").strings(), ids)
        }
    }

    @Test
    fun spelling() {
        val v = vectors("spelling.json")
        fun fixes(a: JSONArray) = a.objects().map { Spelling.Fix(it.getString("from"), it.getString("to")) }
        for (c in v.getJSONArray("cleanWord").objects()) assertEquals(c.getString("in"), c.getString("out"), Spelling.cleanWord(c.getString("in")))
        for (c in v.getJSONArray("count").objects()) {
            assertEquals("${c.getString("from")} in ${c.getString("text")}", c.getInt("n"), Spelling.count(c.getString("text"), c.getString("from")))
        }
        for (c in v.getJSONArray("apply").objects()) {
            val want = c.getJSONArray("pieces").objects().map { Spelling.Piece(it.getString("t"), if (it.isNull("o")) null else it.getString("o")) }
            assertEquals(c.getString("name"), want, Spelling.apply(c.getString("text"), fixes(c.getJSONArray("fixes"))))
        }
        for (c in v.getJSONArray("suggest").objects()) {
            assertEquals(c.getString("title"), c.getJSONArray("out").strings(),
                Spelling.suggest(c.getString("title"), c.getString("author"), c.getJSONArray("people").strings()))
        }
        for (c in v.getJSONArray("keyterms").objects()) {
            assertEquals(c.getJSONArray("out").strings(),
                Spelling.keyterms(c.getJSONArray("terms").strings(), fixes(c.getJSONArray("fixes")), c.getJSONArray("people").strings()))
        }
    }

    @Test
    fun snooze() {
        val v = vectors("snooze.json").getJSONArray("choices")
        for (i in 0 until v.length()) {
            val c = v.getJSONObject(i)
            val out = c.getJSONArray("out")
            val expected = (0 until out.length()).map { Snooze.Choice(out.getJSONArray(it).getString(0), out.getJSONArray(it).getInt(1)) }
            assertEquals(expected, Snooze.choices(java.time.DayOfWeek.of(c.getInt("weekday"))))
        }
        val zone = java.time.ZoneId.of("America/New_York")
        val late = java.time.ZonedDateTime.of(2026, 12, 31, 23, 50, 0, 0, zone).toInstant().toEpochMilli()
        assertEquals(java.time.ZonedDateTime.of(2027, 1, 1, 6, 0, 0, 0, zone).toInstant().toEpochMilli(), Snooze.until(late, 1, zone))
    }

    @Test
    fun finishThreshold() {
        val v = vectors("finishThreshold.json")
        for (c in v.getJSONArray("cases").objects()) {
            assertEquals(
                c.getString("name"), c.getBoolean("finished"),
                FinishRule.countsAsFinished(c.getLong("positionMs"), c.getLong("durationMs"), c.getLong("thresholdMs")),
            )
        }
        for (c in v.getJSONArray("effective").objects()) {
            val show = if (c.isNull("show")) null else c.getLong("show")
            assertEquals(c.toString(), c.getLong("out"), FinishRule.effectiveMs(c.getLong("app"), show))
        }
    }

    /** Row 27 (A11): where a sync pull starts (web: syncCursor.ts). */
    @Test
    fun pullCursor() {
        var c = com.earshot.app.data.sync.PullCursor()
        for ((i, st) in vectors("pullCursor.json").getJSONArray("steps").objects().withIndex()) {
            if (st.getString("op") == "from") {
                assertEquals("step $i", st.getLong("expect"), c.pullFrom())
            } else {
                c = c.afterPull(st.getLong("at"), st.getLong("highest"), st.getBoolean("complete"))
                val cps = st.getJSONArray("checkpoints").let { a -> (0 until a.length()).map { a.getJSONArray(it).getLong(0) to a.getJSONArray(it).getLong(1) } }
                assertEquals("step $i floor", st.getLong("floor"), c.floor)
                assertEquals("step $i top", st.getLong("top"), c.top)
                assertEquals("step $i checkpoints", cps, c.checkpoints)
                // What SharedPreferences keeps reads back the same.
                assertEquals("step $i encoding", c.checkpoints, com.earshot.app.data.sync.PullCursor.decodeCheckpoints(c.encodeCheckpoints()))
            }
        }
    }

    // Row 30 (H13): the OPML and CSV exports.
    @Test
    fun exports() {
        val v = vectors("exports.json")
        for (c in v.getJSONArray("opml").objects()) {
            val feeds = c.getJSONArray("feeds").objects().map { com.earshot.app.data.feed.OpmlFeed(it.getString("title"), it.getString("url")) }
            assertEquals(c.getString("name"), c.getString("expected"), com.earshot.app.data.export.Exports.opml(feeds, c.getLong("createdMs")))
        }
        for (c in v.getJSONArray("csv").objects()) {
            val listens = c.getJSONArray("listens").objects().map { o ->
                com.earshot.app.data.db.Listen(
                    id = o.getString("id"),
                    episodeId = o.getString("episode_id"),
                    feedUrl = o.getString("feed_url"),
                    podcastTitle = o.getString("podcast_title"),
                    episodeTitle = o.getString("episode_title"),
                    startedAt = o.getLong("started_at"),
                    endedAt = o.getLong("ended_at"),
                    listenedMs = o.getLong("listened_ms"),
                    fromMs = o.optLong("from_ms", 0),
                    toMs = o.getLong("to_ms"),
                    speed = o.getDouble("speed").toFloat(),
                    device = o.getString("device"),
                )
            }
            assertEquals(c.getString("name"), c.getString("expected"), com.earshot.app.data.export.Exports.listensCsv(listens))
        }
    }

    @Test
    fun globalSearch() {
        val v = vectors("globalSearch.json")
        for (c in v.getJSONArray("rank").objects()) {
            assertEquals(
                "${c.getString("title")} / ${c.getString("query")}",
                c.getInt("rank"),
                GlobalSearch.rank(c.getString("title"), c.getString("other"), c.getString("query")),
            )
        }
        for (c in v.getJSONArray("ranked").objects()) {
            val items = c.getJSONArray("items").objects()
            val out = GlobalSearch.ranked(items, c.getString("query"), { it.getString("title") }, { it.getString("other") }).map { it.getString("id") }
            assertEquals(c.getString("query"), c.getJSONArray("out").strings(), out)
        }
        for (c in v.getJSONArray("sections").objects()) {
            val count = c.getInt("count")
            val expanded = c.getBoolean("expanded")
            assertEquals("shown $count", c.getInt("shown"), GlobalSearch.shown(count, expanded))
            assertEquals("label $count", if (c.isNull("label")) null else c.getString("label"), GlobalSearch.showAllLabel(count, expanded))
        }
        for (c in v.getJSONArray("recent").objects()) {
            assertEquals(c.getString("add"), c.getJSONArray("after").strings(), GlobalSearch.addRecent(c.getJSONArray("before").strings(), c.getString("add")))
        }
        for (c in v.getJSONArray("directoryEpisodes").objects()) {
            val kept = GlobalSearch.directoryEpisodes(
                c.getJSONArray("results").objects(),
                c.getJSONArray("followed").strings(),
                { it.getString("feedUrl") },
                { it.getString("key") },
            ).map { it.getString("key") }
            assertEquals(c.getJSONArray("keep").strings(), kept)
        }
    }
}
