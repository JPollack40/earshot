package com.earshot.app.data.feed

import java.net.URI

/**
 * Shows that move to a new feed address (itunes:new-feed-url, or a permanent redirect). The show keeps the
 * address it was followed at, because episode ids and sync are built on it; only where the feed is read
 * changes (Podcast.fetchUrl, redirectUrl). Pure logic, unit-tested.
 */
object FeedMove {
    /** The address [claimed] by a feed read from [readFrom], when it is one worth checking; else null. */
    fun candidate(claimed: String?, readFrom: String, feedUrl: String): String? {
        val url = claimed?.trim().orEmpty()
        val uri = runCatching { URI(url) }.getOrNull() ?: return null
        val scheme = uri.scheme?.lowercase()
        if (uri.host.isNullOrBlank() || (scheme != "https" && scheme != "http")) return null
        if (scheme == "http" && readFrom.startsWith("https:", ignoreCase = true)) return null // never a step down
        // Back to the original address: nothing to follow, and two feeds naming each other can't take turns.
        if (url == readFrom || url == feedUrl) return null
        return url
    }

    /**
     * True when the feed at the new address is the same show with the same episode ids: most of the newest
     * [SAMPLE] episodes are in both. If the new host gave them new ids, every episode would come in again as new.
     */
    fun sameShow(current: List<ParsedEpisode>, moved: List<ParsedEpisode>): Boolean {
        val newest = current.sortedByDescending { it.pubDate }.take(SAMPLE).map { it.guid }
        if (newest.isEmpty()) return false
        val there = moved.map { it.guid }.toSet()
        return newest.count { it in there } * 2 > newest.size
    }

    private const val SAMPLE = 10
}
