package com.earshot.app.data.links

import org.json.JSONObject
import java.util.Locale

/**
 * Row 38 (H1): pure helpers for Add by link, unit-tested in LinkCluesTest. Reading a podcast app's web
 * page for clues, reading Apple's lookup answer, and finding the linked episode in the feed.
 */
object LinkClues {

    /** What a web page says about the show or episode it is for. */
    data class PageClues(
        /** An RSS or Atom feed the page links to (`<link rel="alternate" type="application/rss+xml">`). */
        val feedUrl: String? = null,
        /** An Apple Podcasts id found on the page (Overcast and many show sites link to Apple). */
        val apple: PodcastLink.Apple? = null,
        /** The episode's (or show's) title: og:title, else <title>, without the app's suffix. */
        val title: String? = null,
        /** The show's name, when the page states it apart from the title (Spotify's description). */
        val showName: String? = null,
    )

    fun readPage(html: String, service: Service): PageClues {
        val head = if (html.length > 400_000) html.substring(0, 400_000) else html
        val feed = linkTags(head).firstOrNull { tag ->
            val type = attr(tag, "type")?.lowercase(Locale.US).orEmpty()
            val rel = attr(tag, "rel")?.lowercase(Locale.US).orEmpty()
            rel.contains("alternate") && (type == "application/rss+xml" || type == "application/atom+xml")
        }?.let { attr(it, "href") }?.let(::unescape)?.takeIf { it.startsWith("http") }

        val appleMatch = Regex("""(?:podcasts|itunes)\.apple\.com/(?:([a-z]{2})/)?[^"'\s<>]*?/id(\d{4,})(?:\?i=(\d+)|[^"'\s<>]*?[?&](?:amp;)?i=(\d+))?""")
            .find(head)
        val apple = appleMatch?.let { m ->
            val id = m.groupValues[2].toLongOrNull() ?: return@let null
            val ep = (m.groupValues[3].ifEmpty { m.groupValues[4] }).toLongOrNull()
            PodcastLink.Apple(id, ep, m.groupValues[1].ifEmpty { null })
        } ?: if (service == Service.OVERCAST) {
            // Overcast's episode pages link to the show as /itunes<id>/<slug>.
            Regex("""(?:overcast\.fm)?/itunes(\d{4,})""").find(head)?.groupValues?.get(1)?.toLongOrNull()?.let { PodcastLink.Apple(it) }
        } else {
            null
        }

        val ogTitle = meta(head, "og:title") ?: meta(head, "twitter:title")
        val title = (ogTitle ?: Regex("""(?is)<title[^>]*>(.*?)</title>""").find(head)?.groupValues?.get(1))
            ?.let(::unescape)?.let { cleanTitle(it, service) }?.takeIf { it.isNotBlank() }

        val description = meta(head, "og:description")?.let(::unescape)
        val showName = when (service) {
            // "Listen to this episode from Hard Fork on Spotify. ..." (format not documented; unverified)
            Service.SPOTIFY -> description?.let { Regex("""(?i)episode from (.+?) on Spotify""").find(it)?.groupValues?.get(1) }
            else -> null
        }?.trim()?.takeIf { it.isNotEmpty() }

        return PageClues(feed, apple, title, showName)
    }

    /** Takes the app's name off a page title ("Episode | Podcast on Spotify" → "Episode"). */
    fun cleanTitle(raw: String, service: Service): String {
        var t = raw.replace(Regex("\\s+"), " ").trim()
        val suffixes = listOf(
            " | Podcast on Spotify", " - Podcast on Spotify", " | Spotify", " - Spotify",
            " - Pocket Casts", " | Pocket Casts", " — Overcast", " - Overcast", " – Overcast",
            " | Castro", " - Castro", " on Apple Podcasts", " - Apple Podcasts", " | Apple Podcasts",
        )
        for (s in suffixes) if (t.endsWith(s, ignoreCase = true)) t = t.dropLast(s.length).trim()
        if (service == Service.SPOTIFY) t = t.removeSuffix(" | Podcast").trim()
        return t
    }

    private fun linkTags(html: String): List<String> = Regex("""(?is)<link\b[^>]*>""").findAll(html).map { it.value }.toList()

    private fun attr(tag: String, name: String): String? =
        Regex("""(?is)\b$name\s*=\s*(?:"([^"]*)"|'([^']*)')""").find(tag)?.let { it.groupValues[1].ifEmpty { it.groupValues[2] } }

    private fun meta(html: String, prop: String): String? {
        for (m in Regex("""(?is)<meta\b[^>]*>""").findAll(html)) {
            val tag = m.value
            val key = attr(tag, "property") ?: attr(tag, "name") ?: continue
            if (key.equals(prop, ignoreCase = true)) return attr(tag, "content")?.takeIf { it.isNotBlank() }
        }
        return null
    }

    /** The few HTML entities that show up in titles. */
    fun unescape(s: String): String = s
        .replace(Regex("&#x([0-9a-fA-F]+);")) { m -> m.groupValues[1].toIntOrNull(16)?.let { String(Character.toChars(it)) } ?: m.value }
        .replace(Regex("&#(\\d+);")) { m -> m.groupValues[1].toIntOrNull()?.let { String(Character.toChars(it)) } ?: m.value }
        .replace("&quot;", "\"").replace("&apos;", "'").replace("&lt;", "<").replace("&gt;", ">")
        .replace("&nbsp;", " ").replace("&amp;", "&")

