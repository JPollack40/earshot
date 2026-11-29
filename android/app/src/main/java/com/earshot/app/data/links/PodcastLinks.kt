package com.earshot.app.data.links

import java.net.URLDecoder
import java.util.Base64
import java.util.Locale

/**
 * Row 38 (H1, H2, H4): what a link points at. Pure Kotlin (no Android), so it is unit-tested
 * (PodcastLinksTest). The network side (lookups, page reads, matching in the feed) is [LinkResolver].
 */

/** A link to a podcast or episode in some app or directory. */
sealed interface PodcastLink {
    /**
     * A feed address: a `pcast:`, `itpc:`, `feed:` or `podcast:` subscribe link, a Google Podcasts
     * link (which carries the feed), or a plain web address that might be a feed. [fallback] is the
     * same address over plain http, tried if [url] (https) fails.
     */
    data class Feed(val url: String, val fallback: String? = null) : PodcastLink

    /** Apple Podcasts (also an Overcast or Castro link that carries the Apple id). */
    data class Apple(val podcastId: Long, val episodeId: Long? = null, val country: String? = null) : PodcastLink

    /** podcastindex.org/podcast/<feed id> (and an episode id, when the link has one). */
    data class PodcastIndex(val feedId: Long, val episodeId: Long? = null) : PodcastLink

    /** A page with no feed or id in its address (Spotify, Pocket Casts, short links): read the page. */
    data class Page(val url: String, val service: Service) : PodcastLink
}

/** Where a [PodcastLink.Page] came from, for the confirm sheet's wording. */
enum class Service(val label: String) {
    SPOTIFY("Spotify"),
    POCKET_CASTS("Pocket Casts"),
    OVERCAST("Overcast"),
    CASTRO("Castro"),
    APPLE("Apple Podcasts"),
    OTHER("web page"),
}

/** An `earshot://` link (H4). */
sealed interface EarshotLink {
    /** `earshot://play`: carry on playing (opens the app, so Android lets audio start). */
    data object Play : EarshotLink

    /** `earshot://queue`: open the Queue tab. */
    data object OpenQueue : EarshotLink

    /** `earshot://queue?url=<link>`: add that episode to the queue (asks first). */
    data class QueueLink(val url: String) : EarshotLink

    /** `earshot://queue?episode=<id>`: add an episode already on the phone to the queue (asks first). */
    data class QueueEpisode(val episodeId: String) : EarshotLink

    /** `earshot://add?url=<link>`: add a show or episode by link (asks first). `earshot://add` alone opens Add. */
    data class Add(val url: String?) : EarshotLink

    /** `earshot://episode/<id>?t=<time>`: play that episode, from [startMs] when given. */
    data class Episode(val episodeId: String, val startMs: Long?) : EarshotLink

    /** An earshot:// link this version doesn't know. */
    data class Unknown(val raw: String) : EarshotLink
}

object PodcastLinks {
    private val SUBSCRIBE_SCHEMES = setOf("pcast", "itpc", "feed", "podcast")

    /** The first link in shared text ("Listen to Hard Fork on Pocket Casts https://pca.st/abc"), or null. */
    fun firstLink(text: String?): String? {
        if (text.isNullOrBlank()) return null
        val m = Regex("""(?i)\b(?:https?|pcast|itpc|feed|podcast|earshot)://[^\s<>"]+|\bspotify:(?:episode|show):[A-Za-z0-9]+|\b(?:pcast|itpc|feed):https?://[^\s<>"]+""")
            .find(text) ?: return null
        return m.value.trimEnd('.', ',', ';', '!', '?', ')', ']', '\'', '"', '>')
    }

    fun isEarshot(raw: String): Boolean = raw.trim().lowercase(Locale.US).startsWith("earshot:")

    /** True for a subscribe-scheme link (`pcast:`, `itpc:`, `feed:`, `podcast:`). */
    fun isSubscribeScheme(raw: String): Boolean = scheme(raw) in SUBSCRIBE_SCHEMES

    /**
     * True when the link is clearly from a podcast app or directory, so a share goes to Add by link
     * rather than to "Read aloud" (phase 23's article reader).
     */
    fun isPodcastLink(raw: String): Boolean {
        val link = parse(raw) ?: return false
        return when (link) {
            is PodcastLink.Feed -> isSubscribeScheme(raw) || host(raw).orEmpty().endsWith("podcasts.google.com") || looksLikeFeedPath(raw)
            is PodcastLink.Page -> link.service != Service.OTHER
            else -> true
        }
    }

