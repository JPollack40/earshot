package com.earshot.app.ui

import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import com.earshot.app.EarshotApp
import com.earshot.app.data.db.EpisodeWithPodcast
import com.earshot.app.data.social.Alerts
import com.earshot.app.data.social.EpisodeRef
import com.earshot.app.data.social.FollowedPerson
import com.earshot.app.data.social.Friend
import com.earshot.app.data.social.FriendProfile
import com.earshot.app.data.social.Friends
import com.earshot.app.data.social.PersonEpisode
import com.earshot.app.data.social.Share
import com.earshot.app.data.social.TopicAlert
import com.earshot.app.data.social.TopicHit
import com.earshot.app.data.sync.SupabaseException
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.launch

/** What to do with an episode someone sent, or one of a followed person's. */
enum class TakeAction { PLAY, NEXT, LAST }

/**
 * Row 33b: the "Friends and alerts" page on the phone (held by [AppViewModel]): Sent to you, Sent, topic
 * alerts and people you follow. Everything is online (023 and 024 on the server).
 */
class ForYouModel(private val app: EarshotApp, private val scope: CoroutineScope, private val say: (String) -> Unit) {
    private val s get() = app.sync.supabase

    var profile by mutableStateOf<FriendProfile?>(null)
        private set
    var friends by mutableStateOf<List<Friend>>(emptyList())
        private set
    var received by mutableStateOf<List<Share>>(emptyList())
        private set
    var sent by mutableStateOf<List<Share>>(emptyList())
        private set
    var alerts by mutableStateOf<List<TopicAlert>>(emptyList())
        private set
    var hits by mutableStateOf<List<TopicHit>>(emptyList())
        private set
    /** Episode titles for the hits (from this phone's library). */
    var hitTitles by mutableStateOf<Map<String, String>>(emptyMap())
        private set
    var people by mutableStateOf<List<FollowedPerson>>(emptyList())
        private set
    var personEpisodes by mutableStateOf<List<PersonEpisode>>(emptyList())
        private set
    var loading by mutableStateOf(false)
        private set
    var loadError by mutableStateOf<String?>(null)
        private set
    /** A link opened from outside (another app or a notification), shown as a card until dismissed. */
    var openedLink by mutableStateOf<Share?>(null)
    private var loadedAt = 0L

    /** New things: unopened sends, unseen topic matches, episodes of followed people. For the New Episodes row. */
    val newCount: Int get() = received.count { it.openedAt == 0L } + hits.count { !it.seen } + personEpisodes.size

    fun load(force: Boolean = false) {
        if (loading || !app.sync.canSync) return
        if (!force && System.currentTimeMillis() - loadedAt < 60_000) return
        scope.launch {
            loading = true
            loadError = null
            try {
                profile = Friends.profile(s).also { com.earshot.app.data.social.FinishedTick.remember(app, it.tellFinished) }
                received = Friends.received(s)
                // Row 39 (I7): tick the sends already finished here (only when opted in).
                com.earshot.app.data.social.FinishedTick.sweep(app, received)
                sent = Friends.sent(s)
                friends = runCatching { Friends.friends(s) }.getOrDefault(emptyList())
                alerts = Alerts.alerts(s)
                hits = Alerts.hits(s)
                hitTitles = hits.map { it.episodeId }.distinct()
                    .mapNotNull { id -> app.repository.episodes.getWithPodcast(id)?.let { id to "${it.episode.title} · ${it.podcastTitle}" } }.toMap()
                people = Alerts.people(s)
                personEpisodes = Alerts.personEpisodes(s)
                loadedAt = System.currentTimeMillis()
            } catch (e: CancellationException) {
                throw e
            } catch (e: SupabaseException) {
                loadError = if (e.status == 404) "Not set up on the server yet: run 023_friends_sends.sql and 024_alerts_people.sql" else (e.message ?: "Didn't load")
            } catch (e: Exception) {
                loadError = e.message ?: "Didn't load"
            } finally {
                loading = false
            }
        }
    }

    private fun act(done: String? = null, reload: Boolean = true, block: suspend () -> Unit) {
        if (!app.sync.canSync) {
            say("Sign in first (Settings > Sync)")
            return
        }
        scope.launch {
            try {
                block()
                done?.let(say)
                if (reload) load(force = true)
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                say(e.message ?: "That didn't work")
            }
        }
    }

    fun saveProfile(name: String, on: Boolean) = act(if (on) "Friends can send you episodes" else "Saved") {
        Friends.saveProfile(s, FriendProfile(name, on))
    }

    /** Row 39 (I7): let senders see a tick when you finish what they sent. */
    fun setTellFinished(on: Boolean) = act(if (on) "Senders will see a tick when you finish" else "Senders won't see when you finish") {
        try {
            Friends.saveTellFinished(s, on)
        } catch (e: SupabaseException) {
            throw IllegalStateException(if (e.status == 400 || e.status == 404) "Not set up on the server yet: run 027_listened_tick.sql" else e.message ?: "Didn't save")
        }
        com.earshot.app.data.social.FinishedTick.remember(app, on)
        if (on) com.earshot.app.data.social.FinishedTick.sweep(app)
    }

