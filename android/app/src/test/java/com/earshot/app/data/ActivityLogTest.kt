package com.earshot.app.data

import com.earshot.app.data.db.ActivityEntry
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.time.LocalDateTime
import java.time.ZoneId

/** Row 35 (D1): the activity log's undo data, the 30-day undo window and the grouping by day. */
class ActivityLogTest {
    private val zone = ZoneId.of("Europe/London")
    private fun at(y: Int, mo: Int, d: Int, h: Int, mi: Int = 0) =
        LocalDateTime.of(y, mo, d, h, mi).atZone(zone).toInstant().toEpochMilli()

    @Test fun restoreRoundTrips() {
        val u = ActivityLog.Undo.Restore(
            listOf(
                ActivityLog.Snap("a", played = false, positionMs = 1234, inInbox = true, queueIndex = null),
                ActivityLog.Snap("b", played = true, positionMs = 0, inInbox = false, queueIndex = 3),
            ),
        )
        assertEquals(u, ActivityLog.decode(ActivityLog.encode(u)))
    }

    @Test fun downloadRoundTrips() {
        val u = ActivityLog.Undo.Download(listOf("x", "y"))
        assertEquals(u, ActivityLog.decode(ActivityLog.encode(u)))
    }

    @Test fun badOrEmptyUndoIsNone() {
        assertNull(ActivityLog.decode(null))
        assertNull(ActivityLog.decode(""))
        assertNull(ActivityLog.decode("not json"))
        assertNull(ActivityLog.decode("{\"restore\":[]}"))
        assertNull(ActivityLog.decode("{\"other\":1}"))
    }

    @Test fun undoForThirtyDaysOnce() {
        val now = at(2026, 11, 29, 12)
        val undo = ActivityLog.encode(ActivityLog.Undo.Download(listOf("x")))
        val day = 24L * 60 * 60 * 1000
        val fresh = ActivityEntry(id = 1, at = now - day, kind = "download_deleted", text = "t", undo = undo)
        assertTrue(ActivityLog.canUndo(fresh, now))
        assertTrue(ActivityLog.canUndo(fresh.copy(at = now - 29 * day), now))
        assertFalse(ActivityLog.canUndo(fresh.copy(at = now - 30 * day), now))
        assertFalse(ActivityLog.canUndo(fresh.copy(undoneAt = now), now))
        assertFalse(ActivityLog.canUndo(fresh.copy(undo = null), now))
        assertEquals("Download again", ActivityLog.undoLabel(fresh))
        assertEquals("Undo", ActivityLog.undoLabel(fresh.copy(kind = "tidy_archived")))
    }

    @Test fun textForOneOrMany() {
        assertEquals("Rule queued “The Daily” of The Daily", ActivityLog.episodesText("Rule queued", listOf("The Daily"), "The Daily"))
        assertEquals("Rule skipped 3 episodes of Hard Fork", ActivityLog.episodesText("Rule skipped", listOf("a", "b", "c"), "Hard Fork"))
        assertNull(ActivityLog.detailFor(listOf("a")))
        assertEquals("a · b", ActivityLog.detailFor(listOf("a", "b")))
        assertEquals("1 · 2 · 3 · 4 · 5 · and 2 more", ActivityLog.detailFor((1..7).map { "$it" }))
    }

    @Test fun groupsByDayNewestFirst() {
        val now = at(2026, 11, 29, 9)
        val e = listOf(
            ActivityEntry(id = 1, at = at(2026, 11, 27, 22), kind = "rule_queued", text = "a"),
            ActivityEntry(id = 2, at = at(2026, 11, 29, 8), kind = "rule_queued", text = "b"),
            ActivityEntry(id = 3, at = at(2026, 11, 28, 23, 59), kind = "rule_queued", text = "c"),
            ActivityEntry(id = 4, at = at(2026, 11, 29, 0, 1), kind = "rule_queued", text = "d"),
            ActivityEntry(id = 5, at = at(2025, 12, 31, 10), kind = "rule_queued", text = "e"),
        )
        val days = ActivityLog.byDay(e, now, zone)
        assertEquals(listOf("Today", "Yesterday", "Fri 27 Nov", "Wed 31 Dec 2025"), days.map { it.label })
        assertEquals(listOf(2L, 4L), days[0].entries.map { it.id })
        assertEquals(listOf(3L), days[1].entries.map { it.id })
        assertEquals("08:00", ActivityLog.timeOf(at(2026, 11, 29, 8), zone))
    }
}
