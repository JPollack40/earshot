package com.earshot.app.playback

import android.content.Context
import android.content.Intent
import android.util.Log
import androidx.annotation.OptIn
import androidx.core.content.edit
import androidx.media3.common.util.UnstableApi
import androidx.media3.session.MediaButtonReceiver

/**
 * Row 26 (A9): earbuds or a Bluetooth car can start Earshot when it is closed.
 *
 * Media3's [MediaButtonReceiver] in the manifest is what lets Android send a play press to a closed
 * Earshot (without it Media3 reports "playback resumption not supported"). It starts the playback
 * service, which then asks `onPlaybackResumption` for the top of the queue at its saved place.
 *
 * [EarshotMediaButtonReceiver] only starts the service when:
 * - Settings > Playback > "Let a car or headset start Earshot when it is closed" is on (the default), and
 * - the queue has something in it, so Earshot never starts with nothing to play.
 * Both are read from preferences, because the receiver must answer at once on the main thread
 * (no database). The app keeps the "queue has something" flag current (see [noteQueue]).
 *
 * The switch gates the receiver, not `onPlaybackResumption`: that callback also serves Earshot's own
 * app and Android Auto when the service is already running, and those should keep working with the
 * switch off. With the switch off a closed Earshot simply ignores the button, as before.
 */
object MediaButtonStart {
    private const val PREFS = "settings"
    private const val KEY_ENABLED = "media_button_start"
    private const val KEY_QUEUE_NONEMPTY = "media_button_queue_nonempty"

    /** The Settings switch; on by default (Serena, 2026-11-28). */
    fun enabled(context: Context): Boolean =
        context.getSharedPreferences(PREFS, Context.MODE_PRIVATE).getBoolean(KEY_ENABLED, true)

    fun setEnabled(context: Context, on: Boolean) {
        context.getSharedPreferences(PREFS, Context.MODE_PRIVATE).edit { putBoolean(KEY_ENABLED, on) }
    }

    /** Called whenever the queue changes: whether there is anything a button press could resume. */
    fun noteQueue(context: Context, nonEmpty: Boolean) {
        val p = context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
        if (p.getBoolean(KEY_QUEUE_NONEMPTY, false) != nonEmpty) p.edit { putBoolean(KEY_QUEUE_NONEMPTY, nonEmpty) }
    }

    /** Whether a button press may start the closed app now. */
    fun mayStart(context: Context): Boolean {
        val p = context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
        return p.getBoolean(KEY_ENABLED, true) && p.getBoolean(KEY_QUEUE_NONEMPTY, false)
    }
}

/** Declared in the manifest for android.intent.action.MEDIA_BUTTON. See [MediaButtonStart]. */
@OptIn(UnstableApi::class)
class EarshotMediaButtonReceiver : MediaButtonReceiver() {
    override fun shouldStartForegroundService(context: Context, intent: Intent): Boolean {
        val ok = MediaButtonStart.mayStart(context)
        if (!ok) {
            val why = if (!MediaButtonStart.enabled(context)) "the setting is off" else "the queue is empty"
            Log.i("Earshot", "Media button ignored while Earshot is closed: $why")
        }
        return ok
    }
}
