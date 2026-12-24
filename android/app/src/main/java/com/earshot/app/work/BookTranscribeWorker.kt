package com.earshot.app.work

import android.content.Context
import android.content.pm.ServiceInfo
import android.os.Build
import android.util.Log
import androidx.core.app.NotificationCompat
import androidx.work.BackoffPolicy
import androidx.work.Constraints
import androidx.work.CoroutineWorker
import androidx.work.ExistingWorkPolicy
import androidx.work.ForegroundInfo
import androidx.work.NetworkType
import androidx.work.OneTimeWorkRequestBuilder
import androidx.work.WorkManager
import androidx.work.WorkerParameters
import com.earshot.app.EarshotApp
import com.earshot.app.data.Settings
import com.earshot.app.data.books.BookTexts
import kotlinx.coroutines.CancellationException
import java.util.concurrent.TimeUnit

/**
 * Audiobooks B4: transcribes the chapters she picked, one after the other ([BookTexts.wanted]), as a foreground
 * job with a progress notification. It sends the book's sound from this phone, so it keeps to Wi-Fi when
 * downloads do. Stopped or interrupted, it carries on where it was.
 */
class BookTranscribeWorker(context: Context, params: WorkerParameters) : CoroutineWorker(context, params) {

    override suspend fun doWork(): Result {
        val app = applicationContext as EarshotApp
        if (app.bookTexts.wanted.value.isEmpty()) return Result.success()
        return try {
            app.bookTexts.run { w, left ->
                app.bookTexts.setProblem(null)
                runCatching { setForeground(foregroundInfo(w.chapter.title, left)) }
            }
            // The chapters' bookmarks can have their words and titles now.
            BookmarkTitleWorker.enqueue(app)
            Result.success()
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            Log.w("Earshot", "Transcribing chapters stopped (attempt ${runAttemptCount + 1})", e)
            val message = e.message ?: e.toString()
            if (BookTexts.isBusy(e) && runAttemptCount < MAX_RETRIES) {
                app.bookTexts.setProblem("$message (trying again shortly)")
                Result.retry()
            } else {
                // Whatever is left would fail the same way. She can pick the chapters again; what's done is kept.
                app.bookTexts.wanted.value.map { it.podcastId }.distinct().forEach(app.bookTexts::cancel)
                app.bookTexts.setProblem(message)
                Result.failure()
            }
        }
    }

    private fun foregroundInfo(title: String, left: Int): ForegroundInfo {
        val notification = NotificationCompat.Builder(applicationContext, EarshotApp.CHANNEL_TRANSCRIPTS)
            .setSmallIcon(android.R.drawable.ic_menu_edit)
            .setContentTitle(if (left > 1) "Transcribing chapters ($left to go)" else "Transcribing a chapter")
            .setContentText(title)
            .setProgress(0, 0, true)
            .setOngoing(true)
            .setSilent(true)
            .build()
        return if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            ForegroundInfo(NOTIFICATION, notification, ServiceInfo.FOREGROUND_SERVICE_TYPE_DATA_SYNC)
        } else {
            ForegroundInfo(NOTIFICATION, notification)
        }
    }

    companion object {
        private const val NAME = "book-transcripts"
        /** Few, because a piece lost on the way back may have been paid for already. */
        private const val MAX_RETRIES = 2
        private const val NOTIFICATION = 39_000

        fun enqueue(context: Context) {
            val network = if (Settings.downloadWifiOnly(context)) NetworkType.UNMETERED else NetworkType.CONNECTED
            val request = OneTimeWorkRequestBuilder<BookTranscribeWorker>()
                .setConstraints(Constraints.Builder().setRequiredNetworkType(network).build())
                .setBackoffCriteria(BackoffPolicy.EXPONENTIAL, 60, TimeUnit.SECONDS)
                .addTag("transcribe")
                .build()
            // A run about to finish may have looked at the list before this chapter joined it: one more after it.
            WorkManager.getInstance(context).enqueueUniqueWork(NAME, ExistingWorkPolicy.APPEND_OR_REPLACE, request)
        }
    }
}
