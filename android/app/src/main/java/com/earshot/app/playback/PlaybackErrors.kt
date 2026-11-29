package com.earshot.app.playback

import androidx.media3.common.PlaybackException

/**
 * Row 26 (A4, first step): what a playback error means for the listener, whether it is worth an
 * automatic retry, and the one calm sentence (with the next step) shown on the phone and in the car.
 *
 * Pure apart from Media3's error-code constants (plain ints), so the JVM tests can run it.
 */
object PlaybackErrors {
    enum class Kind {
        /** No connection, a timeout, or the connection dropped mid-stream. Retried. */
        NETWORK,
        /** The podcast's server answered 5xx, 408 or 429. Retried. */
        SERVER,
        /** 404 / 410: the file is no longer at its address. */
        GONE,
        /** 401 / 403 / plain http refused: the server won't hand it over. */
        REFUSED,
        /** The downloaded file is missing or unreadable. */
        LOCAL_FILE,
        /** The file is damaged or in a format the phone can't decode. */
        FORMAT,
        /** An HLS playlist (see [MediaSupport]). */
        UNSUPPORTED,
        /** Anything else. */
        OTHER,
    }

    /** Automatic retries before the message is shown. */
    const val MAX_RETRIES = 2

    /** Wait before retry number [attempt] (0-based): 3 s, then 8 s. */
    fun retryDelayMs(attempt: Int): Long = if (attempt <= 0) 3_000L else 8_000L

    /**
     * [errorCode] is the PlaybackException's code, [httpStatus] the server's answer when it was an HTTP
     * error (else null), [unsupported] true when the loaded episode is an HLS playlist, [online] whether
     * the phone has a network at all.
     */
    fun classify(errorCode: Int, httpStatus: Int?, unsupported: Boolean, online: Boolean = true): Kind {
        if (unsupported) return Kind.UNSUPPORTED
        return when (errorCode) {
            PlaybackException.ERROR_CODE_IO_NETWORK_CONNECTION_FAILED,
            PlaybackException.ERROR_CODE_IO_NETWORK_CONNECTION_TIMEOUT,
            PlaybackException.ERROR_CODE_TIMEOUT,
            PlaybackException.ERROR_CODE_IO_UNSPECIFIED,
            -> Kind.NETWORK

            PlaybackException.ERROR_CODE_IO_BAD_HTTP_STATUS -> when (httpStatus) {
                404, 410 -> Kind.GONE
                401, 403 -> Kind.REFUSED
                408, 429 -> Kind.SERVER
                null -> Kind.SERVER
                else -> if (httpStatus >= 500) Kind.SERVER else Kind.REFUSED
            }

            PlaybackException.ERROR_CODE_IO_CLEARTEXT_NOT_PERMITTED -> Kind.REFUSED

            PlaybackException.ERROR_CODE_IO_FILE_NOT_FOUND,
            PlaybackException.ERROR_CODE_IO_NO_PERMISSION,
            -> Kind.LOCAL_FILE

            PlaybackException.ERROR_CODE_IO_INVALID_HTTP_CONTENT_TYPE,
            PlaybackException.ERROR_CODE_PARSING_CONTAINER_MALFORMED,
            PlaybackException.ERROR_CODE_PARSING_MANIFEST_MALFORMED,
            PlaybackException.ERROR_CODE_PARSING_CONTAINER_UNSUPPORTED,
            PlaybackException.ERROR_CODE_PARSING_MANIFEST_UNSUPPORTED,
            PlaybackException.ERROR_CODE_DECODER_INIT_FAILED,
            PlaybackException.ERROR_CODE_DECODER_QUERY_FAILED,
            PlaybackException.ERROR_CODE_DECODING_FAILED,
            PlaybackException.ERROR_CODE_DECODING_FORMAT_EXCEEDS_CAPABILITIES,
            PlaybackException.ERROR_CODE_DECODING_FORMAT_UNSUPPORTED,
            -> Kind.FORMAT

            else -> Kind.OTHER
        }.let { if (!online && (it == Kind.SERVER || it == Kind.OTHER)) Kind.NETWORK else it }
    }

    /** Whether to retry by itself after [attemptsSoFar] retries of the same episode. */
    fun shouldRetry(kind: Kind, attemptsSoFar: Int): Boolean =
        (kind == Kind.NETWORK || kind == Kind.SERVER) && attemptsSoFar < MAX_RETRIES

    /**
     * Row 28 (A4, second step): in the car, an error that retrying didn't fix moves on to a downloaded
     * episode rather than leaving her in silence. The next downloaded episode to play after [currentId] failed: the first downloaded one after it in
     * the queue, else the first downloaded one before it. [queue] is (episode id, downloaded) in queue order.
     */
    fun nextDownloaded(queue: List<Pair<String, Boolean>>, currentId: String): String? {
        val at = queue.indexOfFirst { it.first == currentId }
        val after = if (at >= 0) queue.drop(at + 1) else queue
        val before = if (at >= 0) queue.take(at) else emptyList()
        return (after + before).firstOrNull { it.second && it.first != currentId }?.first
    }

    /** Said (and shown in the car) when playback moved on by itself. */
    fun movedOnMessage(nextTitle: String): String =
        "This episode wouldn't play, so Earshot moved on to a downloaded one: $nextTitle. The other stays in your queue."

    /** One calm sentence plus the next step. Short enough for the car's error screen. */
    fun message(kind: Kind): String = when (kind) {
        Kind.NETWORK -> "Lost the connection, so the episode stopped. Tap play to try again, or play a downloaded episode."
        Kind.SERVER -> "The podcast's server isn't answering right now. Tap play to try again in a minute."
        Kind.GONE -> "This episode's audio file is no longer online. Refresh the show, or pick another episode."
        Kind.REFUSED -> "The podcast's server refused to send this episode. Pick another episode, or try again later."
        Kind.LOCAL_FILE -> "The downloaded file is missing. Delete the download and play it again to stream it."
        Kind.FORMAT -> "This episode's audio file is damaged or in a format the phone can't play. Pick another episode."
        Kind.UNSUPPORTED -> "This episode is a streaming playlist (HLS), which Earshot doesn't support. Pick another episode."
        Kind.OTHER -> "Playback stopped because of an error. Tap play to try again, or pick another episode."
    }
}
