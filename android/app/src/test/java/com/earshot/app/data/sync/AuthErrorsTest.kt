package com.earshot.app.data.sync

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/** Row 26 (A10): only a real "session ended" answer signs the phone out. */
class AuthErrorsTest {
    @Test fun deadRefreshTokenEndsSession() {
        assertTrue(AuthErrors.endsSession(400, "refresh_token_not_found", "Invalid Refresh Token: Refresh Token Not Found"))
        assertTrue(AuthErrors.endsSession(400, "refresh_token_already_used", "Invalid Refresh Token: Already Used"))
        assertTrue(AuthErrors.endsSession(403, "session_not_found", "Session from session_id claim in JWT does not exist"))
        assertTrue(AuthErrors.endsSession(401, "session_expired", null))
        assertTrue(AuthErrors.endsSession(400, "user_banned", "User is banned"))
    }

    @Test fun olderServersInvalidGrant() {
        assertTrue(AuthErrors.endsSession(400, "invalid_grant", "Invalid Refresh Token: Refresh Token Not Found"))
        // No code at all, but the message names the refresh token.
        assertTrue(AuthErrors.endsSession(400, null, "Invalid Refresh Token: Refresh Token Not Found"))
    }

    @Test fun rateLimitAndServerErrorsKeepHerSignedIn() {
        assertFalse(AuthErrors.endsSession(429, "over_request_rate_limit", "Request rate limit reached"))
        assertFalse(AuthErrors.endsSession(429, null, "HTTP 429"))
        assertFalse(AuthErrors.endsSession(408, null, "HTTP 408"))
        assertFalse(AuthErrors.endsSession(500, "unexpected_failure", "Internal server error"))
        assertFalse(AuthErrors.endsSession(502, null, "HTTP 502"))
        assertFalse(AuthErrors.endsSession(503, null, "HTTP 503"))
    }

    @Test fun otherClientErrorsKeepHerSignedIn() {
        // A wrong key in a test build, or a request the server couldn't read: not her session.
        assertFalse(AuthErrors.endsSession(401, null, "Invalid API key"))
        assertFalse(AuthErrors.endsSession(400, "validation_failed", "Unsupported grant type"))
        assertFalse(AuthErrors.endsSession(404, null, "HTTP 404"))
        // Even a session-sounding code doesn't count on a status that isn't 400/401/403.
        assertFalse(AuthErrors.endsSession(429, "refresh_token_not_found", "Refresh Token Not Found"))
    }
}
