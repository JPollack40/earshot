package com.earshot.app.playback

import androidx.media3.common.PlaybackException
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/** Row 26 (A4): playback errors are sorted, retried when it can help, and explained. */
class PlaybackErrorsTest {
    private fun kind(code: Int, status: Int? = null, unsupported: Boolean = false, online: Boolean = true) =
        PlaybackErrors.classify(code, status, unsupported, online)

    @Test fun networkErrors() {
        assertEquals(PlaybackErrors.Kind.NETWORK, kind(PlaybackException.ERROR_CODE_IO_NETWORK_CONNECTION_FAILED))
        assertEquals(PlaybackErrors.Kind.NETWORK, kind(PlaybackException.ERROR_CODE_IO_NETWORK_CONNECTION_TIMEOUT))
        assertEquals(PlaybackErrors.Kind.NETWORK, kind(PlaybackException.ERROR_CODE_TIMEOUT))
        assertEquals(PlaybackErrors.Kind.NETWORK, kind(PlaybackException.ERROR_CODE_IO_UNSPECIFIED))
    }

    @Test fun httpStatuses() {
        val bad = PlaybackException.ERROR_CODE_IO_BAD_HTTP_STATUS
        assertEquals(PlaybackErrors.Kind.SERVER, kind(bad, 503))
        assertEquals(PlaybackErrors.Kind.SERVER, kind(bad, 500))
        assertEquals(PlaybackErrors.Kind.SERVER, kind(bad, 429))
        assertEquals(PlaybackErrors.Kind.SERVER, kind(bad, 408))
        assertEquals(PlaybackErrors.Kind.GONE, kind(bad, 404))
        assertEquals(PlaybackErrors.Kind.GONE, kind(bad, 410))
        assertEquals(PlaybackErrors.Kind.REFUSED, kind(bad, 403))
        assertEquals(PlaybackErrors.Kind.REFUSED, kind(bad, 401))
        assertEquals(PlaybackErrors.Kind.REFUSED, kind(bad, 451))
    }

    @Test fun localAndFormat() {
        assertEquals(PlaybackErrors.Kind.LOCAL_FILE, kind(PlaybackException.ERROR_CODE_IO_FILE_NOT_FOUND))
        assertEquals(PlaybackErrors.Kind.FORMAT, kind(PlaybackException.ERROR_CODE_PARSING_CONTAINER_UNSUPPORTED))
        assertEquals(PlaybackErrors.Kind.FORMAT, kind(PlaybackException.ERROR_CODE_DECODING_FAILED))
    }

    @Test fun hlsFlagWins() {
        // An HLS playlist handed over as plain audio fails as a parsing error: it's "not supported".
        assertEquals(PlaybackErrors.Kind.UNSUPPORTED, kind(PlaybackException.ERROR_CODE_PARSING_CONTAINER_UNSUPPORTED, unsupported = true))
        assertFalse(PlaybackErrors.shouldRetry(PlaybackErrors.Kind.UNSUPPORTED, 0))
        assertTrue(PlaybackErrors.message(PlaybackErrors.Kind.UNSUPPORTED).contains("doesn't support"))
    }

    @Test fun offlineMakesVagueErrorsNetwork() {
        assertEquals(PlaybackErrors.Kind.NETWORK, kind(PlaybackException.ERROR_CODE_UNSPECIFIED, online = false))
        assertEquals(PlaybackErrors.Kind.OTHER, kind(PlaybackException.ERROR_CODE_UNSPECIFIED, online = true))
        // A clear answer stays what it is.
        assertEquals(PlaybackErrors.Kind.GONE, kind(PlaybackException.ERROR_CODE_IO_BAD_HTTP_STATUS, 404, online = false))
    }

    @Test fun retriesOnlyNetworkAndServerTwice() {
        assertTrue(PlaybackErrors.shouldRetry(PlaybackErrors.Kind.NETWORK, 0))
        assertTrue(PlaybackErrors.shouldRetry(PlaybackErrors.Kind.NETWORK, 1))
        assertFalse(PlaybackErrors.shouldRetry(PlaybackErrors.Kind.NETWORK, 2))
        assertTrue(PlaybackErrors.shouldRetry(PlaybackErrors.Kind.SERVER, 1))
        assertFalse(PlaybackErrors.shouldRetry(PlaybackErrors.Kind.GONE, 0))
        assertFalse(PlaybackErrors.shouldRetry(PlaybackErrors.Kind.FORMAT, 0))
        assertFalse(PlaybackErrors.shouldRetry(PlaybackErrors.Kind.OTHER, 0))
        assertEquals(3_000L, PlaybackErrors.retryDelayMs(0))
        assertEquals(8_000L, PlaybackErrors.retryDelayMs(1))
    }

    @Test fun everyKindHasANextStep() {
        for (k in PlaybackErrors.Kind.entries) {
            val m = PlaybackErrors.message(k)
            assertTrue(k.name, m.isNotBlank() && m.length < 140)
        }
    }
}
