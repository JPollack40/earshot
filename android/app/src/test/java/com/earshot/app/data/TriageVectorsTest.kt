package com.earshot.app.data

import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test
import java.io.File

/** Row 36: the phone's triage rules against the same cases as web/tests/triage.test.ts. */
class TriageVectorsTest {
    private val v: JSONObject by lazy {
        val file = generateSequence(File("").absoluteFile) { it.parentFile }
            .map { File(it, "shared/test-vectors/triage.json") }
            .first { it.exists() }
        JSONObject(file.readText())
    }

    private fun JSONArray.strings() = (0 until length()).map { getString(it) }
    private fun JSONArray.objects() = (0 until length()).map { getJSONObject(it) }
    private fun JSONObject.str(name: String): String? = if (!has(name) || isNull(name)) null else getString(name)

    private fun ep(o: JSONObject) = TriageEp(
        id = o.getString("id"),
        show = o.optString("show", ""),
        showTitle = o.optString("showTitle", ""),
        title = o.optString("title", ""),
        pubDate = o.optLong("pubDate"),
        durationMs = o.optLong("durationMs"),
        positionMs = o.optLong("positionMs"),
        played = o.optBoolean("played"),
        lastPlayedAt = o.optLong("lastPlayedAt"),
        inInbox = o.optBoolean("inInbox"),
        queued = o.optBoolean("queued"),
        changedAt = o.optLong("changedAt"),
        downloaded = o.optBoolean("downloaded"),
        bookmarked = o.optBoolean("bookmarked"),
        starred = o.optBoolean("starred"),
        pinned = o.optBoolean("pinned"),
    )

    @Test
    fun parsePart() {
        for (c in v.getJSONArray("parts").objects()) {
            val p = Triage.parsePart(c.getString("title"))
            if (c.isNull("n")) {
                assertNull(c.getString("title"), p)
            } else {
                val total = if (c.isNull("total")) null else c.getInt("total")
                assertEquals(c.getString("title"), Triage.Part(c.getInt("n"), total, c.getString("base")), p)
            }
        }
    }

    @Test
    fun partInfo() {
        val o = v.getJSONObject("partInfo")
        val all = o.getJSONArray("episodes").objects().map(::ep)
        for (c in o.getJSONArray("cases").objects()) {
            val me = all.first { it.id == c.getString("id") }
            val info = Triage.partInfo(me, all)
            if (c.isNull("label")) {
                assertNull(me.id, info)
                continue
            }
            assertEquals(me.id, c.getString("label"), info!!.label)
            assertEquals(me.id, c.getJSONArray("earlier").strings(), info.earlierUnplayed)
            assertEquals(me.id, c.str("button"), info.queueLabel(Triage.partNumbers(info.earlierUnplayed, all)))
        }
        for (c in v.getJSONArray("queueEarlierFirst").objects()) {
            assertEquals(
                c.getJSONArray("out").strings(),
                Triage.queueEarlierFirst(c.getJSONArray("queue").strings(), c.getString("id"), c.getJSONArray("earlier").strings()),
            )
        }
    }

    @Test
    fun rerun() {
        val o = v.getJSONObject("reruns")
        val all = o.getJSONArray("episodes").objects().map(::ep)
        for (c in o.getJSONArray("cases").objects()) {
            val r = Triage.rerun(all.first { it.id == c.getString("id") }, all)
            if (!c.getBoolean("rerun")) {
                assertNull(c.getString("id"), r)
            } else {
                assertEquals(c.getString("id"), Triage.Rerun(c.getBoolean("byWords"), c.str("original")), r)
            }
        }
    }

    @Test
    fun whyHere() {
        for (c in v.getJSONObject("whyHere").getJSONArray("cases").objects()) {
            val line = Triage.whyHere(ep(c.getJSONObject("ep")), c.getJSONArray("siblings").objects().map(::ep))
            assertEquals(c.getString("name"), c.str("line"), line)
        }
    }

    @Test
    fun looseEnds() {
        val o = v.getJSONObject("looseEnds")
        val got = Triage.looseEnds(o.getJSONArray("episodes").objects().map(::ep), o.getLong("now"), o.getJSONArray("letGo").strings().toSet())
        assertEquals(o.getJSONArray("ids").strings(), got.map { it.id })
    }

