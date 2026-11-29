package com.earshot.app.work

import android.content.Context
import android.util.Log
import androidx.work.BackoffPolicy
import androidx.work.CoroutineWorker
import androidx.work.ExistingWorkPolicy
import androidx.work.OneTimeWorkRequestBuilder
import androidx.work.WorkManager
import androidx.work.WorkerParameters
import com.earshot.app.EarshotApp
import com.earshot.app.data.notes.NotesFolder
import kotlinx.coroutines.CancellationException
import java.util.concurrent.TimeUnit

/**
 * Row 38 (H6): rewrites the notes folder's Markdown files for episodes whose bookmarks changed (see
 * [NotesFolder]). No network needed. A folder that can't be reached is not retried: Settings asks her
 * to pick it again.
 */
class NotesFolderWorker(context: Context, params: WorkerParameters) : CoroutineWorker(context, params) {

    override suspend fun doWork(): Result {
        val app = applicationContext as EarshotApp
        return try {
            NotesFolder.sync(app)
            Result.success()
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            Log.w("Earshot", "Notes folder update failed (attempt ${runAttemptCount + 1})", e)
            if (runAttemptCount < MAX_RETRIES) Result.retry() else Result.success()
        }
    }

    companion object {
        private const val NAME = "notes-folder"
        private const val MAX_RETRIES = 3

        fun enqueue(context: Context) {
            val request = OneTimeWorkRequestBuilder<NotesFolderWorker>()
                .setBackoffCriteria(BackoffPolicy.EXPONENTIAL, 1, TimeUnit.MINUTES)
                .addTag(NAME)
                .build()
            // A run already going may have read the bookmarks before this change: queue one more after it.
            WorkManager.getInstance(context).enqueueUniqueWork(NAME, ExistingWorkPolicy.APPEND_OR_REPLACE, request)
        }
    }
}
