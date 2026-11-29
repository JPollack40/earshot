package com.earshot.app.playback

import android.app.NotificationManager
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import androidx.core.app.NotificationCompat
import com.earshot.app.EarshotApp
import com.earshot.app.R
import com.earshot.app.ui.MainActivity

/** Row 35 (B5): the quiet notification saying why playback paused (the media volume was at zero). */
object MutedNotice {
    private const val ID = 0x0D52

    fun notify(context: Context, text: String) {
        val open = PendingIntent.getActivity(
            context, ID,
            Intent(context, MainActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TOP),
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
        )
        val n = NotificationCompat.Builder(context, EarshotApp.CHANNEL_PLAYBACK)
            .setSmallIcon(R.drawable.ic_notification)
            .setContentTitle("Paused: the volume is at zero")
            .setContentText(text)
            .setStyle(NotificationCompat.BigTextStyle().bigText(text))
            .setContentIntent(open)
            .setAutoCancel(true)
            .setSilent(true)
            .setTimeoutAfter(60L * 60 * 1000)
            .build()
        runCatching { context.getSystemService(NotificationManager::class.java)?.notify(ID, n) }
    }
}
