package com.earshot.app.data.export

import com.earshot.app.data.db.Listen
import com.earshot.app.data.feed.OpmlFeed
import com.earshot.app.data.sync.AccountRules
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** Row 30: export pieces (the full files are checked by SharedVectorsTest) and the password rules. */
class ExportsTest {
    @Test
    fun xmlAndCsvEscaping() {
        assertEquals("a&amp;b&lt;c&gt;d&quot;e&apos;f", Exports.xmlEscape("a&b<c>d\"e'f"))
        assertEquals("plain", Exports.csvField("plain"))
        assertEquals("\"a,b\"", Exports.csvField("a,b"))
        assertEquals("\"say \"\"hi\"\"\"", Exports.csvField("say \"hi\""))
        assertEquals("'=SUM(A1)", Exports.csvField("=SUM(A1)", text = true))
        assertEquals("=SUM(A1)", Exports.csvField("=SUM(A1)"))
        assertEquals("\"'@me, you\"", Exports.csvField("@me, you", text = true))
    }

    @Test
    fun timesAndNumbers() {
        assertEquals("1970-01-01T00:00:00Z", Exports.isoUtc(0))
        assertEquals("Sun, 01 Nov 2026 06:05:09 GMT", Exports.rfc822(1_793_513_109_000))
        assertEquals("1:02:05", Exports.hms(3_725_999))
        assertEquals("0:00:00", Exports.hms(-5))
        assertEquals("1.5", Exports.minutes(90_000))
        assertEquals("0.1", Exports.minutes(3_000))
        assertEquals("600.0", Exports.minutes(36_000_000))
        assertEquals("1", Exports.speedText(1.0))
        assertEquals("1.25", Exports.speedText(1.25))
        assertEquals("0.8", Exports.speedText(0.8))
    }

    @Test
    fun floatSpeedsPrintAsTyped() {
        val l = Listen(id = "x", episodeId = "e", startedAt = 0, endedAt = 0, listenedMs = 0, fromMs = 0, toMs = 0, speed = 1.1f)
        assertTrue(Exports.listensCsv(listOf(l)).contains(",1.1,"))
    }

    @Test
    fun opmlKeepsOrderAndAmpersands() {
        val xml = Exports.opml(listOf(OpmlFeed("Radiolab", "https://feeds.example.com/r?a=1&b=2"), OpmlFeed("The Daily", "https://feeds.example.com/d")), 0)
        assertTrue(xml.indexOf("Radiolab") < xml.indexOf("The Daily"))
        assertTrue(xml.contains("xmlUrl=\"https://feeds.example.com/r?a=1&amp;b=2\""))
    }

    @Test
    fun passwordRules() {
        assertEquals("Type your current password.", AccountRules.passwordProblem("", "longenough", "longenough"))
        assertEquals("The new password needs at least 8 characters.", AccountRules.passwordProblem("old", "short", "short"))
        assertEquals("The two new passwords don't match.", AccountRules.passwordProblem("old", "longenough", "longenougH"))
        assertEquals("The new password is the same as the current one.", AccountRules.passwordProblem("samesame1", "samesame1", "samesame1"))
        assertNull(AccountRules.passwordProblem("old", "longenough", "longenough"))
        assertTrue(AccountRules.deleteConfirmed("DELETE"))
        assertTrue(!AccountRules.deleteConfirmed("delete"))
        assertTrue(!AccountRules.deleteConfirmed(" DELETE"))
    }
}
