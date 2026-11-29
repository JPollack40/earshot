package com.earshot.app.data.links

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** Row 38: reading podcast links (H1, H2) and earshot:// links (H4). */
class PodcastLinksTest {

    // ---- subscribe schemes (H2) ----

    @Test fun feedSchemeWithSlashes() {
        assertEquals(
            PodcastLink.Feed("https://feeds.simplecast.com/l2i9YnTd", "http://feeds.simplecast.com/l2i9YnTd"),
            PodcastLinks.parse("feed://feeds.simplecast.com/l2i9YnTd"),
        )
    }

    @Test fun feedSchemeWrappingHttps() {
        assertEquals(PodcastLink.Feed("https://example.com/rss.xml"), PodcastLinks.parse("feed:https://example.com/rss.xml"))
        assertEquals(PodcastLink.Feed("http://example.com/rss.xml"), PodcastLinks.parse("feed:http://example.com/rss.xml"))
        assertEquals(PodcastLink.Feed("https://example.com/rss.xml"), PodcastLinks.parse("feed://https://example.com/rss.xml"))
    }

    @Test fun pcastAndItpc() {
        assertEquals(PodcastLink.Feed("https://example.com/feed?x=1", "http://example.com/feed?x=1"), PodcastLinks.parse("pcast://example.com/feed?x=1"))
        assertEquals(PodcastLink.Feed("https://example.com/podcast.rss", "http://example.com/podcast.rss"), PodcastLinks.parse("itpc://example.com/podcast.rss"))
        assertEquals(PodcastLink.Feed("https://example.com/a", "http://example.com/a"), PodcastLinks.parse("PCAST:example.com/a"))
        assertEquals(PodcastLink.Feed("https://example.com/a"), PodcastLinks.parse("podcast:https://example.com/a"))
    }

    @Test fun subscribeSchemeWithoutHostIsNotALink() {
        assertNull(PodcastLinks.parse("feed://"))
        assertNull(PodcastLinks.parse("pcast:nothing"))
    }

    // ---- Apple and friends (H1) ----

    @Test fun appleShow() {
        assertEquals(PodcastLink.Apple(1528594034, null, "us"), PodcastLinks.parse("https://podcasts.apple.com/us/podcast/hard-fork/id1528594034"))
        assertEquals(PodcastLink.Apple(1528594034, null, null), PodcastLinks.parse("https://podcasts.apple.com/podcast/id1528594034"))
        assertEquals(PodcastLink.Apple(1528594034, null, "gb"), PodcastLinks.parse("https://podcasts.apple.com/gb/podcast/hard-fork/id1528594034?uo=4"))
    }

    @Test fun appleEpisode() {
        assertEquals(
            PodcastLink.Apple(1528594034, 1000654321987, "us"),
            PodcastLinks.parse("https://podcasts.apple.com/us/podcast/the-ai-week/id1528594034?i=1000654321987"),
        )
        assertEquals(
            PodcastLink.Apple(1528594034, 1000654321987, "de"),
            PodcastLinks.parse("https://podcasts.apple.com/de/podcast/hard-fork/id1528594034?l=en-GB&i=1000654321987"),
        )
        assertEquals(PodcastLink.Apple(123, 456, null), PodcastLinks.parse("https://itunes.apple.com/podcast/x/id123?i=456&mt=2"))
    }

    @Test fun appleShortLinkIsReadAsAPage() {
        assertEquals(PodcastLink.Page("https://apple.co/3abcXYZ", Service.APPLE), PodcastLinks.parse("https://apple.co/3abcXYZ"))
    }

    @Test fun overcastAndCastroWithAppleIds() {
        assertEquals(PodcastLink.Apple(1528594034), PodcastLinks.parse("https://overcast.fm/itunes1528594034/hard-fork"))
        assertEquals(PodcastLink.Page("https://overcast.fm/+AbCdEfG", Service.OVERCAST), PodcastLinks.parse("https://overcast.fm/+AbCdEfG"))
        assertEquals(PodcastLink.Apple(1200361736), PodcastLinks.parse("https://castro.fm/itunes/1200361736"))
        assertEquals(PodcastLink.Page("https://castro.fm/episode/AbCd12", Service.CASTRO), PodcastLinks.parse("https://castro.fm/episode/AbCd12"))
    }

