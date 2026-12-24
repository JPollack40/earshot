package com.earshot.app.data.articles

import android.content.Context
import android.util.Log
import androidx.core.content.edit
import com.earshot.app.EarshotApp
import com.earshot.app.data.sync.SupabaseException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.withContext
import org.json.JSONObject
import java.io.File
import java.io.IOException
import java.security.MessageDigest

/**
 * The natural voices for articles: Deepgram Aura-2, through the "speak" server function. Off until one is
 * picked in Settings > Articles, because it spends the shared Deepgram credit. The phone's own voice is the
 * default, and what an article falls back to whenever Deepgram can't read it.
 */
object CloudVoice {
    /** [id] is the name the server function knows; it checks against the same list. */
    data class Voice(val id: String, val name: String, val about: String)

    val VOICES = listOf(
        Voice("athena", "Athena", "American woman, calm and smooth"),
        Voice("hera", "Hera", "American woman, warm and professional"),
        Voice("pandora", "Pandora", "British woman, calm and melodic"),
        Voice("draco", "Draco", "British man, warm and deep"),
        Voice("orion", "Orion", "American man, calm and relaxed"),
        Voice("jupiter", "Jupiter", "American man, deep and expressive"),
    )

    /** Characters per request: Deepgram takes 2,000. */
    const val PIECE_CHARS = 1_900

    /** A longer article than this is read by the phone, so one share can't spend more than about $1.50. */
    const val MAX_CHARS = 50_000

    /** Deepgram's price for Aura-2, read 2026-12-24 (https://deepgram.com/pricing): $0.030 per 1,000 characters. */
    private const val CENTS_PER_1000 = 3.0

    /** A short breath after each paragraph; the pieces come back without one. */
    private const val PAUSE_MS = 350
    const val SAMPLE_RATE = 24_000

    private const val SAMPLE_TEXT = "Here's how I sound reading an article. It was a quiet morning, and the news could wait a little longer."
    private const val OLD_PIECES_MS = 2 * 24 * 60 * 60 * 1000L
    private const val TAG = "Earshot"

    // ---- the choice (this phone) ----

    private fun prefs(context: Context) = context.getSharedPreferences("settings", Context.MODE_PRIVATE)

    /** The picked voice, or null for the phone's own. */
    fun chosen(context: Context): Voice? = byId(prefs(context).getString("article_voice", null))

    fun choose(context: Context, voice: Voice?) = prefs(context).edit { putString("article_voice", voice?.id) }

    fun byId(id: String?): Voice? = VOICES.firstOrNull { it.id == id }

    // ---- cost ----

    fun chars(pieces: List<String>): Int = pieces.sumOf { it.length }

    /** "about 36 cents" for this many characters. */
    fun cost(chars: Int): String {
        val cents = Math.round(chars / 1000.0 * CENTS_PER_1000).toInt()
        return when {
            cents < 1 -> "less than a cent"
            cents == 1 -> "about 1 cent"
            cents < 100 -> "about $cents cents"
            else -> "about $" + String.format(java.util.Locale.US, "%.2f", cents / 100.0)
        }
    }

    // ---- reading ----

    /** Raw samples from the server as [Wav.Pcm], with [pauseMs] of silence after them. */
    fun pcm(samples: ByteArray, pauseMs: Int = PAUSE_MS): Wav.Pcm {
        if (samples.size < 2) throw IOException("The voice sent no sound")
        val whole = samples.size - samples.size % 2
        return Wav.Pcm(1, SAMPLE_RATE, 16, samples.copyOf(whole).copyOf(whole + SAMPLE_RATE * 2 / 1000 * pauseMs))
    }

    /** Worth asking again in a moment: too busy, or a passing server problem. */
    fun passing(status: Int) = status == 429 || status == 502 || status == 504

    private fun dir(context: Context) = File(context.cacheDir, "article-cloud")

    private fun fileFor(context: Context, voice: Voice, text: String): File {
        val hex = MessageDigest.getInstance("SHA-1").digest("${voice.id}\n$text".toByteArray()).joinToString("") { "%02x".format(it) }
        return File(dir(context), "$hex.pcm")
    }

    /**
     * [text] read by [voice]. Each piece is kept until [forget], so an article that's interrupted (no signal, the
     * phone stopped the work) carries on without paying for the same words twice.
     */
    suspend fun speak(app: EarshotApp, voice: Voice, text: String): Wav.Pcm = withContext(Dispatchers.IO) {
        val file = fileFor(app, voice, text)
        if (file.length() > 0) return@withContext pcm(file.readBytes())
        val samples = ask(app, voice, text)
        val pcm = pcm(samples)
        file.parentFile?.mkdirs()
        // Written beside it first: a half-written piece must never be taken for a whole one.
        val part = File(file.path + "." + System.nanoTime())
        part.writeBytes(samples)
        if (!part.renameTo(file)) part.delete()
        pcm
    }

    /** The samples from the server, asked again a little later when it's only busy. */
    private suspend fun ask(app: EarshotApp, voice: Voice, text: String): ByteArray {
        var tries = 0
        while (true) {
            try {
                return app.sync.supabase.functionForFile("speak", JSONObject().put("text", text).put("voice", voice.id), 90_000)
            } catch (e: SupabaseException) {
                if (!passing(e.status) || ++tries >= 3) throw e
                Log.i(TAG, "The article voice is busy (${e.status}), trying again")
                delay(3_000L * tries)
            }
        }
    }

    /** Deletes the kept pieces of an article that's finished, and any left behind by one that never was. */
    fun forget(context: Context, voice: Voice, pieces: List<String>) {
        pieces.forEach { fileFor(context, voice, it).delete() }
        val old = System.currentTimeMillis() - OLD_PIECES_MS
        dir(context).listFiles().orEmpty().filter { it.lastModified() < old }.forEach { it.delete() }
    }

    /** A sentence in [voice] as a WAV file, kept so listening again is free. */
    suspend fun sample(app: EarshotApp, voice: Voice): File = withContext(Dispatchers.IO) {
        val file = File(app.cacheDir, "voice-sample-${voice.id}.wav")
        if (file.length() > 0) return@withContext file
        val pcm = speak(app, voice, SAMPLE_TEXT)
        val part = File(app.cacheDir, "voice-sample-${voice.id}.part")
        part.writeBytes(Wav.header(pcm.channels, pcm.sampleRate, pcm.bitsPerSample, pcm.data.size.toLong()) + pcm.data)
        part.renameTo(file)
        forget(app, voice, listOf(SAMPLE_TEXT))
        file
    }
}
