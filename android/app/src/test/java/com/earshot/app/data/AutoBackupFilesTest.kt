package com.earshot.app.data

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class AutoBackupFilesTest {
    @Test fun `the newest four weekly backups stay`() {
        val names = listOf("2026-11-29", "2026-12-06", "2026-12-13", "2026-12-20", "2026-12-27", "2027-01-03").map { "earshot-auto-$it.zip" }
        assertEquals(listOf("earshot-auto-2026-12-06.zip", "earshot-auto-2026-11-29.zip"), AutoBackupFiles.toDelete(names.shuffled()))
    }

    @Test fun `files it didn't make are never deleted`() {
        val hers = listOf("earshot-backup-2026-01-01.zip", "photo.jpg", "earshot-auto-2026-01-01 (1).zip", "earshot-auto-notes.zip")
        assertTrue(AutoBackupFiles.toDelete(hers, keep = 0).isEmpty())
    }

    @Test fun `its own file names are recognised`() {
        assertEquals(1, AutoBackupFiles.toDelete(listOf(AutoBackupFiles.name(1_800_000_000_000)), keep = 0).size)
    }
}
