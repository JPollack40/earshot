package com.earshot.app.data.db

import android.content.Context
import androidx.room.Database
import androidx.room.Room
import androidx.room.RoomDatabase
import androidx.room.migration.Migration
import androidx.sqlite.db.SupportSQLiteDatabase

@Database(entities = [Podcast::class, Episode::class, Transcript::class, Bookmark::class, Playlist::class, Listen::class,
    EpisodeAi::class, PodcastTerms::class, Jump::class, ActivityEntry::class, BookText::class],
    // Row 25 (A3): the layout of each version is exported to android/app/schemas/ (see app/build.gradle.kts).
    version = AppDatabase.VERSION, exportSchema = true)
abstract class AppDatabase : RoomDatabase() {
    abstract fun podcasts(): PodcastDao
    abstract fun episodes(): EpisodeDao
    abstract fun transcripts(): TranscriptDao
    abstract fun bookmarks(): BookmarkDao
    abstract fun playlists(): PlaylistDao
    abstract fun listens(): ListenDao
    abstract fun episodeAi(): EpisodeAiDao
    abstract fun podcastTerms(): PodcastTermsDao
    abstract fun jumps(): JumpDao
    abstract fun activity(): ActivityDao
    abstract fun bookTexts(): BookTextDao

    companion object {
        /** The database version. Backups use it too, so a new version can't be forgotten there (phase 15). */
        const val VERSION = 22

        /** v2: episodes.downloadedAt, used to expire old downloads. Existing downloads are backfilled by the cleanup. */
        val MIGRATION_1_2 = object : Migration(1, 2) {
            override fun migrate(db: SupportSQLiteDatabase) {
                db.execSQL("ALTER TABLE episodes ADD COLUMN downloadedAt INTEGER NOT NULL DEFAULT 0")
            }
        }

        /** v3: inbox and queue state on episodes; podcasts.subscribed so unsubscribing can keep queued episodes. */
        val MIGRATION_2_3 = object : Migration(2, 3) {
            override fun migrate(db: SupportSQLiteDatabase) {
                db.execSQL("ALTER TABLE episodes ADD COLUMN inInbox INTEGER NOT NULL DEFAULT 0")
                db.execSQL("ALTER TABLE episodes ADD COLUMN queuePosition INTEGER")
                db.execSQL("ALTER TABLE podcasts ADD COLUMN subscribed INTEGER NOT NULL DEFAULT 1")
            }
        }

        /** v4: per-podcast playback settings (null = app default) and time saved per episode. */
        val MIGRATION_3_4 = object : Migration(3, 4) {
            override fun migrate(db: SupportSQLiteDatabase) {
                db.execSQL("ALTER TABLE podcasts ADD COLUMN speed REAL")
                db.execSQL("ALTER TABLE podcasts ADD COLUMN smartSpeed INTEGER")
                db.execSQL("ALTER TABLE podcasts ADD COLUMN voiceBoost INTEGER")
                db.execSQL("ALTER TABLE podcasts ADD COLUMN skipBackMs INTEGER")
                db.execSQL("ALTER TABLE podcasts ADD COLUMN skipForwardMs INTEGER")
                db.execSQL("ALTER TABLE episodes ADD COLUMN timeSavedMs INTEGER NOT NULL DEFAULT 0")
            }
        }

        /**
         * v5: pinned podcasts, and sync bookkeeping (dirty + changedAt) on podcasts and episodes.
         * Everything the first sync should upload is marked dirty: every podcast, and every episode
         * with listening state or published in the last 60 days (so the web player's Latest tab has them).
         */
        val MIGRATION_4_5 = object : Migration(4, 5) {
            override fun migrate(db: SupportSQLiteDatabase) {
                val now = System.currentTimeMillis()
                db.execSQL("ALTER TABLE podcasts ADD COLUMN pinned INTEGER NOT NULL DEFAULT 0")
                db.execSQL("ALTER TABLE podcasts ADD COLUMN dirty INTEGER NOT NULL DEFAULT 0")
                db.execSQL("ALTER TABLE podcasts ADD COLUMN changedAt INTEGER NOT NULL DEFAULT 0")
                db.execSQL("ALTER TABLE episodes ADD COLUMN dirty INTEGER NOT NULL DEFAULT 0")
                db.execSQL("ALTER TABLE episodes ADD COLUMN changedAt INTEGER NOT NULL DEFAULT 0")
                db.execSQL("UPDATE podcasts SET dirty = 1, changedAt = $now")
                db.execSQL(
                    "UPDATE episodes SET dirty = 1, changedAt = $now WHERE played = 1 OR positionMs > 0 OR inInbox = 1 " +
                        "OR queuePosition IS NOT NULL OR pubDate > ${now - RECENT_MS}",
                )
            }
        }

        /** v6: saved transcripts and bookmarks (new tables; nothing existing changes). */
        val MIGRATION_5_6 = object : Migration(5, 6) {
            override fun migrate(db: SupportSQLiteDatabase) {
                db.execSQL(
                    "CREATE TABLE IF NOT EXISTS `transcripts` (`episodeId` TEXT NOT NULL, `source` TEXT NOT NULL, " +
                        "`timed` INTEGER NOT NULL DEFAULT 1, `segmentsJson` TEXT NOT NULL, `plain` TEXT NOT NULL, " +
                        "`dirty` INTEGER NOT NULL DEFAULT 0, `changedAt` INTEGER NOT NULL DEFAULT 0, PRIMARY KEY(`episodeId`))",
                )
                db.execSQL(
                    "CREATE TABLE IF NOT EXISTS `bookmarks` (`id` TEXT NOT NULL, `episodeId` TEXT NOT NULL, " +
                        "`feedUrl` TEXT NOT NULL, `episodeTitle` TEXT NOT NULL, `podcastTitle` TEXT NOT NULL, " +
                        "`imageUrl` TEXT, `audioUrl` TEXT, `positionMs` INTEGER NOT NULL, `startMs` INTEGER NOT NULL, " +
                        "`endMs` INTEGER NOT NULL, `note` TEXT NOT NULL, `createdAt` INTEGER NOT NULL, " +
                        "`deleted` INTEGER NOT NULL DEFAULT 0, `dirty` INTEGER NOT NULL DEFAULT 1, " +
                        "`changedAt` INTEGER NOT NULL DEFAULT 0, PRIMARY KEY(`id`))",
                )
                db.execSQL("CREATE INDEX IF NOT EXISTS `index_bookmarks_episodeId` ON `bookmarks` (`episodeId`)")
            }
        }

        /**
         * v7 (phase 7): automation rules on podcasts (all nullable, so nothing changes until set),
         * plus new tables playlists and listens. No existing data is touched.
         */
        val MIGRATION_6_7 = object : Migration(6, 7) {
            override fun migrate(db: SupportSQLiteDatabase) {
                db.execSQL("ALTER TABLE podcasts ADD COLUMN newEpisodeAction TEXT")
                db.execSQL("ALTER TABLE podcasts ADD COLUMN includeWords TEXT")
                db.execSQL("ALTER TABLE podcasts ADD COLUMN excludeWords TEXT")
                db.execSQL("ALTER TABLE podcasts ADD COLUMN minMinutes INTEGER")
                db.execSQL("ALTER TABLE podcasts ADD COLUMN maxMinutes INTEGER")
                db.execSQL("ALTER TABLE podcasts ADD COLUMN inboxDays INTEGER")
                db.execSQL("ALTER TABLE podcasts ADD COLUMN inboxKeep INTEGER")
                db.execSQL(
                    "CREATE TABLE IF NOT EXISTS `playlists` (`id` TEXT NOT NULL, `name` TEXT NOT NULL, " +
                        "`position` INTEGER NOT NULL DEFAULT 0, `filtersJson` TEXT NOT NULL, " +
                        "`deleted` INTEGER NOT NULL DEFAULT 0, `dirty` INTEGER NOT NULL DEFAULT 1, " +
                        "`changedAt` INTEGER NOT NULL DEFAULT 0, PRIMARY KEY(`id`))",
                )
                db.execSQL(
                    "CREATE TABLE IF NOT EXISTS `listens` (`id` TEXT NOT NULL, `episodeId` TEXT NOT NULL, " +
                        "`feedUrl` TEXT NOT NULL, `podcastTitle` TEXT NOT NULL, `episodeTitle` TEXT NOT NULL, " +
                        "`startedAt` INTEGER NOT NULL, `endedAt` INTEGER NOT NULL, `listenedMs` INTEGER NOT NULL, " +
                        "`fromMs` INTEGER NOT NULL, `toMs` INTEGER NOT NULL, `speed` REAL NOT NULL, " +
                        "`device` TEXT NOT NULL, `dirty` INTEGER NOT NULL DEFAULT 1, " +
                        "`changedAt` INTEGER NOT NULL DEFAULT 0, PRIMARY KEY(`id`))",
                )
                db.execSQL("CREATE INDEX IF NOT EXISTS `index_listens_startedAt` ON `listens` (`startedAt`)")
            }
        }

        /**
         * v8 (phase 10): Podcasting 2.0 extras (funding, people, finished shows, season and episode
         * numbers), the feed's stated length, skipped chapters, and the per-podcast ad trim. All new
         * columns are nullable or default to 0, so nothing existing changes.
         */
        val MIGRATION_7_8 = object : Migration(7, 8) {
            override fun migrate(db: SupportSQLiteDatabase) {
                db.execSQL("ALTER TABLE podcasts ADD COLUMN fundingUrl TEXT")
                db.execSQL("ALTER TABLE podcasts ADD COLUMN fundingText TEXT")
                db.execSQL("ALTER TABLE podcasts ADD COLUMN personsJson TEXT")
                db.execSQL("ALTER TABLE podcasts ADD COLUMN complete INTEGER NOT NULL DEFAULT 0")
                db.execSQL("ALTER TABLE podcasts ADD COLUMN adTrim TEXT")
                db.execSQL("ALTER TABLE episodes ADD COLUMN season INTEGER")
                db.execSQL("ALTER TABLE episodes ADD COLUMN episodeNo REAL")
                db.execSQL("ALTER TABLE episodes ADD COLUMN personsJson TEXT")
                db.execSQL("ALTER TABLE episodes ADD COLUMN feedDurationMs INTEGER NOT NULL DEFAULT 0")
                db.execSQL("ALTER TABLE episodes ADD COLUMN skippedChapters TEXT")
            }
        }

        /** v9 (phase 11): chapters, summaries and ad spans made from transcripts (a new table only). */
        val MIGRATION_8_9 = object : Migration(8, 9) {
            override fun migrate(db: SupportSQLiteDatabase) {
                db.execSQL(
                    "CREATE TABLE IF NOT EXISTS `episode_ai` (`episodeId` TEXT NOT NULL, `kind` TEXT NOT NULL, " +
                        "`dataJson` TEXT NOT NULL, `model` TEXT NOT NULL, `createdAt` INTEGER NOT NULL DEFAULT 0, " +
                        "`changedAt` INTEGER NOT NULL DEFAULT 0, PRIMARY KEY(`episodeId`, `kind`))",
                )
            }
        }

        /** v10 (phase 13): auto-titled bookmarks (one nullable column; nothing existing changes). */
        val MIGRATION_9_10 = object : Migration(9, 10) {
            override fun migrate(db: SupportSQLiteDatabase) {
                db.execSQL("ALTER TABLE bookmarks ADD COLUMN title TEXT")
            }
        }

        /** v11 (phase 15): indexes only, for the lists that re-query after every play-position save. */
        val MIGRATION_10_11 = object : Migration(10, 11) {
            override fun migrate(db: SupportSQLiteDatabase) {
                db.execSQL("CREATE INDEX IF NOT EXISTS `index_episodes_queuePosition` ON `episodes` (`queuePosition`)")
                db.execSQL("CREATE INDEX IF NOT EXISTS `index_episodes_inInbox` ON `episodes` (`inInbox`)")
                db.execSQL("CREATE INDEX IF NOT EXISTS `index_episodes_lastPlayedAt` ON `episodes` (`lastPlayedAt`)")
                db.execSQL("CREATE INDEX IF NOT EXISTS `index_episodes_dirty` ON `episodes` (`dirty`)")
            }
        }

        /** v12 (phase 20): serial shows (itunes:type) and the catch-up drip switch. */
        val MIGRATION_11_12 = object : Migration(11, 12) {
            override fun migrate(db: SupportSQLiteDatabase) {
                db.execSQL("ALTER TABLE podcasts ADD COLUMN serial INTEGER NOT NULL DEFAULT 0")
                db.execSQL("ALTER TABLE podcasts ADD COLUMN drip INTEGER NOT NULL DEFAULT 0")
            }
        }

        /**
         * v13 (row 28): Smart Speed strength per show (B11), the feed's ETag / Last-Modified (K2), the
         * enclosure size and "updated audio" time (A19, A6), and the audio length a transcript was made
         * from (A18). New columns only, all nullable or with a default; nothing existing changes.
         */
        val MIGRATION_12_13 = object : Migration(12, 13) {
            override fun migrate(db: SupportSQLiteDatabase) {
                db.execSQL("ALTER TABLE podcasts ADD COLUMN smartSpeedStrength TEXT")
                db.execSQL("ALTER TABLE podcasts ADD COLUMN feedEtag TEXT")
                db.execSQL("ALTER TABLE podcasts ADD COLUMN feedLastModified TEXT")
                db.execSQL("ALTER TABLE episodes ADD COLUMN enclosureBytes INTEGER NOT NULL DEFAULT 0")
                db.execSQL("ALTER TABLE episodes ADD COLUMN audioUpdatedAt INTEGER NOT NULL DEFAULT 0")
                db.execSQL("ALTER TABLE transcripts ADD COLUMN audioDurationMs INTEGER NOT NULL DEFAULT 0")
            }
        }

        /**
         * v14 (row 33, E1 and E2): a new table for each show's Names and terms and word fixes. Nothing
         * existing changes.
         */
        val MIGRATION_13_14 = object : Migration(13, 14) {
            override fun migrate(db: SupportSQLiteDatabase) {
                db.execSQL(
                    "CREATE TABLE IF NOT EXISTS `podcast_terms` (`feedUrl` TEXT NOT NULL, `termsJson` TEXT, " +
                        "`fixesJson` TEXT NOT NULL, `dirty` INTEGER NOT NULL DEFAULT 1, " +
                        "`changedAt` INTEGER NOT NULL DEFAULT 0, PRIMARY KEY(`feedUrl`))",
                )
            }
        }

        /**
         * v15 (row 34, B2): the jump record, a new table `jumps` on the phone only. Nothing existing
         * changes.
         */
        val MIGRATION_14_15 = object : Migration(14, 15) {
            override fun migrate(db: SupportSQLiteDatabase) {
                db.execSQL(
                    "CREATE TABLE IF NOT EXISTS `jumps` (`id` INTEGER PRIMARY KEY AUTOINCREMENT NOT NULL, " +
                        "`episodeId` TEXT NOT NULL, `at` INTEGER NOT NULL, `fromMs` INTEGER NOT NULL, " +
                        "`toMs` INTEGER NOT NULL, `cause` TEXT NOT NULL, `device` TEXT NOT NULL)",
                )
                db.execSQL("CREATE INDEX IF NOT EXISTS `index_jumps_episodeId` ON `jumps` (`episodeId`)")
                db.execSQL("CREATE INDEX IF NOT EXISTS `index_jumps_at` ON `jumps` (`at`)")
            }
        }

        /**
         * v16 (row 35): the activity log of automatic actions (D1, this phone only) and each show's own
         * "counts as finished" threshold (B4; null = the app-wide setting). A new table and one nullable
         * column; nothing existing changes.
         */
        val MIGRATION_15_16 = object : Migration(15, 16) {
            override fun migrate(db: SupportSQLiteDatabase) {
                db.execSQL(
                    "CREATE TABLE IF NOT EXISTS `activity` (`id` INTEGER PRIMARY KEY AUTOINCREMENT NOT NULL, " +
                        "`at` INTEGER NOT NULL, `kind` TEXT NOT NULL, `text` TEXT NOT NULL, `detail` TEXT, " +
                        "`episodeIds` TEXT NOT NULL, `undo` TEXT, `undoneAt` INTEGER NOT NULL)",
                )
                db.execSQL("CREATE INDEX IF NOT EXISTS `index_activity_at` ON `activity` (`at`)")
                db.execSQL("ALTER TABLE podcasts ADD COLUMN finishThresholdMs INTEGER")
            }
        }

        /**
         * Row 36 (v17): episodes.starred (D10). Pinned shows' own order (D16) uses the existing
         * podcasts.sortOrder column, so nothing else changes.
         */
        val MIGRATION_16_17 = object : Migration(16, 17) {
            override fun migrate(db: SupportSQLiteDatabase) {
                db.execSQL("ALTER TABLE episodes ADD COLUMN starred INTEGER NOT NULL DEFAULT 0")
            }
        }

        /** v18 (audiobooks phase 1): a book's queue switch, one chapter at a time (0) or the whole book (1). */
        val MIGRATION_17_18 = object : Migration(17, 18) {
            override fun migrate(db: SupportSQLiteDatabase) {
                db.execSQL("ALTER TABLE podcasts ADD COLUMN bookWhole INTEGER NOT NULL DEFAULT 0")
            }
        }

        /** v19: the transcribed words of an audiobook bookmark (one nullable column; nothing existing changes). */
        val MIGRATION_18_19 = object : Migration(18, 19) {
            override fun migrate(db: SupportSQLiteDatabase) {
                db.execSQL("ALTER TABLE bookmarks ADD COLUMN quote TEXT")
            }
        }

        /**
         * v20: Snooze (episodes.snoozedUntil, returnedAt), trailer and bonus rules (episodes.episodeType,
         * podcasts.skipTypes) and moved feeds (podcasts.fetchUrl, redirectUrl). Only new columns; nothing existing changes.
         */
        val MIGRATION_19_20 = object : Migration(19, 20) {
            override fun migrate(db: SupportSQLiteDatabase) {
                db.execSQL("ALTER TABLE episodes ADD COLUMN snoozedUntil INTEGER NOT NULL DEFAULT 0")
                db.execSQL("ALTER TABLE episodes ADD COLUMN returnedAt INTEGER NOT NULL DEFAULT 0")
                db.execSQL("ALTER TABLE episodes ADD COLUMN episodeType TEXT")
                db.execSQL("ALTER TABLE podcasts ADD COLUMN skipTypes TEXT")
                db.execSQL("ALTER TABLE podcasts ADD COLUMN fetchUrl TEXT")
                db.execSQL("ALTER TABLE podcasts ADD COLUMN redirectUrl TEXT")
            }
        }

        /** v21: audiobook sync (episodes.bookKey). Only a new column; nothing existing changes. */
        val MIGRATION_20_21 = object : Migration(20, 21) {
            override fun migrate(db: SupportSQLiteDatabase) {
                db.execSQL("ALTER TABLE episodes ADD COLUMN bookKey TEXT")
            }
        }

        /** v22: transcripts of audiobook chapters, in pieces (they stay on this phone). */
        val MIGRATION_21_22 = object : Migration(21, 22) {
            override fun migrate(db: SupportSQLiteDatabase) {
                db.execSQL(
                    "CREATE TABLE IF NOT EXISTS `book_texts` (`episodeId` TEXT NOT NULL, `startMs` INTEGER NOT NULL, " +
                        "`endMs` INTEGER NOT NULL, `segmentsJson` TEXT NOT NULL, `plain` TEXT NOT NULL, " +
                        "`createdAt` INTEGER NOT NULL, PRIMARY KEY(`episodeId`, `startMs`))",
                )
            }
        }

        /** Every migration, oldest first (a test checks they join up to [VERSION]). */
        val ALL_MIGRATIONS: Array<Migration> get() = arrayOf(
            MIGRATION_1_2, MIGRATION_2_3, MIGRATION_3_4, MIGRATION_4_5, MIGRATION_5_6, MIGRATION_6_7,
            MIGRATION_7_8, MIGRATION_8_9, MIGRATION_9_10, MIGRATION_10_11, MIGRATION_11_12, MIGRATION_12_13,
            MIGRATION_13_14, MIGRATION_14_15, MIGRATION_15_16, MIGRATION_16_17, MIGRATION_17_18,
            MIGRATION_18_19, MIGRATION_19_20, MIGRATION_20_21, MIGRATION_21_22,
        )

        /** Episodes published within this window are uploaded even without listening state. */
        const val RECENT_MS = 60L * 24 * 60 * 60 * 1000

        /**
         * Opens the database file [name] in the app's databases folder. Row 25: a restore opens the
         * backup under another name first ([com.earshot.app.data.LibrarySafety.RESTORE_TRIAL_DB]), so
         * its upgrade runs on a scratch copy. The app itself opens through LibrarySafety.open.
         */
        fun build(context: Context, name: String = "earshot.db"): AppDatabase =
            Room.databaseBuilder(context, AppDatabase::class.java, name)
                .addMigrations(*ALL_MIGRATIONS)
                // Upgrades must always migrate (subscriptions live here). Only a downgrade, which
                // only happens when installing an older dev build, may start from scratch.
                .fallbackToDestructiveMigrationOnDowngrade(dropAllTables = true)
                .build()
    }
}
