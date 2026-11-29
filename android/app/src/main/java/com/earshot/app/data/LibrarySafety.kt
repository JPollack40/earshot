package com.earshot.app.data

import android.content.Context
import android.database.sqlite.SQLiteDatabase
import android.util.Log
import androidx.sqlite.db.SupportSQLiteDatabase
import com.earshot.app.data.db.AppDatabase
import java.io.File

/**
 * Row 25 (A1, A2): keeps the library safe around restores, backups and app updates.
 *
 * - [open] opens the app's database at start. Before Room upgrades an older database (an app update
 *   with a new database version), a copy of it is kept in `no_backup/library-safety/` (the last two).
 *   After a restore, the library that was on the phone before stays as a fallback copy until the
 *   restored database has opened once; if it can't open, the old library is put back.
 * - [snapshot] writes a consistent single-file copy of a live database: `VACUUM INTO` where the
 *   phone's SQLite is 3.27 or newer (checked at run time), otherwise a checked checkpoint and a copy
 *   made while holding the write lock.
 * - [check] proves a database file: integrity check, its version, and the podcast and episode counts.
 */
object LibrarySafety {
    private const val TAG = "LibrarySafety"
    const val DB_NAME = "earshot.db"

    /** The library that was on the phone before a restore, kept until the restored one has opened. */
    const val BEFORE_RESTORE_DB = "earshot-before-restore.db"

    /** A backup being proven: unzipped, then opened and upgraded by Room here, before it replaces anything. */
    const val RESTORE_TRIAL_DB = "earshot-restore-trial.db"

    private const val PREFS = "library_safety"
    private const val KEY_RESTORE_PENDING = "restore_pending"
    private const val KEY_RESTORE_ROLLED_BACK = "restore_rolled_back"
    private const val SETTINGS_BEFORE_RESTORE = "settings-before-restore.xml"
    private const val UPGRADE_PREFIX = "earshot-v"
    private const val UPGRADE_SUFFIX = "-before-upgrade.db"

    /** How many pre-upgrade copies to keep. */
    const val KEEP_UPGRADE_COPIES = 2

    class Proof(val version: Int, val podcasts: Int, val episodes: Int)

    // ---- Pure rules (unit tested) ----

    /** True when SQLite [version] (as `select sqlite_version()` gives it, e.g. "3.39.2") has `VACUUM INTO` (3.27.0+). */
    fun supportsVacuumInto(version: String?): Boolean {
        val parts = version?.trim()?.split('.')?.map { it.takeWhile(Char::isDigit).toIntOrNull() ?: return false } ?: return false
        if (parts.size < 2) return false
        val major = parts[0]
        val minor = parts[1]
        return major > 3 || (major == 3 && minor >= 27)
    }

    /** `PRAGMA integrity_check` passes only when it returns exactly one row, "ok". */
    fun integrityOk(rows: List<String>): Boolean = rows.size == 1 && rows[0].trim().equals("ok", ignoreCase = true)

    /** A path as an SQL string literal (for `VACUUM INTO`). */
    fun sqlQuote(s: String): String = "'" + s.replace("'", "''") + "'"

    /** A pre-upgrade copy is taken when the database on disk is older than this build's (never for a new install or a downgrade). */
    fun needsUpgradeCopy(onDiskVersion: Int, appVersion: Int): Boolean = onDiskVersion in 1 until appVersion

    /** File name of a pre-upgrade copy. */
    fun upgradeCopyName(fromVersion: Int, at: Long): String = "$UPGRADE_PREFIX$fromVersion-$at$UPGRADE_SUFFIX"

    /** Which pre-upgrade copies to delete: all but the newest [keep], by the time in their names. */
    fun upgradeCopiesToDelete(names: List<String>, keep: Int = KEEP_UPGRADE_COPIES): List<String> =
        names.filter { it.startsWith(UPGRADE_PREFIX) && it.endsWith(UPGRADE_SUFFIX) }
            .sortedByDescending { it.removeSuffix(UPGRADE_SUFFIX).substringAfterLast('-').toLongOrNull() ?: 0L }
            .drop(keep)

    fun sideFiles(db: File): List<File> = listOf(File(db.path + "-wal"), File(db.path + "-shm"), File(db.path + "-journal"))

    fun deleteWithSideFiles(db: File) {
        db.delete()
        sideFiles(db).forEach { it.delete() }
    }