    /** Sends [item] from [startMs] (to [endMs]) to [to]; with [to] null makes a link and hands it to [onLink]. */
    fun send(item: EpisodeWithPodcast, to: Friend?, startMs: Long, endMs: Long?, note: String, onLink: (String) -> Unit = {}) =
        act(to?.let { "Sent to ${it.name}" }) {
            val feedUrl = app.repository.podcasts.get(item.episode.podcastId)?.feedUrl ?: throw IllegalStateException("That episode's show isn't on this phone")
            val share = Friends.send(s, to?.id, Friends.ref(item, feedUrl), startMs, endMs, note)
            if (to == null) onLink(Friends.link(share.id))
        }

    /** Loads [ref] into the library (as a preview when its show isn't followed), then plays or queues it. */
    private suspend fun take(ref: EpisodeRef, startMs: Long, action: TakeAction) {
        val item = Friends.ensureEpisode(app, ref) ?: throw IllegalStateException("That episode isn't in its feed any more")
        when (action) {
            TakeAction.PLAY -> app.player.playAt(item, startMs)
            TakeAction.NEXT -> app.repository.queueNext(item.episode.id)
            TakeAction.LAST -> app.repository.queueLast(item.episode.id)
        }
    }

    fun takeShare(share: Share, action: TakeAction) = act(
        when (action) {
            TakeAction.PLAY -> null
            TakeAction.NEXT -> "Plays next"
            TakeAction.LAST -> "Added to the end of your queue"
        },
    ) {
        // Queued episodes start at the moment too: the position is set before it plays.
        take(share.episode, share.startMs, action)
        if (action != TakeAction.PLAY && share.startMs > 0) {
            val e = Friends.ensureEpisode(app, share.episode)?.episode
            // Only when you haven't started it yourself.
            if (e != null && e.positionMs == 0L && !e.played) app.repository.episodes.restorePosition(e.id, share.startMs)
        }
        if (share.recipientId != null && share.recipientId == app.sync.supabase.session.value?.userId && share.openedAt == 0L) {
            Friends.mark(s, share.id, opened = true)
        }
    }

    fun hideShare(share: Share) = act("Hidden") { Friends.mark(s, share.id, hidden = true) }

    /** A link opened in Earshot (?share=<id>): shows it as a card. */
    fun openLink(id: String) {
        if (!app.sync.canSync) {
            say("Earshot links open only when you're signed in (Settings > Sync)")
            return
        }
        scope.launch {
            try {
                val share = Friends.open(s, id)
                if (share == null) say("That link isn't there, or isn't for you")
                openedLink = share
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                say(e.message ?: "The link didn't open")
            }
        }
    }

    fun addAlert(query: String) = act("Saved. New transcripts that mention it will alert you") { Alerts.addAlert(s, query) }
    fun deleteAlert(a: TopicAlert) = act("Deleted") { Alerts.deleteAlert(s, a.id) }
    fun setAlertPush(a: TopicAlert, push: Boolean) = act { Alerts.setAlertPush(s, a, push) }

    /** Plays a topic match at its moment (the episode is in your library: it's your transcript). */
    fun playHit(hit: TopicHit) = act(reload = false) {
        val item = app.repository.episodes.getWithPodcast(hit.episodeId) ?: throw IllegalStateException("That episode isn't in your library any more")
        app.player.playAt(item, hit.startMs)
        if (!hit.seen) {
            Alerts.markHitsSeen(s, listOf(hit.id))
            hits = hits.map { if (it.id == hit.id) it.copy(seen = true) else it }
        }
    }

    fun markAllHitsSeen() = act { Alerts.markHitsSeen(s, hits.filter { !it.seen }.map { it.id }) }
    fun deleteHit(hit: TopicHit) = act { Alerts.deleteHit(s, hit.id) }

    fun follow(name: String) = act("Following $name. Their new episodes on other shows show up here") { Alerts.follow(s, name) }
    fun unfollow(p: FollowedPerson) = act("Unfollowed ${p.name}") { Alerts.unfollow(s, p.key) }
    fun setPersonPush(p: FollowedPerson, push: Boolean) = act { Alerts.follow(s, p.name, push) }

    fun takePersonEpisode(pe: PersonEpisode, action: TakeAction) = act(if (action == TakeAction.PLAY) null else "Queued") {
        take(pe.episode, 0, action)
        Alerts.dismissPersonEpisode(s, pe.episode.episodeId)
    }

    fun dismissPersonEpisode(pe: PersonEpisode) = act { Alerts.dismissPersonEpisode(s, pe.episode.episodeId) }
}
