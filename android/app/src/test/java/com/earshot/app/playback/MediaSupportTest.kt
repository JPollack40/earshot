package com.earshot.app.playback

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** Row 26 (A6): HLS playlists and video enclosures are recognised. */
class MediaSupportTest {
    @Test fun ordinaryAudioIsSupported() {
        assertNull(MediaSupport.of("https://traffic.example.com/show/ep1.mp3", "audio/mpeg"))
        assertNull(MediaSupport.of("https://cdn.example.com/a.m4a?updated=1", "audio/x-m4a"))
        assertNull(MediaSupport.of("https://cdn.example.com/stream/12345", null))
        assertNull(MediaSupport.of("https://cdn.example.com/a.mp3", ""))
        assertTrue(MediaSupport.canDownload("https://cdn.example.com/a.mp3", "audio/mpeg"))
        assertTrue(MediaSupport.canPlay("https://cdn.example.com/a.mp3", "audio/mpeg"))
    }

    @Test fun hlsByAddress() {
        assertEquals(MediaSupport.Kind.HLS, MediaSupport.of("https://live.example.com/ep/master.m3u8", null))
        assertEquals(MediaSupport.Kind.HLS, MediaSupport.of("https://live.example.com/ep/MASTER.M3U8?token=abc#t=10", "audio/mpeg"))
    }

    @Test fun hlsByType() {
        assertEquals(MediaSupport.Kind.HLS, MediaSupport.of("https://x.example.com/play/1", "application/x-mpegURL"))
        assertEquals(MediaSupport.Kind.HLS, MediaSupport.of("https://x.example.com/play/1", "application/vnd.apple.mpegurl"))
        assertEquals(MediaSupport.Kind.HLS, MediaSupport.of("https://x.example.com/play/1", "vnd.apple.mpegURL"))
        assertEquals(MediaSupport.Kind.HLS, MediaSupport.of("https://x.example.com/play/1", "audio/x-mpegurl; charset=utf-8"))
        assertFalse(MediaSupport.canPlay("https://x.example.com/play/1", "application/x-mpegURL"))
        assertFalse(MediaSupport.canDownload("https://x.example.com/play/1", "application/x-mpegURL"))
    }

    @Test fun videoByTypeOrExtension() {
        assertEquals(MediaSupport.Kind.VIDEO, MediaSupport.of("https://v.example.com/ep1.mp4", "video/mp4"))
        assertEquals(MediaSupport.Kind.VIDEO, MediaSupport.of("https://v.example.com/ep1.m4v", null))
        assertEquals(MediaSupport.Kind.VIDEO, MediaSupport.of("https://v.example.com/ep1.mov", "video/quicktime"))
        assertEquals(MediaSupport.Kind.VIDEO, MediaSupport.of("https://v.example.com/watch/1", "video/webm"))
        // A video still plays its sound when streamed; only the download is refused.
        assertTrue(MediaSupport.canPlay("https://v.example.com/ep1.mp4", "video/mp4"))
        assertFalse(MediaSupport.canDownload("https://v.example.com/ep1.mp4", "video/mp4"))
    }

    @Test fun mislabelledAudioIsNotVideo() {
        assertNull(MediaSupport.of("https://cdn.example.com/ep1.mp3", "video/mp4"))
        assertNull(MediaSupport.of("https://cdn.example.com/ep1.m4a", "video/mp4"))
    }

    @Test fun extension() {
        assertEquals("mp3", MediaSupport.extension("https://a.example.com/x/y.MP3?z=1"))
        assertEquals("", MediaSupport.extension("https://a.example.com/x/y"))
        assertEquals("", MediaSupport.extension(null))
        assertEquals("m3u8", MediaSupport.extension("https://a.example.com/x.m3u8#frag"))
    }
}
