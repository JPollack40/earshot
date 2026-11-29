package com.earshot.app.data

import android.content.Context
import android.content.Intent
import android.util.Log
import com.earshot.app.EarshotApp
import java.io.File

/**
 * Row 30 (I2): "Also clear this phone", after deleting the account. Only ever run when the person ticks
 * that box and types DELETE: without it the phone keeps its library (Serena's rule that a library must
 * survive is about upgrades; this is the person's own choice).
 *
 * Removes downloads, the library database, transcripts and chapters kept in files, waiting problem
 * reports and the settings, then restarts Earshot empty, as on a fresh install. Kept: this phone's id
 * ("device") and the update-check state ("updates", "remote_config"), which hold nothing personal.
 */
object ClearPhone {
    private const val TAG = "Earshot"
    private const val DB_NAME = "earshot.db"
    private val PREFS = listOf(
        "settings", "sync_auth", "sync_state", "transcripts", "speaker_lab", "chapter_rules", "speaker_names", "crash_reports",
        // Later rows: sleep-timer holds (episode titles), library safety notes, the sync notice, the push token state.
        "playback_safety", "library_safety", "sync_notice", "push",
    )

    suspend fun clearAndRestart(app: EarshotApp) {
        runCatching { app.repository.deleteAllDownloads() }
        runCatching { androidx.work.WorkManager.getInstance(app).cancelAllWork() }
        app.db.close()
        val dbFile = app.getDatabasePath(DB_NAME)
        listOf(dbFile, File(dbFile.path + "-wal"), File(dbFile.path + "-shm"), File(dbFile.path + "-journal")).forEach { it.delete() }
        // Row 25's safety copies hold the library too: the copies kept before an upgrade (library-safety in
        // no_backup) and the before-restore and restore-trial databases next to the live one.
        LibrarySafety.safetyDir(app).deleteRecursively()
        dbFile.parentFile?.listFiles()?.filter { it.name.startsWith("earshot") }?.forEach { it.delete() }
        app.filesDir.listFiles()?.forEach { it.deleteRecursively() }
        app.cacheDir.listFiles()?.forEach { it.deleteRecursively() }
        (app.getExternalFilesDir(null))?.listFiles()?.forEach { it.deleteRecursively() }
        for (name in PREFS) app.getSharedPreferences(name, Context.MODE_PRIVATE).edit().clear().commit()
        Log.i(TAG, "Cleared this phone after deleting the account; restarting")
        val launch = app.packageManager.getLaunchIntentForPackage(app.packageName)
        if (launch?.component != null) {
            app.startActivity(Intent.makeRestartActivityTask(launch.component).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
        }
        Runtime.getRuntime().exit(0)
    }
}
