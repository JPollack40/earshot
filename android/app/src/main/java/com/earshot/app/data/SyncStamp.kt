package com.earshot.app.data

/**
 * The sync time (changedAt) given to rows this phone has only just read from a feed.
 *
 * Sync keeps whichever copy changed last. A row nobody has touched here says nothing about listening, so it must
 * never beat what another device stored: a new phone reads every feed at its first sync, and with "now" as their time
 * those empty rows would replace the played marks, positions and queue places of the last 60 days on the server.
 * [UNTOUCHED] is older than any real change and still uploads episodes the server doesn't have yet.
 */
object SyncStamp {
    const val UNTOUCHED = 1L

    /**
     * [share]: the row is uploaded. [subscribing]: the feed is being read for the first time (not a refresh that
     * found a new episode). An episode put in New Episodes was a choice made now, so it keeps the current time.
     */
    fun forNewEpisode(share: Boolean, inInbox: Boolean, subscribing: Boolean, now: Long): Long = when {
        !share -> 0
        subscribing && !inInbox -> UNTOUCHED
        else -> now
    }
}
