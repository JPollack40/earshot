package com.earshot.app.work

import android.content.Context
import android.content.pm.ServiceInfo
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.speech.tts.TextToSpeech
import android.speech.tts.UtteranceProgressListener
import android.util.Log
import androidx.core.app.NotificationCompat
import androidx.core.app.NotificationManagerCompat
import androidx.work.Constraints
import androidx.work.CoroutineWorker
import androidx.work.ExistingWorkPolicy
import androidx.work.ForegroundInfo
import androidx.work.NetworkType
import androidx.work.OneTimeWorkRequestBuilder
import androidx.work.WorkManager
import androidx.work.WorkerParameters
import androidx.work.workDataOf
import com.earshot.app.EarshotApp
import com.earshot.app.data.articles.AacEncoder
import com.earshot.app.data.articles.Article
import com.earshot.app.data.articles.ArticleText
import com.earshot.app.data.articles.Articles
import com.earshot.app.data.articles.CloudVoice
import com.earshot.app.data.articles.Wav
import com.earshot.app.data.db.Episode
import com.earshot.app.data.db.Podcast
import com.earshot.app.data.net.Http
import com.earshot.app.data.sync.SupabaseException
import com.earshot.app.data.transcript.Segment
import com.earshot.app.playback.PlaybackService
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeout
import java.io.File
import java.util.Locale
import java.util.concurrent.ConcurrentHashMap
import kotlin.coroutines.resume

/**
 * Phase 23: turns a shared web article into an episode of "Articles", read aloud by the phone's own
 * text-to-speech voice or by the Deepgram one picked in Settings ([CloudVoice]), and adds it to the end of
 * the queue. The page is fetched once; the phone's voice then works offline. The audio is an .m4a file in
 * the app's own storage (filesDir/articles), the transcript is the article's paragraphs, each timed to the audio.
 */
class ArticleWorker(context: Context, params: WorkerParameters) : CoroutineWorker(context, params) {

    override suspend fun doWork(): Result {
        val url = inputData.getString(KEY_URL) ?: return Result.failure()
        val app = applicationContext as EarshotApp
        val id = Articles.episodeId(url)
        runCatching { setForeground(foregroundInfo("Getting the article", url, 0, 0)) }
        return try {
            if (app.db.episodes().get(id) != null) {
                app.repository.queueLast(id) // already made: just queue it again
                app.db.episodes().setInInbox(id, true) // and back in New Episodes
                notifyDone("Already in Articles", "Added to the end of your queue and to New Episodes.")
                return Result.success()
            }
            val html = Http.getText(url)
            val article = ArticleText.extract(html, url)
            if (article.words < MIN_WORDS) {
                notifyDone("Couldn't read that page", "It has too little text (it may need a sign-in or an app).")
                return Result.failure()
            }
            val aboutVoice = make(app, id, url, article)
            notifyDone("Article ready", listOfNotNull("\"${article.title}\" is at the end of your queue and in New Episodes.", aboutVoice).joinToString(" "))
            prune(app)
            shrinkOldOnes(app)
            Result.success()
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            Log.w(TAG, "Article failed for $url", e)
            if (e is java.io.IOException && runAttemptCount < 2) {
                Result.retry()
            } else {
                notifyDone("Couldn't make the article", e.message ?: e.toString())
                Result.failure()
            }
        }
    }

    /** Makes the episode; returns a line about the voice for the notification, or null when there's nothing to say. */
    private suspend fun make(app: EarshotApp, id: String, url: String, article: Article): String? {
        val dir = File(app.filesDir, DIR).apply { mkdirs() }
        val out = File(dir, "$id.wav")
        try {
            val cloud = readByCloud(app, article, out)
            val read = cloud.read ?: readByPhone(app, id, article, out)
            runCatching { setForeground(foregroundInfo("Saving the article", article.title, 0, 0)) }
            val audio = smaller(out)
            val db = app.db
            val podcastId = articlesShow(app)
            db.episodes().insertAll(
                listOf(
                    Episode(
                        id = id,
                        podcastId = podcastId,
                        guid = url,
                        title = article.title,
                        description = "Read aloud from ${article.site}, ${article.words} words${cloud.voice?.let { v -> ", by ${v.name} (Deepgram)" }.orEmpty()}.\n$url",
                        pubDate = System.currentTimeMillis(),
                        audioUrl = Uri.fromFile(audio).toString(),
                        mimeType = mimeOf(audio),
                        durationMs = read.lengthMs,
                        imageUrl = article.imageUrl,
                    ),
                ),
            )
            app.transcripts.save(id, SOURCE, read.segments, timed = true)
            app.repository.queueLast(id)
            app.db.episodes().setInInbox(id, true) // Serena: articles go in the queue AND New Episodes (phone only, never synced)
            cloud.voice?.let { CloudVoice.forget(app, it, cloudPieces(article)) }
            return cloud.note
        } catch (e: Exception) {
            out.delete()
            File(dir, "$id.m4a").delete()
            throw e
        }
    }

