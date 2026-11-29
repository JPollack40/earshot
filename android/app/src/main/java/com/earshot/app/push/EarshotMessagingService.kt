package com.earshot.app.push

import com.earshot.app.EarshotApp
import com.google.firebase.messaging.FirebaseMessagingService
import com.google.firebase.messaging.RemoteMessage

/** Receives Firebase messages (phase 10). Only does anything once Firebase is set up (see Push). */
class EarshotMessagingService : FirebaseMessagingService() {
    override fun onNewToken(token: String) {
        Push.upload(application as EarshotApp, token)
    }

    override fun onMessageReceived(message: RemoteMessage) {
        when (message.data["type"]) {
            "new_episode" -> Push.onNewEpisode(application as EarshotApp, message.data)
            "owner_alert" -> Push.onOwnerAlert(application as EarshotApp, message.data) // phase 21: credit watch
            // Phase 20 (C5): the web player took playback; PlaybackService checks and pauses.
            "handoff" -> com.earshot.app.data.Handoff.nudges.tryEmit(Unit)
            // Row 33b: a friend sent something, a topic alert matched, a followed person has a new episode.
            "friend_send", "topic_alert", "person_episode" -> Push.onFriendsAlert(application as EarshotApp, message.data)
        }
    }
}
