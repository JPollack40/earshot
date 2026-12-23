package com.earshot.app.data.books

import java.security.MessageDigest

/**
 * Audiobooks phase 1: DRM-free books (m4b, mp3 and friends) stored on this phone.
 *
 * A book is kept like the Articles show: a podcasts row whose feedUrl starts with [FEED_PREFIX]
 * (followed by the address of its folder or file), and one episodes row per audio file ("part"),
 * in listening order ([com.earshot.app.data.db.Episode.episodeNo] is the part number). A single
 * m4b is one part with chapters inside it; a folder of mp3s is one part per file.
 *
 * A book's audio is a file on this phone, so the normal sync leaves it out (the "earshot:" prefix, see
 * [com.earshot.app.data.articles.Articles.isLocalFeed]). Its places and bookmarks sync by [syncKey]
 * instead (see [BookSync]): another phone with the same file picks up where this one stopped.
 */
object Books {
    const val FEED_PREFIX = "earshot:book:"
    private const val ID_PREFIX = "book-"

    /** Start of the id a part goes by on the server (its [syncKey] follows). */
    private const val REMOTE_PREFIX = "bookpart-"

    /** Audio files a book can be made of. */
    val AUDIO_EXTENSIONS = setOf("m4b", "m4a", "mp3", "aac", "ogg", "oga", "opus", "flac", "wav", "mp4")

    /** Picture files used as a book's cover, best first. */
    private val COVER_NAMES = listOf("cover", "folder", "front", "album", "art")
    private val IMAGE_EXTENSIONS = setOf("jpg", "jpeg", "png", "webp")

    fun isBookFeed(feedUrl: String?) = feedUrl?.startsWith(FEED_PREFIX) == true

    fun isBook(episodeId: String?) = episodeId?.startsWith(ID_PREFIX) == true

    fun feedUrl(sourceUri: String) = FEED_PREFIX + sourceUri

    /** The same file is the same part, however often the folder is scanned. */
    fun partId(fileUri: String): String = ID_PREFIX + sha1(fileUri).take(20)

    /**
     * The same on every phone that holds a copy of this file: its name and its size. Null when the size
     * isn't known, because names like "01.mp3" are in many books.
     */
    fun syncKey(fileName: String, size: Long): String? =
        if (fileName.isBlank() || size <= 0) null else sha1(fileName.trim().lowercase() + "|" + size).take(20)

    fun remoteId(key: String) = REMOTE_PREFIX + key

    /** The [syncKey] in a server id, or null for any other episode. */
    fun keyOfRemote(episodeId: String): String? = episodeId.takeIf { it.startsWith(REMOTE_PREFIX) }?.removePrefix(REMOTE_PREFIX)

    fun extension(name: String): String = name.substringAfterLast('.', "").lowercase()

    fun isAudio(name: String, mimeType: String? = null): Boolean {
        if (name.startsWith(".")) return false
        val ext = extension(name)
        if (ext in AUDIO_EXTENSIONS) return true
        return ext.isEmpty() && mimeType?.startsWith("audio/") == true
    }

    fun isImage(name: String) = extension(name) in IMAGE_EXTENSIONS

    /** The picture in a book folder to use as its cover: cover.jpg, folder.jpg..., else the first picture. */
    fun pickCover(names: List<String>): String? {
        val images = names.filter(::isImage)
        for (want in COVER_NAMES) images.firstOrNull { it.substringBeforeLast('.').equals(want, ignoreCase = true) }?.let { return it }
        return images.sortedWith(NaturalOrder).firstOrNull()
    }

    /** A book's title from its folder or file name: "Dune (Unabridged).m4b" -> "Dune (Unabridged)". */
    fun titleFromName(name: String): String {
        val base = if (isAudio(name)) name.substringBeforeLast('.') else name
        return base.replace('_', ' ').trim().ifBlank { "Untitled book" }
    }

    /** A part's title from its file name, without the extension. */
    fun partTitle(name: String): String = name.substringBeforeLast('.').replace('_', ' ').trim().ifBlank { name }

