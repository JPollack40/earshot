package com.earshot.app.data.social

import android.content.Context
import android.util.Log
import androidx.core.content.edit
import com.earshot.app.EarshotApp

/**
 * Row 39 (I7): the quiet "Listened" tick. When you've opted in (Friends and alerts > Send to a friend settings >
 * "Let senders see when I finish"), this phone tells the server which episodes sent to you you've finished, and
 * the sender's Sent list shows a tick. No push, and nothing else about your listening is shared. The opt-in is
 * kept on the server (friend_profiles.tell_finished, 027) and remembered here so the phone only asks when it's on.
 * Episodes finished in the web player reach this phone through sync and are ticked from here too (the web player
 * also ticks them itself).
 */
object FinishedTick {
    private const val KEY_ON = "tell_finished"

    private fun prefs(context: Context) = context.getSharedPreferences("settings", Context.MODE_PRIVATE)

    fun enabled(context: Context): Boolean = prefs(context).getBoolean(KEY_ON, false)

    fun remember(context: Context, on: Boolean) = prefs(context).edit { putBoolean(KEY_ON, on) }

    /** The sends to [me] in [received] that aren't ticked yet and whose episode [played] says she finished. */
    suspend fun toTick(received: List<Share>, me: String, played: suspend (EpisodeRef) -> Boolean): List<String> =
        received.filter { it.recipientId == me && it.finishedAt == 0L }.filter { played(it.episode) }.map { it.id }

    /**
     * Ticks every finished send. Call after an episode finishes and when Friends and alerts loads. Quiet: logs
     * and gives up on any error (no sign-in, offline, 027 not run). Returns how many were ticked.
     */
    suspend fun sweep(app: EarshotApp, received: List<Share>? = null): Int {
        if (!enabled(app) || !app.sync.canSync) return 0
        return try {
            val s = app.sync.supabase
            val me = s.session.value?.userId ?: return 0
            val list = received ?: Friends.received(s)
            val ids = toTick(list, me) { ref -> isPlayed(app, ref) }
            if (ids.isEmpty()) 0 else Friends.markFinished(s, ids).also { Log.i("Earshot", "Listened tick: $it sent episode(s) finished") }
        } catch (e: kotlinx.coroutines.CancellationException) {
            throw e
        } catch (e: Exception) {
            Log.i("Earshot", "Listened tick: didn't update (${e.message})")
            0
        }
    }

    /** Played in this library: by id, then by guid or audio address in the same show. Never loads a feed. */
    private suspend fun isPlayed(app: EarshotApp, ref: EpisodeRef): Boolean {
        val repo = app.repository
        repo.episodes.get(ref.episodeId)?.let { return it.played }
        val p = repo.findPodcast(ref.feedUrl) ?: return false
        val all = repo.episodes.allForPodcast(p.id)
        val e = all.firstOrNull { ref.guid.isNotBlank() && it.guid == ref.guid }
            ?: all.firstOrNull { ref.audioUrl.isNotBlank() && it.audioUrl == ref.audioUrl }
        return e?.played == true
    }
}
