package com.earshot.app.playback

/**
 * Row 26 (A6): enclosures Earshot can't handle, recognised from the feed's address and type.
 *
 * - [Kind.HLS]: a streaming playlist (`.m3u8`, `application/x-mpegURL`, `vnd.apple.mpegurl`). Media3's
 *   HLS module isn't in the build, so it can neither stream nor download one. Playing it shows
 *   "not supported" (see [PlaybackErrors]); downloading it is refused.
 * - [Kind.VIDEO]: a video file. Streaming plays its sound as before (nothing is taken away). Automatic
 *   downloads skip it, because it would pull the whole video (often gigabytes) to play the sound; a
 *   tapped Download first says how big it is and asks (row 28, A6 second step).
 *
 * Pure: no Android, so the JVM tests can run it.
 */
object MediaSupport {
    enum class Kind { HLS, VIDEO }

    private val HLS_TYPES = setOf(
        "application/x-mpegurl",
        "application/vnd.apple.mpegurl",
        "vnd.apple.mpegurl",
        "audio/x-mpegurl",
        "audio/mpegurl",
    )

    private val AUDIO_EXTENSIONS = setOf("mp3", "m4a", "m4b", "aac", "ogg", "oga", "opus", "flac", "wav", "mpga", "mp2")
    private val VIDEO_EXTENSIONS = setOf("m4v", "mov", "mkv", "webm", "avi", "wmv", "3gp", "mpg", "mpeg")

    /** What's unsupported about this enclosure, or null when it's ordinary audio. */
    fun of(url: String?, mimeType: String?): Kind? {
        val type = mimeType?.substringBefore(';')?.trim()?.lowercase().orEmpty()
        val ext = extension(url)
        if (type in HLS_TYPES || ext == "m3u8") return Kind.HLS
        if (ext in VIDEO_EXTENSIONS) return Kind.VIDEO
        // "video/mp4" on a plain .mp3 / .m4a address is a mislabelled audio file: leave it alone.
        if (type.startsWith("video/") && ext !in AUDIO_EXTENSIONS) return Kind.VIDEO
        return null
    }

    /** Whether Earshot may download it (no for HLS and video). */
    fun canDownload(url: String?, mimeType: String?): Boolean = of(url, mimeType) == null

    /** Whether the player can play it (no for HLS; a video plays its sound). */
    fun canPlay(url: String?, mimeType: String?): Boolean = of(url, mimeType) != Kind.HLS

    /** The sentence shown when a download is refused. */
    fun downloadRefusal(kind: Kind): String = when (kind) {
        Kind.HLS -> "This episode is a streaming playlist (HLS), which Earshot doesn't support. It can't be downloaded or played."
        Kind.VIDEO -> "This episode is a video file, which Earshot doesn't download. Stream it instead (Earshot plays the sound)."
    }

    /** Row 28 (A6): the question before downloading a video enclosure of [bytes] (0 = size not given). */
    fun videoWarning(bytes: Long): String =
        "This episode is a video file" + (if (bytes > 0) " (${sizeLabel(bytes)})" else ", size not given by the show") +
            ". Downloading it saves the whole video to play its sound, which can take a lot of space and data. Streaming plays the sound without keeping the video."

    /** "1.2 GB", "350 MB", "800 KB". */
    fun sizeLabel(bytes: Long): String = when {
        bytes >= 1_000_000_000L -> String.format(java.util.Locale.ROOT, "%.1f GB", bytes / 1_000_000_000.0)
        bytes >= 1_000_000L -> "${bytes / 1_000_000L} MB"
        else -> "${(bytes / 1_000L).coerceAtLeast(1)} KB"
    }

    /** Lower-case file extension of the address's path (no query or fragment), or "" if none. */
    internal fun extension(url: String?): String {
        if (url.isNullOrBlank()) return ""
        val path = url.trim().substringBefore('#').substringBefore('?')
        val last = path.substringAfterLast('/')
        if (!last.contains('.')) return ""
        return last.substringAfterLast('.').lowercase()
    }
}
