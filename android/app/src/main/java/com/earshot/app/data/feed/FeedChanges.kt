package com.earshot.app.data.feed

import java.util.Locale

/**
 * Row 28 (A19): did the show replace an episode's audio? A preview swapped for the full episode, or a
 * corrected upload, would otherwise keep playing the old download with no hint why.
 *
 * Many hosts change the address on every fetch without changing the audio (tracking prefixes,
 * `?updated=`-style tokens, signed links), so the address alone isn't trusted: the audio counts as
 * replaced when the file's name changes, or when both the old and new enclosures state a size and
 * they differ by more than [SIZE_TOLERANCE_BYTES].
 *
 * Pure, for the JVM tests.
 */
object AudioReplaced {
    /** About a second of 128 kbit/s audio: smaller differences are rounding or tag edits, not new audio. */
    const val SIZE_TOLERANCE_BYTES = 16L * 1024

    /** The episode row shows "Updated audio" for this long after it was fetched again. */
    const val LABEL_MS = 7L * 24 * 60 * 60 * 1000

    fun replaced(oldUrl: String, oldBytes: Long, newUrl: String, newBytes: Long): Boolean {
        if (oldUrl.isBlank() || newUrl.isBlank()) return false
        if (fileName(oldUrl) != fileName(newUrl)) return true
        return oldBytes > 0 && newBytes > 0 && kotlin.math.abs(oldBytes - newBytes) > SIZE_TOLERANCE_BYTES
    }

    /** The last part of the address's path, without query or fragment, lower-cased ("" when none). */
    fun fileName(url: String): String =
        url.trim().substringBefore('#').substringBefore('?').trimEnd('/').substringAfterLast('/').lowercase(Locale.ROOT)

    fun showLabel(updatedAt: Long, now: Long): Boolean = updatedAt > 0 && now - updatedAt in 0 until LABEL_MS
}

/**
 * Row 28 (K2): a refresh asks the feed's server "anything new?" with the ETag and Last-Modified it
 * gave last time. A 304 Not Modified answer means nothing changed, so nothing is downloaded or parsed.
 */
object FeedValidators {
    /** Request headers for a conditional fetch (none when the server never gave a validator). */
    fun requestHeaders(etag: String?, lastModified: String?): Map<String, String> = buildMap {
        etag?.trim()?.takeIf { it.isNotEmpty() && it.length <= MAX_LENGTH }?.let { put("If-None-Match", it) }
        lastModified?.trim()?.takeIf { it.isNotEmpty() && it.length <= MAX_LENGTH }?.let { put("If-Modified-Since", it) }
    }

    /** A validator header worth keeping: trimmed, non-empty and of sane length, else null. */
    fun keep(value: String?): String? = value?.trim()?.takeIf { it.isNotEmpty() && it.length <= MAX_LENGTH }

    private const val MAX_LENGTH = 512
}
