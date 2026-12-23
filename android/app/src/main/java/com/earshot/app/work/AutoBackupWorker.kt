package com.earshot.app.work

import android.content.Context
import androidx.work.CoroutineWorker
import androidx.work.ExistingPeriodicWorkPolicy
import androidx.work.PeriodicWorkRequestBuilder
import androidx.work.WorkManager
import androidx.work.WorkerParameters
import com.earshot.app.EarshotApp
import com.earshot.app.data.AutoBackup
import java.util.concurrent.TimeUnit

/** Phase 22: the weekly backup into the folder picked in Settings ([AutoBackup]). */
class AutoBackupWorker(context: Context, params: WorkerParameters) : CoroutineWorker(context, params) {
    override suspend fun doWork(): Result = when {
        AutoBackup.run(applicationContext as EarshotApp) -> Result.success()
        // Settings says what went wrong; next week tries again in any case.
        runAttemptCount < 2 -> Result.retry()
        else -> Result.failure()
    }

    companion object {
        private const val NAME = "auto-backup"

        /** [restart]: a folder was just picked, so the first backup is made now. */
        fun schedule(context: Context, restart: Boolean) {
            val request = PeriodicWorkRequestBuilder<AutoBackupWorker>(7, TimeUnit.DAYS).build()
            val policy = if (restart) ExistingPeriodicWorkPolicy.CANCEL_AND_REENQUEUE else ExistingPeriodicWorkPolicy.KEEP
            WorkManager.getInstance(context).enqueueUniquePeriodicWork(NAME, policy, request)
        }

        fun cancel(context: Context) {
            WorkManager.getInstance(context).cancelUniqueWork(NAME)
        }
    }
}