    /** True if the text looks like an RSS or Atom feed rather than a web page. */
    fun looksLikeFeed(text: String): Boolean {
        val head = text.take(2048).lowercase(Locale.US)
        return head.contains("<rss") || (head.contains("<feed") && head.contains("xmlns")) || head.contains("<rdf:rdf")
    }

    // ---- Apple's lookup (itunes.apple.com/lookup) ----

    data class AppleInfo(
        val feedUrl: String,
        val title: String,
        val episodeGuid: String? = null,
        val episodeTitle: String? = null,
        val episodeAudioUrl: String? = null,
        val episodeDate: String? = null,
    )

    /** Lookup address for a show (and, for an episode, its most recent 200 episodes). */
    fun appleLookupUrl(link: PodcastLink.Apple): String = buildString {
        append("https://itunes.apple.com/lookup?id=").append(link.podcastId)
        if (link.episodeId != null) append("&entity=podcastEpisode&limit=200")
        if (link.country != null) append("&country=").append(link.country)
    }

    /**
     * Reads Apple's lookup answer: the show (wrapperType "track", kind "podcast", with feedUrl) and, when
     * [episodeId] is given, the episode whose trackId matches (wrapperType "podcastEpisode", with
     * episodeGuid, trackName, episodeUrl). Null when Apple doesn't list a feed.
     */
    fun readAppleLookup(json: String, episodeId: Long?): AppleInfo? {
        val results = JSONObject(json).optJSONArray("results") ?: return null
        var feed: String? = null
        var title = ""
        var ep: JSONObject? = null
        for (i in 0 until results.length()) {
            val o = results.optJSONObject(i) ?: continue
            val wrapper = o.optString("wrapperType")
            if (feed == null && o.optString("feedUrl").isNotBlank() && wrapper != "podcastEpisode") {
                feed = o.optString("feedUrl")
                title = o.optString("collectionName").ifBlank { o.optString("trackName") }
            }
            if (episodeId != null && wrapper == "podcastEpisode" && o.optLong("trackId") == episodeId) ep = o
        }
        // An episode row also carries its show's feedUrl, which helps when the show row is missing.
        if (feed == null) ep?.optString("feedUrl")?.takeIf { it.isNotBlank() }?.let { feed = it; title = ep.optString("collectionName") }
        val f = feed ?: return null
        return AppleInfo(
            feedUrl = f,
            title = title,
            episodeGuid = ep?.optString("episodeGuid")?.takeIf { it.isNotBlank() },
            episodeTitle = ep?.optString("trackName")?.takeIf { it.isNotBlank() },
            episodeAudioUrl = ep?.optString("episodeUrl")?.takeIf { it.isNotBlank() },
            episodeDate = ep?.optString("releaseDate")?.takeIf { it.isNotBlank() },
        )
    }

    // ---- finding the episode in the feed ----

    /** What matching needs to know about an episode in the feed. */
    data class Candidate(val id: String, val guid: String, val title: String, val audioUrl: String)

    /** What the link told us about the episode. */
    data class Wanted(val guid: String? = null, val title: String? = null, val audioUrl: String? = null) {
        val isEmpty get() = guid.isNullOrBlank() && title.isNullOrBlank() && audioUrl.isNullOrBlank()
    }

    /**
     * The id of the linked episode: same guid, else same audio file (ignoring the query and tracking
     * prefixes), else the same title (ignoring case, punctuation and quotes), else a title that contains
     * the other (only if exactly one does). Null when nothing matches.
     */
    fun matchEpisode(candidates: List<Candidate>, wanted: Wanted): String? {
        if (wanted.isEmpty) return null
        wanted.guid?.takeIf { it.isNotBlank() }?.let { g ->
            candidates.firstOrNull { it.guid == g }?.let { return it.id }
            candidates.firstOrNull { it.guid.trim().equals(g.trim(), ignoreCase = true) }?.let { return it.id }
        }
        wanted.audioUrl?.takeIf { it.isNotBlank() }?.let { a ->
            val key = audioKey(a)
            candidates.firstOrNull { audioKey(it.audioUrl) == key }?.let { return it.id }
        }
        val t = wanted.title?.let(::titleKey)?.takeIf { it.isNotEmpty() } ?: return null
        candidates.firstOrNull { titleKey(it.title) == t }?.let { return it.id }
        if (t.length >= 8) {
            val partial = candidates.filter { val k = titleKey(it.title); k.isNotEmpty() && (k.contains(t) || t.contains(k)) }
            if (partial.size == 1) return partial.first().id
        }
        return null
    }

    /** Lower case, letters and digits only, single spaces. */
    fun titleKey(s: String): String = s.lowercase(Locale.ROOT)
        .replace('’', '\'').replace('‘', '\'')
        .replace(Regex("[^\\p{L}\\p{N}]+"), " ").trim()

    /** The file part of an audio address: tracking prefixes (podtrac, chartable...) and queries dropped. */
    fun audioKey(url: String): String {
        val noQuery = url.substringBefore('?').substringBefore('#').lowercase(Locale.ROOT)
        val path = noQuery.substringAfter("://")
        // Tracking prefixes put the real address after them: take the last host-looking part.
        val parts = path.split('/')
        var lastHost = 0
        for (i in 0 until parts.size - 1) if (Regex("""^[a-z0-9\-]+(\.[a-z0-9\-]+)+$""").matches(parts[i])) lastHost = i
        return parts.drop(lastHost).joinToString("/")
    }

    /** True when a search result's title is the show we want (for Spotify-style links). */
    fun sameShow(a: String, b: String): Boolean = titleKey(a) == titleKey(b) && titleKey(a).isNotEmpty()
}
