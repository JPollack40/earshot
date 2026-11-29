package com.earshot.app.data

import android.content.Context
import android.content.Intent
import android.net.Uri
import android.util.Log
import com.earshot.app.BuildConfig
import com.earshot.app.EarshotApp
import com.earshot.app.data.db.AppDatabase
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import org.json.JSONObject
import java.io.File
import java.util.zip.ZipEntry
import java.util.zip.ZipInputStream
import java.util.zip.ZipOutputStream

/**
 * Full backup and restore (phase 9): everything on this phone in one .zip file, so the library can
 * move between installs that can't update each other (the debug build and the release build are
 * signed with different keys), or to a new phone without relying on sync.
 *
 * The file holds the whole database (podcasts, pins, episodes and their state, queue, transcripts,
 * bookmarks, playlists, listening history, AI results), this phone's settings, and a manifest.
 * Downloads aren't included (they download again), nor the sign-in (sign in again after restoring).
 *
 * Row 25: the backup's database is a consistent snapshot, and a restore proves the backup (integrity
 * check, opened and upgraded by Room in a scratch copy) before it replaces anything, keeping the
 * current library as a fallback until the restored one has opened ([LibrarySafety]).
 */
object Backup {
    private const val TAG = "Backup"
    private const val DB_NAME = LibrarySafety.DB_NAME
    private const val DB_ENTRY = "earshot.db"
    private const val SETTINGS_ENTRY = "settings.xml"
    private const val MANIFEST_ENTRY = "manifest.json"
    private const val SNAPSHOT_NAME = "backup-snapshot.db"

    /**
     * Newest database version this build understands. Phase 15: read from AppDatabase; it was a copy
     * left at 9, so since v10 (phase 13) a backup made by the same app was refused as "newer".
     */
    private const val SCHEMA = AppDatabase.VERSION

    class BackupException(message: String) : Exception(message)

    data class Info(val createdAt: Long, val appVersion: String, val schema: Int, val podcasts: Int, val episodes: Int)

    fun fileName(now: Long = System.currentTimeMillis()): String =
        "earshot-backup-" + java.text.SimpleDateFormat("yyyy-MM-dd", java.util.Locale.US).format(java.util.Date(now)) + ".zip"

    /**
     * Writes the backup to [uri] (from the system's "save as" picker). Row 25 (A2): the database in
     * the file is a consistent snapshot ([LibrarySafety.snapshot]), proven by an integrity check, and
     * the counts in the manifest come from that snapshot, not from the live database.
     */
    suspend fun export(app: EarshotApp, uri: Uri): Info = withContext(Dispatchers.IO) {
        val snap = File(app.cacheDir, SNAPSHOT_NAME)
        try {
            try {
                LibrarySafety.snapshot(app.db.openHelper.writableDatabase, app.getDatabasePath(DB_NAME), snap)
            } catch (e: Exception) {
                Log.w(TAG, "Snapshot failed", e)
                throw BackupException("Couldn't copy the library: ${e.message}")
            }
            val proof = try {
                LibrarySafety.check(snap)
            } catch (e: Exception) {
                throw BackupException("The copy didn't pass its check (${e.message}). Nothing was saved; try again.")
            }
            val settingsFile = File(File(app.applicationInfo.dataDir, "shared_prefs"), "settings.xml")
            val now = System.currentTimeMillis()
            val manifest = JSONObject()
                .put("app", "earshot")
                .put("createdAt", now)
                .put("appVersion", BuildConfig.VERSION_NAME)
                .put("schema", proof.version)
                .put("podcasts", proof.podcasts)
                .put("episodes", proof.episodes)
            val out = app.contentResolver.openOutputStream(uri, "wt") ?: throw BackupException("Couldn't open the file to write")
            ZipOutputStream(out.buffered()).use { zip ->
                zip.putNextEntry(ZipEntry(MANIFEST_ENTRY))
                zip.write(manifest.toString(2).toByteArray())
                zip.closeEntry()
                zip.putNextEntry(ZipEntry(DB_ENTRY))
                snap.inputStream().use { it.copyTo(zip) }
                zip.closeEntry()
                if (settingsFile.exists()) {
                    zip.putNextEntry(ZipEntry(SETTINGS_ENTRY))
                    settingsFile.inputStream().use { it.copyTo(zip) }
                    zip.closeEntry()
                }
            }
            Log.i(TAG, "Backed up ${proof.podcasts} podcasts, ${proof.episodes} episodes (schema ${proof.version})")
            Info(now, BuildConfig.VERSION_NAME, proof.version, proof.podcasts, proof.episodes)
        } finally {
            LibrarySafety.deleteWithSideFiles(snap)
        }
    }