    /** What a link points at, or null if it isn't a link at all. */
    fun parse(raw: String): PodcastLink? {
        val s = raw.trim()
        if (s.isEmpty()) return null
        val scheme = scheme(s) ?: return null
        if (scheme in SUBSCRIBE_SCHEMES) return subscribeFeed(s)
        if (scheme == "spotify") {
            // spotify:episode:<id> / spotify:show:<id>
            val parts = s.split(':')
            if (parts.size >= 3) return PodcastLink.Page("https://open.spotify.com/${parts[1]}/${parts[2]}", Service.SPOTIFY)
            return null
        }
        if (scheme != "http" && scheme != "https") return null
        val host = host(s) ?: return null
        val path = path(s)
        val query = query(s)
        return when {
            host == "podcasts.apple.com" || host == "itunes.apple.com" -> {
                val id = Regex("""/id(\d+)""").find(path)?.groupValues?.get(1)?.toLongOrNull()
                if (id == null) {
                    PodcastLink.Page(s, Service.APPLE)
                } else {
                    val country = Regex("""^/([a-z]{2})/""").find(path)?.groupValues?.get(1)
                    PodcastLink.Apple(id, param(query, "i")?.toLongOrNull(), country)
                }
            }
            host == "apple.co" -> PodcastLink.Page(s, Service.APPLE)
            host.endsWith("overcast.fm") -> {
                val id = Regex("""^/itunes(\d+)""").find(path)?.groupValues?.get(1)?.toLongOrNull()
                if (id != null) PodcastLink.Apple(id) else PodcastLink.Page(s, Service.OVERCAST)
            }
            host.endsWith("castro.fm") -> {
                val id = Regex("""^/itunes/(\d+)""").find(path)?.groupValues?.get(1)?.toLongOrNull()
                if (id != null) PodcastLink.Apple(id) else PodcastLink.Page(s, Service.CASTRO)
            }
            host == "pca.st" || host.endsWith("pocketcasts.com") -> {
                // play.pocketcasts.com/podcasts/<uuid> etc. carry Pocket Casts' own ids, not a feed (unverified).
                PodcastLink.Page(s, Service.POCKET_CASTS)
            }
            host.endsWith("spotify.com") || host == "spotify.link" || host == "spoti.fi" ->
                PodcastLink.Page(s, Service.SPOTIFY)
            host.endsWith("podcastindex.org") -> {
                val id = Regex("""^/podcast/(\d+)""").find(path)?.groupValues?.get(1)?.toLongOrNull()
                if (id != null) {
                    PodcastLink.PodcastIndex(id, param(query, "episode")?.toLongOrNull())
                } else {
                    PodcastLink.Page(s, Service.OTHER)
                }
            }
            host == "podcasts.google.com" -> googleFeed(path) ?: PodcastLink.Page(s, Service.OTHER)
            else -> if (looksLikeFeedPath(s)) PodcastLink.Feed(s) else PodcastLink.Page(s, Service.OTHER)
        }
    }

    /** `feed://x`, `feed:https://x`, `pcast://x`, `itpc://x`, `feed:x` → the feed address. */
    private fun subscribeFeed(s: String): PodcastLink.Feed? {
        var rest = s.substring(s.indexOf(':') + 1).trim()
        // feed:https://x and feed://https://x both carry the full address.
        val inner = Regex("""(?i)^/*(https?):/*(.+)$""").find(rest)
        if (inner != null) {
            val proto = inner.groupValues[1].lowercase(Locale.US)
            return PodcastLink.Feed("$proto://${inner.groupValues[2]}")
        }
        rest = rest.trimStart('/')
        if (rest.isBlank() || !rest.substringBefore('/').contains('.')) return null
        // No protocol given: try https first (most hosts), then plain http.
        return PodcastLink.Feed("https://$rest", fallback = "http://$rest")
    }

    /** podcasts.google.com/feed/<base64 of the feed address>[/episode/<base64 guid>] */
    private fun googleFeed(path: String): PodcastLink.Feed? {
        val seg = Regex("""^/feed/([A-Za-z0-9_\-=+/]+?)(?:/episode/.*)?$""").find(path)?.groupValues?.get(1) ?: return null
        val decoded = runCatching {
            val b = seg.replace('-', '+').replace('_', '/').let { it + "=".repeat((4 - it.length % 4) % 4) }
            String(Base64.getDecoder().decode(b), Charsets.UTF_8)
        }.getOrNull() ?: return null
        if (!decoded.startsWith("http://") && !decoded.startsWith("https://")) return null
        return PodcastLink.Feed(decoded)
    }