    @Test
    fun sortQueue() {
        val o = v.getJSONObject("queueSort")
        val q = o.getJSONArray("queue").objects().map(::ep)
        for (c in o.getJSONArray("cases").objects()) {
            val sort = Triage.QueueSort.of(c.getString("sort"))!!
            assertEquals("$sort ${c.getInt("keepTop")}", c.getJSONArray("ids").strings(), Triage.sortQueue(q, sort, c.getInt("keepTop")))
        }
    }

    @Test
    fun inboxEntries() {
        val o = v.getJSONObject("inboxEntries")
        val all = o.getJSONArray("episodes").objects().map(::ep)
        for (c in o.getJSONArray("cases").objects()) {
            val got = Triage.inboxEntries(all, o.getLong("today"), c.getLong("lastLooked"), c.getBoolean("headings")).map {
                when (it) {
                    is Triage.Entry.Heading -> "h:${it.label}"
                    is Triage.Entry.NewLine -> "new:${it.count}"
                    is Triage.Entry.Item -> "e:${it.ep.id}"
                }
            }
            assertEquals(c.getLong("lastLooked").toString(), c.getJSONArray("entries").strings(), got)
        }
    }

    @Test
    fun advanceTarget() {
        for (c in v.getJSONArray("advance").objects()) {
            assertEquals(c.str("next"), Triage.advanceTarget(c.getJSONArray("ids").strings(), c.getString("current")))
        }
    }

    @Test
    fun filters() {
        val pf = v.getJSONObject("pageFilter")
        val pe = pf.getJSONArray("episodes").objects().map(::ep)
        for (c in pf.getJSONArray("cases").objects()) {
            val r = Triage.pageFilter(pe, Triage.PageFilter.of(c.getString("filter")))
            assertEquals(c.getString("filter"), c.getJSONArray("ids").strings(), r.shown.map { it.id })
            assertEquals(c.getString("filter"), c.getString("text"), r.text)
        }
        val inf = v.getJSONObject("inboxFilter")
        val ie = inf.getJSONArray("episodes").objects().map(::ep)
        for (c in inf.getJSONArray("cases").objects()) {
            val r = Triage.inboxFilter(ie, c.getBoolean("pinned"), c.getBoolean("short"), c.getBoolean("downloaded"))
            assertEquals(c.getJSONArray("ids").strings(), r.shown.map { it.id })
            assertEquals(c.getString("text"), r.text)
        }
    }

    @Test
    fun rerunRuleWords() {
        for (c in v.getJSONArray("rerunRule").objects()) assertEquals(c.getString("in"), c.getString("out"), Triage.withRerunWords(c.getString("in")))
    }

    @Test
    fun groupByShowKeepsNewest() {
        val g = Triage.groupByShow(
            listOf(
                TriageEp("a1", show = "a", showTitle = "The Daily", pubDate = 100),
                TriageEp("b1", show = "b", showTitle = "Hard Fork", pubDate = 300),
                TriageEp("a2", show = "a", showTitle = "The Daily", pubDate = 200),
                TriageEp("a3", show = "a", showTitle = "The Daily", pubDate = 50),
            ),
        )
        assertEquals(listOf("b", "a"), g.map { it.show })
        assertEquals(listOf("a1", "a3"), g[1].allButNewest)
    }
}

class TriagePartInfosTest {
    @Test
    fun partInfosMatchesPartInfo() {
        val all = listOf(
            TriageEp("r1", show = "a", title = "The Fall of Rome, Part 1", pubDate = 1),
            TriageEp("r2", show = "a", title = "The Fall of Rome, Part 2", pubDate = 2),
            TriageEp("x", show = "a", title = "Unrelated", pubDate = 3),
            TriageEp("o2", show = "b", title = "The Fall of Rome, Part 2", pubDate = 4),
        )
        val m = Triage.partInfos(all)
        assertEquals(setOf("r1", "r2", "o2"), m.keys)
        for (id in m.keys) assertEquals(id, Triage.partInfo(all.first { it.id == id }, all), m[id])
    }
}
