package com.earshot.app.data.links

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** Row 38 (H1): page clues, Apple's lookup and finding the episode in the feed. */
class LinkCluesTest {

    @Test fun spotifyEpisodePage() {
        val html = """
            <html><head>
            <title>The AI Week | Podcast on Spotify</title>
            <meta property="og:title" content="The A.I. Week &amp; More">
            <meta property="og:description" content="Listen to this episode from Hard Fork on Spotify. Kevin and Casey talk.">
            </head><body></body></html>
        """.trimIndent()
        val c = LinkClues.readPage(html, Service.SPOTIFY)
        assertEquals("The A.I. Week & More", c.title)
        assertEquals("Hard Fork", c.showName)
        assertNull(c.feedUrl)
        assertNull(c.apple)
    }

    @Test fun pageTitleWithoutOgTitle() {
        val c = LinkClues.readPage("<html><head><title>Episode 12 - Pocket Casts</title></head></html>", Service.POCKET_CASTS)
        assertEquals("Episode 12", c.title)
    }

    @Test fun rssAlternateLinkEitherAttributeOrder() {
        val a = LinkClues.readPage("""<link rel="alternate" type="application/rss+xml" title="RSS" href="https://feeds.example.com/x.rss">""", Service.OTHER)
        assertEquals("https://feeds.example.com/x.rss", a.feedUrl)
        val b = LinkClues.readPage("""<link href='https://example.com/feed?a=1&amp;b=2' type='application/rss+xml' rel='alternate'>""", Service.OTHER)
        assertEquals("https://example.com/feed?a=1&b=2", b.feedUrl)
        // a stylesheet is not a feed
        assertNull(LinkClues.readPage("""<link rel="stylesheet" href="/a.css">""", Service.OTHER).feedUrl)
    }

    @Test fun appleIdOnAPage() {
        val c = LinkClues.readPage("""<a href="https://podcasts.apple.com/us/podcast/hard-fork/id1528594034?i=1000654321987">Apple</a>""", Service.OTHER)
        assertEquals(PodcastLink.Apple(1528594034, 1000654321987, "us"), c.apple)
        val d = LinkClues.readPage("""<a href="https://podcasts.apple.com/podcast/id1528594034">Apple</a>""", Service.OTHER)
        assertEquals(PodcastLink.Apple(1528594034, null, null), d.apple)
    }

    @Test fun overcastEpisodePageLinksItsShow() {
        val c = LinkClues.readPage(
            """<meta name="og:title" content="The AI Week — Hard Fork — Overcast"><a href="/itunes1528594034/hard-fork">Hard Fork</a>""",
            Service.OVERCAST,
        )
        assertEquals(PodcastLink.Apple(1528594034), c.apple)
    }

    @Test fun feedDetection() {
        assertTrue(LinkClues.looksLikeFeed("<?xml version=\"1.0\"?>\n<rss version=\"2.0\"><channel>"))
        assertTrue(LinkClues.looksLikeFeed("<feed xmlns=\"http://www.w3.org/2005/Atom\">"))
        assertFalse(LinkClues.looksLikeFeed("<!doctype html><html><head>"))
    }

    @Test fun appleLookupForAnEpisode() {
        val json = """
            {"resultCount":3,"results":[
              {"wrapperType":"track","kind":"podcast","collectionId":1528594034,"collectionName":"Hard Fork",
               "feedUrl":"https://feeds.simplecast.com/l2i9YnTd"},
              {"wrapperType":"podcastEpisode","kind":"podcast-episode","trackId":1000000000001,"trackName":"Other one",
               "episodeGuid":"g-1","feedUrl":"https://feeds.simplecast.com/l2i9YnTd"},
              {"wrapperType":"podcastEpisode","kind":"podcast-episode","trackId":1000654321987,"trackName":"The AI Week",
               "episodeGuid":"abc-guid","episodeUrl":"https://dts.podtrac.com/redirect.mp3/x.simplecastaudio.com/ep.mp3",
               "releaseDate":"2026-11-21T10:00:00Z","feedUrl":"https://feeds.simplecast.com/l2i9YnTd"}
            ]}
        """.trimIndent()
        val info = LinkClues.readAppleLookup(json, 1000654321987)!!
        assertEquals("https://feeds.simplecast.com/l2i9YnTd", info.feedUrl)
        assertEquals("Hard Fork", info.title)
        assertEquals("abc-guid", info.episodeGuid)
        assertEquals("The AI Week", info.episodeTitle)

        val show = LinkClues.readAppleLookup(json, null)!!
        assertNull(show.episodeGuid)
        assertNull(LinkClues.readAppleLookup("""{"resultCount":0,"results":[]}""", null))
    }

    @Test fun lookupAddresses() {
        assertEquals("https://itunes.apple.com/lookup?id=1528594034", LinkClues.appleLookupUrl(PodcastLink.Apple(1528594034)))
        assertEquals(
            "https://itunes.apple.com/lookup?id=1528594034&entity=podcastEpisode&limit=200&country=gb",
            LinkClues.appleLookupUrl(PodcastLink.Apple(1528594034, 5, "gb")),
        )
    }

    private val feed = listOf(
        LinkClues.Candidate("e1", "abc-guid", "The AI Week", "https://x.simplecastaudio.com/ep.mp3?aid=rss"),
        LinkClues.Candidate("e2", "def", "Hard Fork Live: Part 2", "https://x.simplecastaudio.com/ep2.mp3"),
        LinkClues.Candidate("e3", "ghi", "Trailer", "https://x.simplecastaudio.com/t.mp3"),
    )

    @Test fun matchByGuidFirst() {
        assertEquals("e1", LinkClues.matchEpisode(feed, LinkClues.Wanted(guid = "abc-guid", title = "Trailer")))
    }

    @Test fun matchByAudioIgnoringTrackingPrefix() {
        assertEquals("e1", LinkClues.matchEpisode(feed, LinkClues.Wanted(audioUrl = "https://dts.podtrac.com/redirect.mp3/x.simplecastaudio.com/ep.mp3")))
    }

    @Test fun matchByTitle() {
        assertEquals("e2", LinkClues.matchEpisode(feed, LinkClues.Wanted(title = "Hard Fork LIVE — Part 2")))
        assertEquals("e1", LinkClues.matchEpisode(feed, LinkClues.Wanted(guid = "missing", title = "the ai week")))
        // a title that contains the feed's title, when only one does
        assertEquals("e2", LinkClues.matchEpisode(feed, LinkClues.Wanted(title = "Hard Fork Live: Part 2 (rebroadcast)")))
        assertNull(LinkClues.matchEpisode(feed, LinkClues.Wanted(title = "Something else")))
        assertNull(LinkClues.matchEpisode(feed, LinkClues.Wanted()))
    }

    @Test fun showNames() {
        assertTrue(LinkClues.sameShow("Hard Fork", "hard fork"))
        assertTrue(LinkClues.sameShow("99% Invisible", "99 Invisible"))
        assertFalse(LinkClues.sameShow("Hard Fork", "Hard Fork Live"))
    }

    @Test fun cleansTitles() {
        assertEquals("Ep 1", LinkClues.cleanTitle("Ep 1 | Podcast on Spotify", Service.SPOTIFY))
        assertEquals("Hard Fork", LinkClues.cleanTitle("Hard Fork on Apple Podcasts", Service.APPLE))
        assertEquals("It's here", LinkClues.unescape("It&#39;s here"))
        assertEquals("It’s here", LinkClues.unescape("It&#x2019;s here"))
    }
}