    private fun looksLikeFeedPath(s: String): Boolean {
        val p = path(s).lowercase(Locale.US)
        return p.endsWith(".rss") || p.endsWith(".xml") || p.endsWith("/rss") || p.endsWith("/feed") ||
            p.endsWith("/feed/") || p.endsWith("/rss/") || p.contains("/feed/podcast") || host(s).orEmpty().startsWith("feeds.")
    }

    // ---- earshot:// ----

    /** Reads an `earshot://` link (see [EarshotLink]). */
    fun parseEarshot(raw: String): EarshotLink {
        val s = raw.trim()
        val afterScheme = s.substringAfter(':').trimStart('/')
        val target = afterScheme.substringBefore('?').substringBefore('#').trimEnd('/')
        val query = if (afterScheme.contains('?')) afterScheme.substringAfter('?') else ""
        val action = target.substringBefore('/').lowercase(Locale.US)
        val rest = target.substringAfter('/', "")
        return when (action) {
            "play", "resume" -> EarshotLink.Play
            "queue" -> {
                val url = urlParam(query)
                val ep = param(query, "episode")
                when {
                    url != null -> EarshotLink.QueueLink(url)
                    !ep.isNullOrBlank() -> EarshotLink.QueueEpisode(ep)
                    else -> EarshotLink.OpenQueue
                }
            }
            "add", "subscribe" -> EarshotLink.Add(urlParam(query))
            "episode" -> {
                val id = decode(rest)
                if (id.isBlank()) EarshotLink.Unknown(s) else EarshotLink.Episode(id, param(query, "t")?.let(::parseTime))
            }
            else -> EarshotLink.Unknown(s)
        }
    }

    /**
     * The `url=` value. It is taken to the end of the link, so an address with its own `?` and `&`
     * (an Apple link's `?i=`) works without escaping; an escaped one (`https%3A%2F%2F`) is decoded.
     */
    fun urlParam(query: String): String? {
        val m = Regex("""(?:^|&)url=(.*)$""").find(query) ?: return null
        val v = m.groupValues[1].trim()
        if (v.isEmpty()) return null
        return if (v.contains("://") && !v.contains("%3A", ignoreCase = true)) v else decode(v)
    }

    /** A start time: "90" (seconds), "1:30", "1:02:03", "1h2m3s", "90s", "5m". Null when it can't be read. */
    fun parseTime(raw: String): Long? {
        val s = raw.trim().lowercase(Locale.US)
        if (s.isEmpty()) return null
        s.toLongOrNull()?.let { return if (it >= 0) it * 1000 else null }
        s.toDoubleOrNull()?.let { return if (it >= 0) (it * 1000).toLong() else null }
        if (Regex("""^\d+(:\d{1,2}){1,2}$""").matches(s)) {
            return s.split(':').fold(0L) { acc, part -> acc * 60 + part.toLong() } * 1000
        }
        val hms = Regex("""^(?:(\d+)h)?(?:(\d+)m)?(?:(\d+)s)?$""").find(s)
        if (hms != null && s.isNotEmpty()) {
            val (h, m, sec) = hms.destructured
            if (h.isEmpty() && m.isEmpty() && sec.isEmpty()) return null
            return ((h.toLongOrNull() ?: 0) * 3600 + (m.toLongOrNull() ?: 0) * 60 + (sec.toLongOrNull() ?: 0)) * 1000
        }
        return null
    }

    // ---- small URL helpers (java.net.URI rejects some real-world links, so these are lenient) ----

    fun scheme(s: String): String? =
        Regex("""^([A-Za-z][A-Za-z0-9+.\-]*):""").find(s.trim())?.groupValues?.get(1)?.lowercase(Locale.US)

    fun host(s: String): String? {
        val m = Regex("""^[A-Za-z][A-Za-z0-9+.\-]*://([^/?#]+)""").find(s.trim()) ?: return null
        return m.groupValues[1].substringAfterLast('@').substringBefore(':').lowercase(Locale.US).removePrefix("www.")
    }

    private fun path(s: String): String {
        val m = Regex("""^[A-Za-z][A-Za-z0-9+.\-]*://[^/?#]+([^?#]*)""").find(s.trim()) ?: return ""
        return m.groupValues[1]
    }

    private fun query(s: String): String = s.substringBefore('#').substringAfter('?', "")

    /** One query parameter's (decoded) value. */
    fun param(query: String, name: String): String? =
        query.split('&').firstOrNull { it.substringBefore('=') == name }?.substringAfter('=', "")?.let(::decode)

    private fun decode(s: String): String = runCatching { URLDecoder.decode(s, "UTF-8") }.getOrDefault(s)
}