    /**
     * Sorts a book's files into listening order: by sub-folder ("Disc 1" before "Disc 2"), then by
     * name, with numbers compared as numbers ("Chapter 2" before "Chapter 10").
     */
    fun order(paths: List<String>): List<String> = paths.sortedWith(NaturalOrder)

    /**
     * The part to play next after [finishedId] in a book whose parts are [partIds] in order and
     * [played] holds the finished ones: the first unplayed part after it, or null at the end.
     */
    fun nextPart(partIds: List<String>, played: Set<String>, finishedId: String): String? {
        val i = partIds.indexOf(finishedId)
        if (i < 0) return null
        return partIds.drop(i + 1).firstOrNull { it !in played }
    }

    /** Where to pick the book up: the first unplayed part, or the first part when all are played. */
    fun currentPart(partIds: List<String>, played: Set<String>): String? =
        partIds.firstOrNull { it !in played } ?: partIds.firstOrNull()

    /** "Disc 2/Track 10.mp3" before "Disc 10/Track 1.mp3"; letters compared without case. */
    object NaturalOrder : Comparator<String> {
        override fun compare(a: String, b: String): Int {
            var i = 0
            var j = 0
            while (i < a.length && j < b.length) {
                val ca = a[i]
                val cb = b[j]
                if (ca.isDigit() && cb.isDigit()) {
                    val ea = digitsEnd(a, i)
                    val eb = digitsEnd(b, j)
                    val na = a.substring(i, ea).trimStart('0')
                    val nb = b.substring(j, eb).trimStart('0')
                    if (na.length != nb.length) return na.length - nb.length
                    val c = na.compareTo(nb)
                    if (c != 0) return c
                    i = ea
                    j = eb
                } else {
                    val c = ca.lowercaseChar().compareTo(cb.lowercaseChar())
                    if (c != 0) return c
                    i++
                    j++
                }
            }
            val rest = (a.length - i) - (b.length - j)
            return if (rest != 0) rest else a.compareTo(b)
        }

        private fun digitsEnd(s: String, from: Int): Int {
            var k = from
            while (k < s.length && s[k].isDigit()) k++
            return k
        }
    }

    private fun sha1(s: String): String =
        MessageDigest.getInstance("SHA-1").digest(s.toByteArray()).joinToString("") { "%02x".format(it) }
}

/**
 * Audiobooks phase 1: "one chapter at a time" and "sleep at end of chapter" for a file with chapters
 * inside it. The player's ticker feeds it the position; it says when playback has run on into the
 * next chapter. A jump (seek, skip, rewind) only moves the line to the end of the chapter it lands in.
 */
class ChapterEndWatch {
    private var episodeId: String? = null
    private var stopAtMs: Long? = null
    private var lastPosMs: Long = -1

    fun reset() {
        episodeId = null
        stopAtMs = null
        lastPosMs = -1
    }

    /**
     * True once, when [posMs] in [id] has played past the end of the chapter it was in. [starts] are
     * the chapter start times; [maxStepMs] is the most the position moves between two calls when it
     * just plays (anything bigger is a jump).
     */
    fun crossed(id: String, starts: List<Long>, posMs: Long, maxStepMs: Long): Boolean {
        if (starts.size < 2) {
            reset()
            return false
        }
        val jumped = id != episodeId || lastPosMs < 0 || posMs < lastPosMs || posMs - lastPosMs > maxStepMs
        if (jumped) {
            episodeId = id
            stopAtMs = nextStart(starts, posMs)
            lastPosMs = posMs
            return false
        }
        lastPosMs = posMs
        val stop = stopAtMs ?: return false
        if (posMs < stop) return false
        stopAtMs = nextStart(starts, posMs)
        return true
    }

    /** The chapter start the last [crossed] stopped at (where a pause or switch puts the place back). */
    fun lastStop(starts: List<Long>, posMs: Long): Long = starts.lastOrNull { it <= posMs } ?: 0L

    companion object {
        /** The first chapter start after [posMs], or null in the last chapter (the file's end does the rest). */
        fun nextStart(starts: List<Long>, posMs: Long): Long? = starts.sorted().firstOrNull { it > posMs + 500 }
    }
}