    @Test fun pocketCastsAndSpotifyAreReadAsPages() {
        assertEquals(PodcastLink.Page("https://pca.st/episode/0b5d", Service.POCKET_CASTS), PodcastLinks.parse("https://pca.st/episode/0b5d"))
        assertEquals(PodcastLink.Page("https://pocketcasts.com/podcast/hard-fork/abc", Service.POCKET_CASTS), PodcastLinks.parse("https://pocketcasts.com/podcast/hard-fork/abc"))
        assertEquals(
            PodcastLink.Page("https://open.spotify.com/episode/4rOoJ6Egrf8K2IrywzwOMk?si=abc", Service.SPOTIFY),
            PodcastLinks.parse("https://open.spotify.com/episode/4rOoJ6Egrf8K2IrywzwOMk?si=abc"),
        )
        assertEquals(PodcastLink.Page("https://spotify.link/xyz", Service.SPOTIFY), PodcastLinks.parse("https://spotify.link/xyz"))
        assertEquals(PodcastLink.Page("https://open.spotify.com/show/44fllCS2FTFr2x2kjP9xeT", Service.SPOTIFY), PodcastLinks.parse("spotify:show:44fllCS2FTFr2x2kjP9xeT"))
    }

    @Test fun podcastIndex() {
        assertEquals(PodcastLink.PodcastIndex(920666), PodcastLinks.parse("https://podcastindex.org/podcast/920666"))
        assertEquals(PodcastLink.PodcastIndex(920666, 16795090), PodcastLinks.parse("https://podcastindex.org/podcast/920666?episode=16795090"))
        assertEquals(PodcastLink.Page("https://podcastindex.org/search?q=x", Service.OTHER), PodcastLinks.parse("https://podcastindex.org/search?q=x"))
    }

    @Test fun googlePodcastsCarriesTheFeed() {
        // base64("https://feeds.example.com/show.rss")
        val enc = java.util.Base64.getUrlEncoder().withoutPadding().encodeToString("https://feeds.example.com/show.rss".toByteArray())
        assertEquals(PodcastLink.Feed("https://feeds.example.com/show.rss"), PodcastLinks.parse("https://podcasts.google.com/feed/$enc"))
        assertEquals(PodcastLink.Feed("https://feeds.example.com/show.rss"), PodcastLinks.parse("https://podcasts.google.com/feed/$enc/episode/abc"))
    }

    @Test fun plainAddresses() {
        assertEquals(PodcastLink.Feed("https://feeds.megaphone.fm/hardfork"), PodcastLinks.parse("https://feeds.megaphone.fm/hardfork"))
        assertEquals(PodcastLink.Feed("https://example.com/podcast.xml"), PodcastLinks.parse("https://example.com/podcast.xml"))
        assertEquals(PodcastLink.Page("https://99percentinvisible.org/episode/x/", Service.OTHER), PodcastLinks.parse("https://99percentinvisible.org/episode/x/"))
        assertNull(PodcastLinks.parse("hello there"))
        assertNull(PodcastLinks.parse("mailto:someone@example.com"))
        assertNull(PodcastLinks.parse(""))
    }

    @Test fun whichSharesArePodcastLinks() {
        assertTrue(PodcastLinks.isPodcastLink("https://podcasts.apple.com/us/podcast/hard-fork/id1528594034"))
        assertTrue(PodcastLinks.isPodcastLink("https://open.spotify.com/episode/abc"))
        assertTrue(PodcastLinks.isPodcastLink("https://pca.st/abc"))
        assertTrue(PodcastLinks.isPodcastLink("feed://example.com/rss"))
        assertTrue(PodcastLinks.isPodcastLink("https://feeds.megaphone.fm/hardfork"))
        // a news article still goes to Read aloud
        assertFalse(PodcastLinks.isPodcastLink("https://www.nytimes.com/2026/11/28/technology/ai.html"))
        assertFalse(PodcastLinks.isPodcastLink("not a link"))
    }

