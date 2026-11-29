package com.earshot.app.data.db

import org.junit.Assert.assertEquals
import org.junit.Test

/**
 * Every Room upgrade must migrate (the destructive fallback would wipe the library). Checks that the
 * migrations passed to Room join up from 1 to [AppDatabase.VERSION] with no gap or duplicate, so a
 * VERSION bump without its Migration (row 28: 12 -> 13) fails here before it reaches the phone.
 */
class MigrationChainTest {
    @Test fun migrationsJoinUpToTheCurrentVersion() {
        val all = AppDatabase.ALL_MIGRATIONS
        assertEquals(AppDatabase.VERSION - 1, all.size)
        all.forEachIndexed { i, m ->
            assertEquals(i + 1, m.startVersion)
            assertEquals(i + 2, m.endVersion)
        }
    }

    @Test fun rowTwentyEightIsTwelveToThirteen() {
        val m = AppDatabase.MIGRATION_12_13
        assertEquals(12, m.startVersion)
        assertEquals(13, m.endVersion)
    }

    @Test fun rowThirtyThreeIsThirteenToFourteen() {
        assertEquals(14, AppDatabase.VERSION)
        val m = AppDatabase.MIGRATION_13_14
        assertEquals(13, m.startVersion)
        assertEquals(14, m.endVersion)
    }
}