    /** What a voice made of the article: the paragraphs with their times, and the whole length. */
    private class Reading(val segments: List<Segment>, val lengthMs: Long)

    /** [read] is null when the phone's voice should read; [note] says why, or what the reading cost. */
    private class CloudReading(val read: Reading?, val voice: CloudVoice.Voice?, val note: String?)

    private fun cloudPieces(article: Article) = ArticleText.pieces(article.paragraphs, CloudVoice.PIECE_CHARS)

    /** Reads [pieces] one after another into [out] with [speak], showing how far it is. */
    private suspend fun read(article: Article, pieces: List<String>, out: File, speak: suspend (Int, String) -> Wav.Pcm): Reading {
        val segments = mutableListOf<Segment>()
        var at = 0L
        Wav.Writer(out).use { w ->
            pieces.forEachIndexed { i, text ->
                runCatching { setForeground(foregroundInfo("Reading the article aloud", article.title, i, pieces.size)) }
                val ms = w.add(speak(i, text))
                segments += Segment(at, at + ms, text)
                at += ms
            }
            w.finish()
        }
        return Reading(segments, at)
    }

    /**
     * Read by the Deepgram voice picked in Settings > Articles. When that can't be done the phone's voice reads
     * the whole article instead (never half and half). No signal is different: the work waits and tries again
     * first, and the pieces already made are kept.
     */
    private suspend fun readByCloud(app: EarshotApp, article: Article, out: File): CloudReading {
        val voice = CloudVoice.chosen(app) ?: return CloudReading(null, null, null)
        val pieces = cloudPieces(article)
        val chars = CloudVoice.chars(pieces)
        if (app.sync.supabase.session.value == null) return CloudReading(null, null, "Read by the phone's voice, because you're signed out.")
        if (chars > CloudVoice.MAX_CHARS) return CloudReading(null, null, "Read by the phone's voice, because it's very long.")
        return try {
            val read = read(article, pieces, out) { _, text -> CloudVoice.speak(app, voice, text) }
            CloudReading(read, voice, "Read by ${voice.name}, ${CloudVoice.cost(chars)} of Deepgram credit.")
        } catch (e: java.io.IOException) {
            if (e !is SupabaseException && runAttemptCount < 2) throw e
            Log.w(TAG, "The article voice failed, using the phone's", e)
            CloudReading(null, null, "Read by the phone's voice, because ${voice.name} couldn't (${e.message ?: "no answer"}).")
        }
    }

    private suspend fun readByPhone(app: EarshotApp, id: String, article: Article, out: File): Reading {
        val parts = File(app.cacheDir, "article-parts/$id").apply { deleteRecursively(); mkdirs() } // its own: two articles can be made at once
        val tts = openVoice(app)
        try {
            val pieces = ArticleText.pieces(article.paragraphs, maxOf(500, minOf(TextToSpeech.getMaxSpeechInputLength() - 100, 3500)))
            return read(article, pieces, out) { i, text ->
                val part = File(parts, "$i.wav")
                speakToFile(tts, text, part)
                Wav.read(part.readBytes()).also { part.delete() }
            }
        } finally {
            tts.shutdown()
            parts.deleteRecursively()
        }
    }

    /** The Articles show (made the first time; this phone only, never refreshed). */
    private suspend fun articlesShow(app: EarshotApp): Long {
        val dao = app.db.podcasts()
        dao.findByFeedUrl(Articles.FEED_URL)?.let { return it.id }
        return dao.insert(
            Podcast(
                feedUrl = Articles.FEED_URL,
                title = Articles.TITLE,
                author = "Read aloud on this phone",
                description = "Web articles you shared to Earshot, read aloud. They stay on this phone.",
                lastRefreshedAt = System.currentTimeMillis(),
                complete = true, // no automatic refreshes
            ),
        )
    }

    /** The .m4a made from [wav], which is then deleted; or [wav] itself when this phone couldn't encode it. */
    private fun smaller(wav: File): File {
        val m4a = File(wav.parentFile, wav.nameWithoutExtension + ".m4a")
        return try {
            AacEncoder.encode(wav, m4a)
            wav.delete()
            m4a
        } catch (e: Exception) {
            Log.w(TAG, "Couldn't make the article's audio smaller, keeping the WAV", e)
            m4a.delete()
            wav
        }
    }

    private fun mimeOf(audio: File) = if (audio.extension == "m4a") "audio/mp4" else "audio/wav"

    /** Articles made before the .m4a step: 130 MB each. One that's playing or queued keeps its file for now: the player may already hold its address. */
    private suspend fun shrinkOldOnes(app: EarshotApp) {
        for (wav in File(app.filesDir, DIR).listFiles { f -> f.extension == "wav" }.orEmpty()) {
            val id = wav.nameWithoutExtension
            val episode = app.db.episodes().get(id) ?: continue
            if (id == PlaybackService.protectedEpisodeId || episode.queuePosition != null) continue
            val m4a = File(wav.parentFile, "$id.m4a")
            try {
                AacEncoder.encode(wav, m4a)
            } catch (e: Exception) {
                Log.w(TAG, "Couldn't make an older article's audio smaller", e)
                m4a.delete()
                continue
            }
            // The database first: the WAV goes only when nothing points at it any more.
            app.db.episodes().setAudio(id, Uri.fromFile(m4a).toString(), mimeOf(m4a))
            wav.delete()
        }
    }