    @Test fun firstLinkInSharedText() {
        assertEquals("https://pca.st/abc", PodcastLinks.firstLink("Listen to Hard Fork on Pocket Casts: https://pca.st/abc."))
        assertEquals(
            "https://podcasts.apple.com/us/podcast/x/id1?i=2",
            PodcastLinks.firstLink("“The AI week” https://podcasts.apple.com/us/podcast/x/id1?i=2"),
        )
        assertEquals("feed:https://example.com/rss", PodcastLinks.firstLink("subscribe feed:https://example.com/rss"))
        assertEquals("spotify:episode:abc123", PodcastLinks.firstLink("spotify:episode:abc123"))
        assertEquals("https://example.com/a", PodcastLinks.firstLink("(https://example.com/a)"))
        assertNull(PodcastLinks.firstLink("no links here"))
        assertNull(PodcastLinks.firstLink(null))
    }

    // ---- earshot:// (H4) ----

    @Test fun earshotPlayAndQueue() {
        assertEquals(EarshotLink.Play, PodcastLinks.parseEarshot("earshot://play"))
        assertEquals(EarshotLink.Play, PodcastLinks.parseEarshot("earshot://play/"))
        assertEquals(EarshotLink.Play, PodcastLinks.parseEarshot("EARSHOT://Play"))
        assertEquals(EarshotLink.OpenQueue, PodcastLinks.parseEarshot("earshot://queue"))
        assertEquals(EarshotLink.QueueEpisode("ab12"), PodcastLinks.parseEarshot("earshot://queue?episode=ab12"))
        assertEquals(
            EarshotLink.QueueLink("https://podcasts.apple.com/us/podcast/x/id1?i=2"),
            PodcastLinks.parseEarshot("earshot://queue?url=https://podcasts.apple.com/us/podcast/x/id1?i=2"),
        )
    }

    @Test fun earshotAdd() {
        assertEquals(EarshotLink.Add(null), PodcastLinks.parseEarshot("earshot://add"))
        assertEquals(
            EarshotLink.Add("https://podcasts.apple.com/us/podcast/hard-fork/id1528594034"),
            PodcastLinks.parseEarshot("earshot://add?url=https%3A%2F%2Fpodcasts.apple.com%2Fus%2Fpodcast%2Fhard-fork%2Fid1528594034"),
        )
        // unescaped, with its own ? and &
        assertEquals(
            EarshotLink.Add("https://podcasts.apple.com/de/podcast/x/id1?l=en&i=2"),
            PodcastLinks.parseEarshot("earshot://add?url=https://podcasts.apple.com/de/podcast/x/id1?l=en&i=2"),
        )
        assertEquals(EarshotLink.Add("feed://example.com/rss"), PodcastLinks.parseEarshot("earshot://add?url=feed://example.com/rss"))
    }

    @Test fun earshotEpisode() {
        assertEquals(EarshotLink.Episode("abc123", null), PodcastLinks.parseEarshot("earshot://episode/abc123"))
        assertEquals(EarshotLink.Episode("abc123", 754_000), PodcastLinks.parseEarshot("earshot://episode/abc123?t=754"))
        assertEquals(EarshotLink.Episode("abc123", 754_000), PodcastLinks.parseEarshot("earshot://episode/abc123?t=12:34"))
        assertEquals(EarshotLink.Episode("abc123", 3_723_000), PodcastLinks.parseEarshot("earshot://episode/abc123?t=1h2m3s"))
        assertEquals(EarshotLink.Episode("a b", null), PodcastLinks.parseEarshot("earshot://episode/a%20b?t=oops"))
        assertTrue(PodcastLinks.parseEarshot("earshot://episode/") is EarshotLink.Unknown)
        assertTrue(PodcastLinks.parseEarshot("earshot://launch-rockets") is EarshotLink.Unknown)
    }

    @Test fun times() {
        assertEquals(90_000L, PodcastLinks.parseTime("90"))
        assertEquals(90_500L, PodcastLinks.parseTime("90.5"))
        assertEquals(90_000L, PodcastLinks.parseTime("1:30"))
        assertEquals(3_723_000L, PodcastLinks.parseTime("1:02:03"))
        assertEquals(300_000L, PodcastLinks.parseTime("5m"))
        assertEquals(45_000L, PodcastLinks.parseTime("45s"))
        assertNull(PodcastLinks.parseTime(""))
        assertNull(PodcastLinks.parseTime("-5"))
        assertNull(PodcastLinks.parseTime("soon"))
        assertNull(PodcastLinks.parseTime("h"))
    }
}
