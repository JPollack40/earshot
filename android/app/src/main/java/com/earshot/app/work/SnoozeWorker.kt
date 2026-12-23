package com.earshot.app.work

import android.content.Context
import androidx.work.CoroutineWorker
import androidx.work.ExistingWorkPolicy
import androidx.work.OneTimeWorkRequestBuilder
import androidx.work.WorkManager
import androidx.work.WorkerParameters
import com.earshot.app.EarshotApp
import kotlinx.coroutines.launch
import java.util.concurrent.TimeUnit

/** Puts snoozed episodes back in New Episodes when their time comes, then waits for the next one. */
class SnoozeWorker(context: Context, params: WorkerParameters) : CoroutineWorker(context, params) {
    override suspend fun doWork(): Result {
        val app = applicationContext as EarshotApp
        app.repository.wakeSnoozed() // uploaded by the next sync, which follows any local change
        // Appended, not replaced: replacing would cancel this run.
        schedule(app, ExistingWorkPolicy.APPEND_OR_REPLACE)
        return Result.success()
    }

    companion object {
        private const val NAME = "snooze"

        /** App start: anything that came due while the phone was off, then the next one. */
        fun check(app: EarshotApp) {
            app.appScope.launch {
                app.repository.wakeSnoozed()
                schedule(app)
            }
        }

        /** Sets the timer for the next snooze to end, or clears it when there is none. */
        suspend fun schedule(app: EarshotApp, policy: ExistingWorkPolicy = ExistingWorkPolicy.REPLACE) {
            val work = WorkManager.getInstance(app)
            val next = app.db.episodes().nextSnoozeEnd()
            if (next == null) {
                if (policy == ExistingWorkPolicy.REPLACE) work.cancelUniqueWork(NAME)
                return
            }
            val wait = (next - System.currentTimeMillis()).coerceAtLeast(0)
            work.enqueueUniqueWork(NAME, policy, OneTimeWorkRequestBuilder<SnoozeWorker>().setInitialDelay(wait, TimeUnit.MILLISECONDS).build())
        }
    }
}