    /** Deletes article audio whose episode has gone (unfollowed, or removed from the library). */
    private suspend fun prune(app: EarshotApp) {
        val dir = File(app.filesDir, DIR)
        for (f in dir.listFiles().orEmpty()) {
            if (app.db.episodes().get(f.nameWithoutExtension) == null) f.delete()
        }
    }

    // ---- the phone's voice ----

    private val pending = ConcurrentHashMap<String, CompletableDeferred<Unit>>()

    private suspend fun openVoice(context: Context): TextToSpeech = withContext(Dispatchers.Main) {
        var engine: TextToSpeech? = null
        val status = withTimeout(20_000) {
            suspendCancellableCoroutine { cont ->
                engine = TextToSpeech(context) { s -> if (cont.isActive) cont.resume(s) }
            }
        }
        val tts = engine!!
        if (status != TextToSpeech.SUCCESS) {
            tts.shutdown()
            throw IllegalStateException("The phone's text-to-speech voice isn't available (Settings > Text-to-speech output)")
        }
        val lang = tts.setLanguage(Locale.getDefault())
        if (lang == TextToSpeech.LANG_MISSING_DATA || lang == TextToSpeech.LANG_NOT_SUPPORTED) tts.setLanguage(Locale.US)
        tts.setOnUtteranceProgressListener(object : UtteranceProgressListener() {
            override fun onStart(utteranceId: String) = Unit
            override fun onDone(utteranceId: String) {
                pending.remove(utteranceId)?.complete(Unit)
            }
            @Deprecated("Deprecated in Java")
            override fun onError(utteranceId: String) {
                pending.remove(utteranceId)?.completeExceptionally(IllegalStateException("The voice couldn't read a part"))
            }
            override fun onError(utteranceId: String, errorCode: Int) {
                pending.remove(utteranceId)?.completeExceptionally(IllegalStateException("The voice couldn't read a part (error $errorCode)"))
            }
        })
        tts
    }

    private suspend fun speakToFile(tts: TextToSpeech, text: String, file: File) {
        val utterance = file.name + System.nanoTime()
        val done = CompletableDeferred<Unit>()
        pending[utterance] = done
        val r = tts.synthesizeToFile(text, Bundle(), file, utterance)
        if (r != TextToSpeech.SUCCESS) {
            pending.remove(utterance)
            throw IllegalStateException("The voice refused a part")
        }
        withTimeout(120_000) { done.await() }
    }

    // ---- notifications ----

    private fun foregroundInfo(title: String, text: String, done: Int, total: Int): ForegroundInfo {
        val n = NotificationCompat.Builder(applicationContext, EarshotApp.CHANNEL_TRANSCRIPTS)
            .setSmallIcon(android.R.drawable.ic_menu_edit)
            .setContentTitle(if (total > 0) "$title (${done + 1} of $total)" else title)
            .setContentText(text)
            .setProgress(total.coerceAtLeast(1), done, total == 0)
            .setOngoing(true)
            .setSilent(true)
            .build()
        return if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            ForegroundInfo(NOTIFICATION_ID, n, ServiceInfo.FOREGROUND_SERVICE_TYPE_DATA_SYNC)
        } else {
            ForegroundInfo(NOTIFICATION_ID, n)
        }
    }

    @android.annotation.SuppressLint("MissingPermission") // checked just below
    private fun notifyDone(title: String, text: String) {
        val nm = NotificationManagerCompat.from(applicationContext)
        if (!nm.areNotificationsEnabled()) return
        val n = NotificationCompat.Builder(applicationContext, EarshotApp.CHANNEL_TRANSCRIPTS)
            .setSmallIcon(android.R.drawable.ic_menu_edit)
            .setContentTitle(title)
            .setContentText(text)
            .setStyle(NotificationCompat.BigTextStyle().bigText(text))
            .setAutoCancel(true)
            .build()
        runCatching { nm.notify(NOTIFICATION_ID + 1, n) }
    }

    companion object {
        private const val TAG = "Earshot"
        private const val KEY_URL = "url"
        private const val DIR = "articles"
        private const val SOURCE = "article"
        private const val MIN_WORDS = 80
        private const val NOTIFICATION_ID = 41_000

        /** Makes (or re-queues) the article at [url]. */
        fun enqueue(context: Context, url: String) {
            val request = OneTimeWorkRequestBuilder<ArticleWorker>()
                .setInputData(workDataOf(KEY_URL to url))
                .setConstraints(Constraints.Builder().setRequiredNetworkType(NetworkType.CONNECTED).build())
                .addTag("article")
                .build()
            WorkManager.getInstance(context).enqueueUniqueWork("article-" + Articles.episodeId(url), ExistingWorkPolicy.KEEP, request)
        }
    }
}
