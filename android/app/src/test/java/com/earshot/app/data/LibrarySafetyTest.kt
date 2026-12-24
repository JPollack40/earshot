package com.earshot.app.data

import com.earshot.app.data.db.AppDatabase
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/** Row 25 (A1, A2, A3): the rules behind safe restores, snapshot backups and pre-upgrade copies. */
class LibrarySafetyTest {
    @Test fun vacuumIntoNeedsSqlite327() {
        assertTrue(LibrarySafety.supportsVacuumInto("3.27.0"))
        assertTrue(LibrarySafety.supportsVacuumInto("3.27.2"))
        assertTrue(LibrarySafety.supportsVacuumInto("3.39.2"))
        assertTrue(LibrarySafety.supportsVacuumInto("3.46.1"))
        assertTrue(LibrarySafety.supportsVacuumInto("4.0.0"))
        assertTrue(LibrarySafety.supportsVacuumInto(" 3.28.0 "))
        assertFalse(LibrarySafety.supportsVacuumInto("3.26.0"))
        assertFalse(LibrarySafety.supportsVacuumInto("3.22.0")) // Android 9 and 10
        assertFalse(LibrarySafety.supportsVacuumInto("3.19.4")) // Android 8
        assertFalse(LibrarySafety.supportsVacuumInto("2.99.0"))
        assertFalse(LibrarySafety.supportsVacuumInto(null))
        assertFalse(LibrarySafety.supportsVacuumInto(""))
        assertFalse(LibrarySafety.supportsVacuumInto("3"))
        assertFalse(LibrarySafety.supportsVacuumInto("abc"))
    }

    @Test fun integrityCheckPassesOnlyOnASingleOk() {
        assertTrue(LibrarySafety.integrityOk(listOf("ok")))
        assertTrue(LibrarySafety.integrityOk(listOf("OK")))
        assertFalse(LibrarySafety.integrityOk(emptyList()))
        assertFalse(LibrarySafety.integrityOk(listOf("ok", "ok")))
        assertFalse(LibrarySafety.integrityOk(listOf("*** in database main ***", "Page 12: btreeInitPage() returns error code 11")))
        assertFalse(LibrarySafety.integrityOk(listOf("row 3 missing from index index_episodes_podcastId")))
    }

    @Test fun pathsAreQuotedForSql() {
        assertEquals("'/data/x/backup-snapshot.db'", LibrarySafety.sqlQuote("/data/x/backup-snapshot.db"))
        assertEquals("'/data/it''s.db'", LibrarySafety.sqlQuote("/data/it's.db"))
    }

    @Test fun upgradeCopyOnlyWhenTheDatabaseIsOlder() {
        assertTrue(LibrarySafety.needsUpgradeCopy(11, 12))
        assertTrue(LibrarySafety.needsUpgradeCopy(1, 12))
        assertFalse(LibrarySafety.needsUpgradeCopy(12, 12)) // same version: no upgrade
        assertFalse(LibrarySafety.needsUpgradeCopy(13, 12)) // downgrade (dev build)
        assertFalse(LibrarySafety.needsUpgradeCopy(0, 12))  // brand new, empty
    }

    @Test fun keepsOnlyTheNewestTwoUpgradeCopies() {
        val a = LibrarySafety.upgradeCopyName(10, 1_000L)
        val b = LibrarySafety.upgradeCopyName(11, 2_000L)
        val c = LibrarySafety.upgradeCopyName(11, 3_000L)
        val names = listOf(c, a, "earshot-before-restore.db", b, "settings-before-restore.xml")
        assertEquals(listOf(a), LibrarySafety.upgradeCopiesToDelete(names))
        assertEquals(emptyList<String>(), LibrarySafety.upgradeCopiesToDelete(listOf(a, b)))
        assertEquals(listOf(b, a), LibrarySafety.upgradeCopiesToDelete(names, keep = 1))
    }

    /** A3: every upgrade is registered, in order, from version 1 to the current one, with no gap. */
    @Test fun migrationsChainFromOneToCurrentVersion() {
        val all = AppDatabase.ALL_MIGRATIONS
        assertEquals(AppDatabase.VERSION - 1, all.size)
        all.forEachIndexed { i, m ->
            assertEquals("start of migration $i", i + 1, m.startVersion)
            assertEquals("end of migration $i", i + 2, m.endVersion)
        }
    }
}