    /**
     * Reads a backup and proves it. Nothing on the phone changes yet. Row 25 (A1): the backup's
     * database must pass SQLite's integrity check, be no newer than this app, and open through Room
     * in a scratch copy ([LibrarySafety.RESTORE_TRIAL_DB]), so an older backup is upgraded and
     * checked there, not over the real library. The counts shown come from that proven copy.
     */
    suspend fun inspect(app: EarshotApp, uri: Uri): Info = withContext(Dispatchers.IO) {
        val dir = stagingDir(app)
        dir.deleteRecursively()
        dir.mkdirs()
        val trial = app.getDatabasePath(LibrarySafety.RESTORE_TRIAL_DB)
        LibrarySafety.deleteWithSideFiles(trial)
        var manifest: JSONObject? = null
        val input = app.contentResolver.openInputStream(uri) ?: throw BackupException("Couldn't open that file")
        try {
            ZipInputStream(input.buffered()).use { zip ->
                while (true) {
                    val entry = zip.nextEntry ?: break
                    when (entry.name) {
                        MANIFEST_ENTRY -> manifest = JSONObject(zip.readBytes().decodeToString())
                        DB_ENTRY, SETTINGS_ENTRY -> File(dir, entry.name).outputStream().use { zip.copyTo(it) }
                    }
                }
            }
        } catch (e: java.io.IOException) {
            // A zip cut short (a half-downloaded file) ends here.
            throw BackupException("That backup file is incomplete or damaged. Your library is unchanged.")
        } catch (e: org.json.JSONException) {
            throw BackupException("That isn't an Earshot backup")
        }
        val m = manifest ?: throw BackupException("That isn't an Earshot backup")
        val staged = File(dir, DB_ENTRY)
        if (m.optString("app") != "earshot" || !staged.exists()) throw BackupException("That isn't an Earshot backup")
        // 1. The file itself: integrity check, and the database's own version (Room keeps it in user_version).
        val proof = try {
            LibrarySafety.check(staged)
        } catch (e: Exception) {
            throw BackupException("That backup is damaged (${e.message}). Your library is unchanged.")
        }
        if (proof.version > SCHEMA) {
            throw BackupException("This backup is from a newer Earshot (${m.optString("appVersion")}). Update the app first, then restore.")
        }
        if (proof.version < 1) throw BackupException("The backup's database is empty or damaged")
        // 2. Open it through Room in a scratch copy: upgrades run there, and Room checks the layout.
        staged.copyTo(trial, overwrite = true)
        staged.delete()
        val trialDb = AppDatabase.build(app, LibrarySafety.RESTORE_TRIAL_DB)
        val opened = try {
            val db = trialDb.openHelper.writableDatabase
            val rows = LibrarySafety.integrityRows(db)
            if (!LibrarySafety.integrityOk(rows)) throw IllegalStateException("check after opening: ${rows.firstOrNull()}")
            val podcasts = db.query("SELECT COUNT(*) FROM podcasts").use { if (it.moveToFirst()) it.getInt(0) else 0 }
            val episodes = db.query("SELECT COUNT(*) FROM episodes").use { if (it.moveToFirst()) it.getInt(0) else 0 }
            // Downloads whose files aren't on this phone are shown as not downloaded (they download again).
            val gone = mutableListOf<String>()
            db.query("SELECT id, localPath FROM episodes WHERE downloadState != 0 OR localPath IS NOT NULL").use { c ->
                while (c.moveToNext()) {
                    val path = c.getString(1)
                    if (path == null || !File(path).exists()) gone += c.getString(0)
                }
            }
            for (id in gone) {
                db.execSQL(
                    "UPDATE episodes SET downloadState = 0, downloadProgress = 0, localPath = NULL, downloadedAt = 0 WHERE id = ?",
                    arrayOf<Any?>(id),
                )
            }
            // Fold the write-ahead log in, so the proven copy is one file when it's swapped in.
            val busy = db.query("PRAGMA wal_checkpoint(TRUNCATE)").use { if (it.moveToFirst()) it.getInt(0) else 1 }
            if (busy != 0) throw IllegalStateException("couldn't finish writing the copy")
            podcasts to episodes
        } catch (e: Exception) {
            Log.w(TAG, "Backup didn't open in the scratch copy", e)
            runCatching { trialDb.close() }
            LibrarySafety.deleteWithSideFiles(trial)
            throw BackupException("This version of Earshot couldn't open that backup (${e.message}). Your library is unchanged.")
        }
        trialDb.close()
        if (File(trial.path + "-wal").let { it.exists() && it.length() > 0 }) {
            LibrarySafety.deleteWithSideFiles(trial)
            throw BackupException("Couldn't finish preparing the backup. Your library is unchanged; try again.")
        }
        Info(m.optLong("createdAt"), m.optString("appVersion"), proof.version, opened.first, opened.second)
    }

