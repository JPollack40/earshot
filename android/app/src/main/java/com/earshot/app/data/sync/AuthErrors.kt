package com.earshot.app.data.sync

/**
 * Row 26 (A10): which answers to a sign-in refresh really mean "this session has ended".
 *
 * Only those sign the phone out. A rate limit (429), a server error (5xx), a timeout (408), a network
 * failure, or a 4xx that doesn't name the session or refresh token (for example a wrong API key in a
 * test build) keeps her signed in; the next sync simply tries again.
 *
 * Supabase Auth answers a dead refresh token with 400 and an `error_code` such as
 * `refresh_token_not_found` (newer servers) or `{"error":"invalid_grant","error_description":
 * "Invalid Refresh Token: Refresh Token Not Found"}` (older ones). Pure, so the JVM tests can run it.
 */
object AuthErrors {
    private val SESSION_ENDED_CODES = setOf(
        "invalid_grant",
        "refresh_token_not_found",
        "refresh_token_already_used",
        "session_not_found",
        "session_expired",
        "user_not_found",
        "user_banned",
    )

    /**
     * True when a refresh answered with [status], [errorCode] (Supabase's `error_code`, else `error`)
     * and [message] means the session is gone for good.
     */
    fun endsSession(status: Int, errorCode: String?, message: String?): Boolean {
        if (status != 400 && status != 401 && status != 403) return false
        val code = errorCode?.trim()?.lowercase().orEmpty()
        if (code in SESSION_ENDED_CODES) return true
        val msg = message?.lowercase().orEmpty()
        return "refresh token" in msg || "refresh_token" in msg || "session not found" in msg || "session expired" in msg
    }
}