    private fun prefs(context: Context) = context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)

    fun safetyDir(context: Context) = File(context.noBackupFilesDir, "library-safety")

    // ---- Opening the app's database ----

    /** Opens the app's database (replaces a plain AppDatabase.build in EarshotApp.onCreate). */
    fun open(context: Context): AppDatabase {
        if (prefs(context).getBoolean(KEY_RESTORE_PENDING, false)) return openAfterRestore(context)
        try {
            copyBeforeUpgrade(context)
        } catch (e: Exception) {
            // A failed copy must not stop the app from opening; Room still migrates as before.
            Log.w(TAG, "Couldn't copy the library before the upgrade", e)
        }
        return AppDatabase.build(context)
    }

    /** Before Room upgrades an older database, keeps a copy of it (the last [KEEP_UPGRADE_COPIES]). */
    private fun copyBeforeUpgrade(context: Context) {
        val live = context.getDatabasePath(DB_NAME)
        if (!live.exists()) return
        val version = SQLiteDatabase.openDatabase(live.path, null, SQLiteDatabase.OPEN_READONLY).use { it.version }
        if (!needsUpgradeCopy(version, AppDatabase.VERSION)) return
        val dir = safetyDir(context).apply { mkdirs() }
        val dest = File(dir, upgradeCopyName(version, System.currentTimeMillis()))
        // Nothing else has the database open yet (Application.onCreate runs before any service).
        // Read-write, as the restore check always opened it: VACUUM INTO writes a new file.
        SQLiteDatabase.openDatabase(live.path, null, SQLiteDatabase.OPEN_READWRITE).use { db ->
            val sqlite = db.rawQuery("select sqlite_version()", null).use { if (it.moveToFirst()) it.getString(0) else null }
            if (supportsVacuumInto(sqlite)) {
                deleteWithSideFiles(dest)
                db.execSQL("VACUUM INTO " + sqlQuote(dest.path))
            } else {
                live.copyTo(dest, overwrite = true)
                File(live.path + "-wal").takeIf { it.exists() }?.copyTo(File(dest.path + "-wal"), overwrite = true)
            }
        }
        if (File(dest.path + "-wal").exists()) {
            // Fold a copied write-ahead log into the copy, so it's one file.
            SQLiteDatabase.openDatabase(dest.path, null, SQLiteDatabase.OPEN_READWRITE).use { db ->
                db.rawQuery("PRAGMA journal_mode=DELETE", null).use { it.moveToFirst() }
            }
        }
        val rows = integrityRows(dest)
        if (!integrityOk(rows)) {
            Log.w(TAG, "Pre-upgrade copy failed its check (${rows.take(3)}); not kept")
            deleteWithSideFiles(dest)
            return
        }
        sideFiles(dest).forEach { it.delete() }
        Log.i(TAG, "Kept a copy of the v$version library before upgrading to v${AppDatabase.VERSION}: ${dest.name}")
        val names = dir.list()?.toList().orEmpty()
        for (name in upgradeCopiesToDelete(names)) deleteWithSideFiles(File(dir, name))
    }

    /**
     * First start after a restore: the restored database must open (through Room) before the
     * library that was here before is deleted. If it doesn't, the old library is put back.
     */
    private fun openAfterRestore(context: Context): AppDatabase {
        val db = AppDatabase.build(context)
        try {
            db.openHelper.writableDatabase.query("SELECT COUNT(*) FROM podcasts").use { it.moveToFirst() }
            prefs(context).edit().remove(KEY_RESTORE_PENDING).commit()
            deleteWithSideFiles(context.getDatabasePath(BEFORE_RESTORE_DB))
            File(safetyDir(context), SETTINGS_BEFORE_RESTORE).delete()
            Log.i(TAG, "The restored library opened; the previous copy was removed")
            return db
        } catch (e: Exception) {
            Log.e(TAG, "The restored library didn't open; putting the previous one back", e)
            runCatching { db.close() }
        }
        val live = context.getDatabasePath(DB_NAME)
        val before = context.getDatabasePath(BEFORE_RESTORE_DB)
        if (before.exists()) {
            deleteWithSideFiles(live)
            before.renameTo(live)
            File(before.path + "-wal").takeIf { it.exists() }?.renameTo(File(live.path + "-wal"))
            sideFiles(before).forEach { it.delete() }
        }
        val settings = File(safetyDir(context), SETTINGS_BEFORE_RESTORE)
        if (settings.exists()) {
            settings.copyTo(settingsFile(context), overwrite = true)
            settings.delete()
        }
        prefs(context).edit().remove(KEY_RESTORE_PENDING).putBoolean(KEY_RESTORE_ROLLED_BACK, true).commit()
        return AppDatabase.build(context)
    }

    /** Records that a restore was undone and the previous library kept, for [takeRestoreRolledBack]. */
    fun noteRestoreRolledBack(context: Context) {
        prefs(context).edit().putBoolean(KEY_RESTORE_ROLLED_BACK, true).commit()
    }

    /** True once after a restore had to be undone (the app says so). */
    fun takeRestoreRolledBack(context: Context): Boolean {
        val p = prefs(context)
        if (!p.getBoolean(KEY_RESTORE_ROLLED_BACK, false)) return false
        p.edit().remove(KEY_RESTORE_ROLLED_BACK).apply()
        return true
    }

    private fun settingsFile(context: Context) = File(File(context.applicationInfo.dataDir, "shared_prefs"), "settings.xml")

    /**
     * Swaps the proven backup ([RESTORE_TRIAL_DB]) in for the live database. The live database is
     * renamed (not deleted) to [BEFORE_RESTORE_DB] and kept until the restored one opens. The app's
     * Room database must already be closed. Returns false (with the old library back in place) if the
     * swap couldn't be made.
     */
    fun swapInRestored(context: Context): Boolean {
        val live = context.getDatabasePath(DB_NAME)
        val trial = context.getDatabasePath(RESTORE_TRIAL_DB)
        val before = context.getDatabasePath(BEFORE_RESTORE_DB)
        if (!trial.exists()) return false
        deleteWithSideFiles(before)
        val dir = safetyDir(context).apply { mkdirs() }
        settingsFile(context).takeIf { it.exists() }?.copyTo(File(dir, SETTINGS_BEFORE_RESTORE), overwrite = true)
        if (live.exists() && !live.renameTo(before)) return false
        File(live.path + "-wal").takeIf { it.exists() }?.renameTo(File(before.path + "-wal"))
        sideFiles(live).forEach { it.delete() }
        sideFiles(trial).forEach { it.delete() }
        if (!trial.renameTo(live)) {
            // Put the old library back exactly as it was.
            before.renameTo(live)
            File(before.path + "-wal").takeIf { it.exists() }?.renameTo(File(live.path + "-wal"))
            File(dir, SETTINGS_BEFORE_RESTORE).delete()
            return false
        }
        prefs(context).edit().putBoolean(KEY_RESTORE_PENDING, true).commit()
        return true
    }

    // ---- Snapshots and checks ----

    /**
     * Writes a consistent single-file copy of the live database [db] (whose file is [liveFile]) to
     * [dest]. Throws if the database stays too busy for a safe copy.
     */
    fun snapshot(db: SupportSQLiteDatabase, liveFile: File, dest: File) {
        deleteWithSideFiles(dest) // VACUUM INTO needs a target that doesn't exist yet
        dest.parentFile?.mkdirs()
        val sqlite = db.query("select sqlite_version()").use { if (it.moveToFirst()) it.getString(0) else null }
        if (supportsVacuumInto(sqlite)) {
            db.execSQL("VACUUM INTO " + sqlQuote(dest.path))
            return
        }
        // Older SQLite (Android 10 and earlier): fold the write-ahead log in, then copy the file while
        // holding the write lock, so nothing can change it mid-copy.
        val wal = File(liveFile.path + "-wal")
        repeat(SNAPSHOT_TRIES) {
            val busy = db.query("PRAGMA wal_checkpoint(TRUNCATE)").use { c -> if (c.moveToFirst()) c.getInt(0) else 1 }
            if (busy == 0) {
                db.beginTransaction()
                try {
                    // A write between the checkpoint and the lock would leave changes in the log: try again.
                    if (!wal.exists() || wal.length() == 0L) {
                        liveFile.copyTo(dest, overwrite = true)
                        return
                    }
                } finally {
                    db.endTransaction()
                }
            }
            Thread.sleep(SNAPSHOT_RETRY_MS)
        }
        throw IllegalStateException("The library was busy; try again in a moment")
    }

    private const val SNAPSHOT_TRIES = 10
    private const val SNAPSHOT_RETRY_MS = 300L

    fun integrityRows(file: File): List<String> =
        SQLiteDatabase.openDatabase(file.path, null, SQLiteDatabase.OPEN_READONLY).use { db -> integrityRows(db) }

    private fun integrityRows(db: SQLiteDatabase): List<String> =
        db.rawQuery("PRAGMA integrity_check", null).use { c ->
            buildList { while (c.moveToNext()) add(c.getString(0) ?: "") }
        }

    fun integrityRows(db: SupportSQLiteDatabase): List<String> =
        db.query("PRAGMA integrity_check").use { c ->
            buildList { while (c.moveToNext()) add(c.getString(0) ?: "") }
        }

    /** Proves [file] (read only): it passes the integrity check, and gives its version and counts. Throws if not. */
    fun check(file: File): Proof =
        SQLiteDatabase.openDatabase(file.path, null, SQLiteDatabase.OPEN_READONLY).use { db ->
            val rows = integrityRows(db)
            if (!integrityOk(rows)) throw IllegalStateException("the database is damaged (${rows.firstOrNull() ?: "no answer"})")
            Proof(db.version, countOrZero(db, "podcasts"), countOrZero(db, "episodes"))
        }

    private fun countOrZero(db: SQLiteDatabase, table: String): Int =
        try {
            db.rawQuery("SELECT COUNT(*) FROM $table", null).use { if (it.moveToFirst()) it.getInt(0) else 0 }
        } catch (e: Exception) {
            0
        }
}