    /** Forgets a backup that was inspected but not restored. */
    fun discardInspected(app: EarshotApp) {
        stagingDir(app).deleteRecursively()
        LibrarySafety.deleteWithSideFiles(app.getDatabasePath(LibrarySafety.RESTORE_TRIAL_DB))
    }

    /**
     * Replaces this phone's database and settings with the backup proven by [inspect], then restarts
     * the app. Runs off the main thread. Row 25 (A1): the current library is renamed, not deleted, and
     * kept until the restored one has opened once ([LibrarySafety.open] puts it back if it doesn't).
     * Sync starts over afterwards: the next sync pulls everything and newer changes win.
     */
    suspend fun restoreAndRestart(app: EarshotApp): Unit = withContext(Dispatchers.IO) {
        val dir = stagingDir(app)
        val trial = app.getDatabasePath(LibrarySafety.RESTORE_TRIAL_DB)
        if (!trial.exists()) throw BackupException("Choose the backup again")
        // Fold the live write-ahead log in, so the fallback copy is complete in one file.
        runCatching { app.db.openHelper.writableDatabase.query("PRAGMA wal_checkpoint(TRUNCATE)").use { it.moveToFirst() } }
        app.db.close()
        if (LibrarySafety.swapInRestored(app)) {
            val prefsDir = File(app.applicationInfo.dataDir, "shared_prefs")
            File(dir, SETTINGS_ENTRY).takeIf { it.exists() }?.copyTo(File(prefsDir, "settings.xml"), overwrite = true)
            // Pull everything again on the next sync (changed_at decides which side's change wins).
            // Every pull cursor (rev_<table>, plus rev_<table>_top / _ck since row 27) goes, whatever the table.
            val syncState = app.getSharedPreferences("sync_state", Context.MODE_PRIVATE)
            val clear = syncState.edit()
            for (k in syncState.all.keys) if (k.startsWith("rev_")) clear.remove(k)
            clear.commit()
            Log.i(TAG, "Restored a backup; restarting")
        } else {
            // The old library is back in place, but the database is closed, so restart either way.
            Log.w(TAG, "Couldn't swap the backup in; the library is unchanged. Restarting")
            LibrarySafety.noteRestoreRolledBack(app)
        }
        dir.deleteRecursively()
        val launch = app.packageManager.getLaunchIntentForPackage(app.packageName)
        if (launch?.component != null) {
            app.startActivity(Intent.makeRestartActivityTask(launch.component).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
        }
        Runtime.getRuntime().exit(0)
    }

    private fun stagingDir(context: Context) = File(context.cacheDir, "restore")
}
