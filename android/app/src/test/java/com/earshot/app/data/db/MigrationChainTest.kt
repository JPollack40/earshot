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
        val m = AppDatabase.MIGRATION_13_14
        assertEquals(13, m.startVersion)
        assertEquals(14, m.endVersion)
        assertEquals(m, AppDatabase.ALL_MIGRATIONS[12])
    }

    @Test fun rowThirtyFourIsFourteenToFifteen() {
        val m = AppDatabase.MIGRATION_14_15
        assertEquals(14, m.startVersion)
        assertEquals(15, m.endVersion)
        assertEquals(m, AppDatabase.ALL_MIGRATIONS[13])
    }

    @Test fun rowThirtyFiveIsFifteenToSixteen() {
        val m = AppDatabase.MIGRATION_15_16
        assertEquals(15, m.startVersion)
        assertEquals(16, m.endVersion)
        assertEquals(m, AppDatabase.ALL_MIGRATIONS[14])
    }

    @Test fun rowThirtySixIsSixteenToSeventeen() {
        val m = AppDatabase.MIGRATION_16_17
        assertEquals(16, m.startVersion)
        assertEquals(17, m.endVersion)
        assertEquals(m, AppDatabase.ALL_MIGRATIONS[15])
    }

    @Test fun audiobooksIsSeventeenToEighteen() {
        val m = AppDatabase.MIGRATION_17_18
        assertEquals(17, m.startVersion)
        assertEquals(18, m.endVersion)
        assertEquals(m, AppDatabase.ALL_MIGRATIONS[16])
    }

    @Test fun audiobookBookmarkTextIsEighteenToNineteen() {
        val m = AppDatabase.MIGRATION_18_19
        assertEquals(18, m.startVersion)
        assertEquals(19, m.endVersion)
        assertEquals(m, AppDatabase.ALL_MIGRATIONS[17])
    }

    @Test fun snoozeTypesAndMovedFeedsIsNineteenToTwenty() {
        val m = AppDatabase.MIGRATION_19_20
        assertEquals(19, m.startVersion)
        assertEquals(20, m.endVersion)
        assertEquals(m, AppDatabase.ALL_MIGRATIONS[18])
    }

    @Test fun audiobookSyncIsTwentyToTwentyOne() {
        val m = AppDatabase.MIGRATION_20_21
        assertEquals(20, m.startVersion)
        assertEquals(21, m.endVersion)
        assertEquals(m, AppDatabase.ALL_MIGRATIONS[19])
    }

    @Test fun audiobookChapterTextIsTwentyOneToTwentyTwo() {
        val m = AppDatabase.MIGRATION_21_22
        assertEquals(21, m.startVersion)
        assertEquals(22, m.endVersion)
        assertEquals(m, AppDatabase.ALL_MIGRATIONS[20])
    }
}
