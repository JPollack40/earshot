package com.earshot.app.data.books

import android.content.Context
import android.content.Intent
import android.database.Cursor
import android.media.MediaMetadataRetriever
import android.net.Uri
import android.provider.DocumentsContract
import android.provider.OpenableColumns
import android.util.Log
import androidx.core.content.FileProvider
import com.earshot.app.EarshotApp
import com.earshot.app.data.ChapterLoader
import com.earshot.app.data.Settings
import com.earshot.app.data.db.Episode
import com.earshot.app.data.db.EpisodeWithPodcast
import com.earshot.app.data.db.Podcast
import com.earshot.app.data.feed.EmbeddedChapters
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import java.io.File

/**
 * Audiobooks phase 1: finds books in the watched Audiobooks folder or ones added one at a time
 * (a folder or a single file), and keeps them as podcasts rows (see [Books]). Also decides what
 * plays next when a part of a book finishes, from the book's queue switch.
 *
 * Files are read through the Storage Access Framework: Earshot keeps read access to what she
 * picked (a persisted permission), and plays the files where they are (no copies).
 */
class BookLibrary(private val app: EarshotApp) {
    private val lock = Mutex()
    private val podcasts get() = app.db.podcasts()
    private val episodes get() = app.db.episodes()

    private val _scanning = MutableStateFlow(false)
    val scanning: StateFlow<Boolean> = _scanning.asStateFlow()

    /** One audio file of a book. [path] is its place inside the book ("Disc 1/01 Opening.mp3"), for ordering. */
    data class FileRef(val uri: Uri, val name: String, val path: String, val mimeType: String?, val size: Long)

    /** A book found on the phone, before it's saved. */
    data class Found(val sourceUri: Uri, val name: String, val files: List<FileRef>, val coverUri: Uri?)

    // ---- Adding books ----

    /** Keeps read access to [uri] (from the file or folder picker) after the phone restarts. */
    fun keepAccess(uri: Uri) {
        try {
            app.contentResolver.takePersistableUriPermission(uri, Intent.FLAG_GRANT_READ_URI_PERMISSION)
        } catch (e: SecurityException) {
            Log.w(TAG, "No lasting access to $uri", e)
        }
    }

    /**
     * Sets (or with null, forgets) the watched Audiobooks folder, then looks in it. Returns books added.
     * Read access to an old folder is kept: books already added from it still play from there.
     */
    suspend fun setWatchedFolder(treeUri: Uri?): Int {
        if (treeUri == null) {
            Settings.setBooksFolder(app, null)
            return 0
        }
        keepAccess(treeUri)
        Settings.setBooksFolder(app, treeUri.toString())
        return scanWatched()
    }

    private fun releaseAccess(uri: Uri) {
        try {
            app.contentResolver.releasePersistableUriPermission(uri, Intent.FLAG_GRANT_READ_URI_PERMISSION)
        } catch (_: SecurityException) {
        }
    }

    /**
     * Looks in the watched folder: each folder in it is a book, and so is each audio file lying in it
     * (an m4b, usually). New books and new files are added; nothing is removed (a missing card or a
     * renamed folder must never cost her the place in a book). Returns how many books were added.
     */
    suspend fun scanWatched(): Int = withContext(Dispatchers.IO) {
        val tree = Settings.booksFolder(app)?.let(Uri::parse) ?: return@withContext 0
        lock.withLock {
            _scanning.value = true
            try {
                val rootId = DocumentsContract.getTreeDocumentId(tree)
                var added = 0
                for (child in listChildren(tree, rootId)) {
                    val found = if (child.isFolder) {
                        val files = collectAudio(tree, child.docId, "", depth = 0)
                        if (files.isEmpty()) null
                        else Found(DocumentsContract.buildDocumentUriUsingTree(tree, child.docId), child.name, files, coverIn(tree, child.docId))
                    } else if (Books.isAudio(child.name, child.mime)) {
                        val uri = DocumentsContract.buildDocumentUriUsingTree(tree, child.docId)
                        Found(uri, child.name, listOf(FileRef(uri, child.name, child.name, child.mime, child.size)), null)
                    } else {
                        null
                    }
                    if (found != null && save(found)) added++
                }
                Log.i(TAG, "Books folder checked: $added new")
                added
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                Log.w(TAG, "Couldn't read the books folder", e)
                0
            } finally {
                _scanning.value = false
            }
        }
    }

    /** "Add book" with a folder: the whole folder (and its sub-folders) is one book. Null when it holds no audio. */
    suspend fun addFolder(treeUri: Uri): Podcast? = withContext(Dispatchers.IO) {
        keepAccess(treeUri)
        lock.withLock {
            val rootId = DocumentsContract.getTreeDocumentId(treeUri)
            val files = collectAudio(treeUri, rootId, "", depth = 0)
            if (files.isEmpty()) return@withLock null
            val folderUri = DocumentsContract.buildDocumentUriUsingTree(treeUri, rootId)
            val name = displayName(folderUri) ?: rootId.substringAfterLast(':').substringAfterLast('/')
            val found = Found(folderUri, name, files, coverIn(treeUri, rootId))
            save(found)
            podcasts.findByFeedUrl(Books.feedUrl(folderUri.toString()))
        }
    }

    /** "Add book" with one file (an m4b, usually). Null when it isn't audio. */
    suspend fun addFile(uri: Uri): Podcast? = withContext(Dispatchers.IO) {
        keepAccess(uri)
        lock.withLock {
            val name = displayName(uri) ?: uri.lastPathSegment.orEmpty()
            val mime = app.contentResolver.getType(uri)
            if (!Books.isAudio(name, mime)) return@withLock null
            val size = sizeOf(uri)
            save(Found(uri, name, listOf(FileRef(uri, name, name, mime, size)), null))
            podcasts.findByFeedUrl(Books.feedUrl(uri.toString()))
        }
    }

    /**
     * Saves [found]: the book (made the first time) and any parts not yet in it, with their lengths.
     * Parts already there keep their place and played state. True when the book is new.
     */
    private suspend fun save(found: Found): Boolean {
        val feedUrl = Books.feedUrl(found.sourceUri.toString())
        val existing = podcasts.findByFeedUrl(feedUrl)
        // A file a work app encrypted (Microsoft Intune) can't be played: leave it out and say why.
        val readable = found.files.filter { f ->
            val locked = isWorkEncrypted(f.uri)
            if (locked) {
                Log.w(TAG, "Book file \"${f.name}\" is encrypted by a work app (Intune); left out")
                _problem.value = "\u201C${f.name}\u201D is encrypted by a work app (Microsoft Intune), so it can't be played. Copy the original file to the phone another way."
            }
            !locked
        }
        if (readable.isEmpty()) return false
        val ordered = readable.sortedWith(compareBy(Books.NaturalOrder) { it.path })
        val knownParts = existing?.let { p -> episodes.allForPodcast(p.id) }.orEmpty()
        val known = knownParts.map { it.id }.toSet()
        val newFiles = ordered.filter { Books.partId(it.uri.toString()) !in known }
        if (existing != null) refreshChanged(existing, found, ordered, knownParts)
        if (existing != null && newFiles.isEmpty()) return false

        // Title, author and cover from the first file's tags, else the folder or file name.
        val tags = if (existing == null) readTags(ordered.first().uri) else null
        val podcastId = existing?.id ?: run {
            val title = tags?.album?.takeIf { ordered.size > 1 || tags?.title == null }
                ?: tags?.title?.takeIf { ordered.size == 1 }
                ?: Books.titleFromName(found.name)
            val author = tags?.author.orEmpty()
            val id = podcasts.insert(
                Podcast(
                    feedUrl = feedUrl,
                    title = title,
                    author = author,
                    description = if (ordered.size == 1) "Audiobook on this phone" else "Audiobook on this phone, ${ordered.size} files",
                    lastRefreshedAt = System.currentTimeMillis(),
                    complete = true, // never refreshed
                    dirty = false, // this phone only
                ),
            )
            val cover = saveCover(id, found.coverUri, tags?.picture)
            if (cover != null) podcasts.updateBookMeta(id, title, author, cover, System.currentTimeMillis())
            id
        }

        val rows = newFiles.map { f ->
            val partNo = ordered.indexOf(f) + 1
            val single = ordered.size == 1
            Episode(
                id = Books.partId(f.uri.toString()),
                podcastId = podcastId,
                guid = f.uri.toString(),
                title = if (single) (tags?.title ?: Books.titleFromName(found.name)) else Books.partTitle(f.name),
                audioUrl = f.uri.toString(),
                mimeType = f.mimeType ?: mimeFor(f.name),
                durationMs = durationOf(f.uri),
                episodeNo = partNo.toDouble(),
                enclosureBytes = f.size.coerceAtLeast(0),
                bookKey = Books.syncKey(f.name, f.size),
            )
        }
        episodes.insertAll(rows)
        Log.i(TAG, "Book \"${found.name}\": ${rows.size} part(s) added")
        return existing == null
    }

    /**
     * A part whose file was replaced under the same name (a size that changed, or a length never read)
     * is read again: its length, its chapters, and the book's cover and title when they were missing.
     * This is how a book first saved from a broken or encrypted copy recovers once the real file is there.
     */
    private suspend fun refreshChanged(book: Podcast, found: Found, ordered: List<FileRef>, parts: List<Episode>) {
        val byId = parts.associateBy { it.id }
        var changedFirst = false
        for ((i, f) in ordered.withIndex()) {
            val id = Books.partId(f.uri.toString())
            val e = byId[id] ?: continue
            val sizeChanged = f.size > 0 && e.enclosureBytes > 0 && f.size != e.enclosureBytes
            if (!sizeChanged && e.durationMs > 0) continue
            val ms = durationOf(f.uri)
            episodes.updateBookPart(id, if (ms > 0) ms else e.durationMs, f.size.coerceAtLeast(0))
            Books.syncKey(f.name, f.size)?.let { episodes.setBookKey(id, it) }
            app.chapters.forget(id)
            // Another recording: its transcripts and summaries no longer fit. (New tags alone keep the length.)
            if (sizeChanged && ms > 0 && kotlin.math.abs(ms - e.durationMs) > 2_000) {
                app.db.bookTexts().delete(id)
                app.db.episodeAi().deleteAll(id)
            }
            if (i == 0) changedFirst = true
            Log.i(TAG, "Book part \"${f.name}\" changed on the phone; read again")
        }
        if (!changedFirst && book.imageUrl != null) return
        val tags = readTags(ordered.first().uri) ?: return
        val cover = saveCover(book.id, found.coverUri, tags.picture) ?: book.imageUrl
        // A title made from the file name gives way to the one in the tags.
        val nameTitle = Books.titleFromName(found.name)
        val title = if (book.title == nameTitle) {
            tags.album?.takeIf { ordered.size > 1 || tags.title == null } ?: tags.title?.takeIf { ordered.size == 1 } ?: book.title
        } else {
            book.title
        }
        if (ordered.size == 1 && tags.title != null) {
            val only = Books.partId(ordered.first().uri.toString())
            byId[only]?.takeIf { it.title == nameTitle }?.let { episodes.setTitle(it.id, tags.title) }
        }
        podcasts.updateBookMeta(book.id, title, book.author.ifBlank { tags.author.orEmpty() }, cover, System.currentTimeMillis())
    }

    private val _problem = MutableStateFlow<String?>(null)

    /** The last file Earshot had to leave out, and why (shown once in the Books tab). */
    val problem: StateFlow<String?> = _problem.asStateFlow()

    fun clearProblem() {
        _problem.value = null
    }

    /** Files saved through a work app under Microsoft Intune start with this stamp instead of audio. */
    private fun isWorkEncrypted(uri: Uri): Boolean = try {
        app.contentResolver.openInputStream(uri)?.use { input ->
            val head = ByteArray(32)
            var n = 0
            while (n < head.size) {
                val r = input.read(head, n, head.size - n)
                if (r < 0) break
                n += r
            }
            String(head, 0, n, Charsets.ISO_8859_1).contains("MSMAMARPCRYPT")
        } == true
    } catch (e: Exception) {
        false
    }

    /** Removes a book and its parts from Earshot (the files stay on the phone). */
    suspend fun remove(podcastId: Long) = withContext(Dispatchers.IO) {
        val p = podcasts.get(podcastId)?.takeIf { Books.isBookFeed(it.feedUrl) } ?: return@withContext
        for (part in episodes.allForPodcast(podcastId)) app.chapters.forget(part.id)
        podcasts.delete(podcastId) // its parts go with it (foreign key)
        coverFile(podcastId).delete()
        // A single file added by itself has its own read access, which isn't needed any more. Folder
        // access (the watched folder, or a book folder) is kept: it costs nothing and re-adding works.
        val source = Uri.parse(p.feedUrl.removePrefix(Books.FEED_PREFIX))
        if (!source.toString().contains("/tree/")) releaseAccess(source)
    }

    // ---- What plays next ----

    /** Where to pick the book up: its first unplayed part (or the first, when all are played). */
    suspend fun currentPart(podcastId: Long): EpisodeWithPodcast? {
        val parts = episodes.getBookParts(podcastId)
        val id = Books.currentPart(parts.map { it.episode.id }, parts.filter { it.episode.played }.map { it.episode.id }.toSet())
        return parts.firstOrNull { it.episode.id == id }
    }

    /**
     * A finished book starts again: every part is unplayed and back at its start, so the parts after
     * the first one follow on (the next part is the first *unplayed* one). Returns where to start.
     */
    suspend fun startPart(podcastId: Long): EpisodeWithPodcast? {
        val parts = episodes.getBookParts(podcastId)
        if (parts.isNotEmpty() && parts.all { it.episode.played }) {
            val now = System.currentTimeMillis()
            for (p in parts) {
                app.repository.setPlayed(p.episode.id, false)
                episodes.savePosition(p.episode.id, 0, now)
            }
            return episodes.getBookParts(podcastId).firstOrNull()
        }
        return currentPart(podcastId)
    }

    /** "Add to queue" on a book: its current part joins the end of the queue. */
    suspend fun queue(podcastId: Long): EpisodeWithPodcast? {
        val part = startPart(podcastId) ?: return null
        app.repository.queueLast(part.episode.id)
        return part
    }

    /**
     * A part of a book finished: the next part joins the queue. With the book's switch on "whole
     * book" it goes to the front (it plays next); on "one chapter at a time" to the end, so whatever
     * else is queued takes its turn first. Returns the next part's title, or null.
     */
    suspend fun afterPartFinished(finishedId: String): String? {
        if (!Books.isBook(finishedId)) return null
        val done = episodes.get(finishedId) ?: return null
        val book = podcasts.get(done.podcastId)?.takeIf { Books.isBookFeed(it.feedUrl) } ?: return null
        val parts = episodes.getBookParts(book.id)
        val next = Books.nextPart(
            parts.map { it.episode.id },
            parts.filter { it.episode.played }.map { it.episode.id }.toSet() + finishedId,
            finishedId,
        ) ?: return null
        if (book.bookWhole) app.repository.queueFirst(next) else app.repository.queueLast(next)
        Log.i(TAG, "Book \"${book.title}\": next part queued ${if (book.bookWhole) "first" else "last"}")
        return parts.firstOrNull { it.episode.id == next }?.episode?.title
    }

    suspend fun setWhole(podcastId: Long, whole: Boolean) = podcasts.setBookWhole(podcastId, whole)

    /** Whether [podcastId] is a book played one chapter at a time (the player checks it at chapter ends). */
    suspend fun oneChapterAtATime(podcastId: Long): Boolean =
        podcasts.get(podcastId)?.let { Books.isBookFeed(it.feedUrl) && !it.bookWhole } == true

    // ---- Reading the phone's files ----

    private data class Child(val docId: String, val name: String, val mime: String?, val size: Long) {
        val isFolder get() = mime == DocumentsContract.Document.MIME_TYPE_DIR
    }

    private fun listChildren(tree: Uri, parentId: String): List<Child> {
        val uri = DocumentsContract.buildChildDocumentsUriUsingTree(tree, parentId)
        val cols = arrayOf(
            DocumentsContract.Document.COLUMN_DOCUMENT_ID,
            DocumentsContract.Document.COLUMN_DISPLAY_NAME,
            DocumentsContract.Document.COLUMN_MIME_TYPE,
            DocumentsContract.Document.COLUMN_SIZE,
        )
        val out = mutableListOf<Child>()
        app.contentResolver.query(uri, cols, null, null, null)?.use { c ->
            while (c.moveToNext()) {
                val name = c.getStringOrNull(1) ?: continue
                out += Child(c.getString(0), name, c.getStringOrNull(2), if (c.isNull(3)) -1 else c.getLong(3))
            }
        }
        return out.sortedWith(compareBy(Books.NaturalOrder) { it.name })
    }

    /** Audio files in a folder and its sub-folders ("Disc 1", "CD2"), at most 3 levels down. */
    private fun collectAudio(tree: Uri, folderId: String, prefix: String, depth: Int): List<FileRef> {
        val out = mutableListOf<FileRef>()
        for (c in listChildren(tree, folderId)) {
            if (c.isFolder) {
                if (depth < 3) out += collectAudio(tree, c.docId, "$prefix${c.name}/", depth + 1)
            } else if (Books.isAudio(c.name, c.mime)) {
                out += FileRef(DocumentsContract.buildDocumentUriUsingTree(tree, c.docId), c.name, prefix + c.name, c.mime, c.size)
            }
        }
        return out
    }

    private fun coverIn(tree: Uri, folderId: String): Uri? {
        val children = listChildren(tree, folderId).filter { !it.isFolder }
        val name = Books.pickCover(children.map { it.name }) ?: return null
        return children.firstOrNull { it.name == name }?.let { DocumentsContract.buildDocumentUriUsingTree(tree, it.docId) }
    }

    /** The sync key of a part added before there was one, from its file. Null when the file can't be asked now. */
    suspend fun syncKeyOf(fileUri: String): String? = withContext(Dispatchers.IO) {
        val uri = Uri.parse(fileUri)
        displayName(uri)?.let { Books.syncKey(it, sizeOf(uri)) }
    }

    private fun displayName(uri: Uri): String? = try {
        app.contentResolver.query(uri, arrayOf(OpenableColumns.DISPLAY_NAME), null, null, null)?.use { c ->
            if (c.moveToFirst()) c.getStringOrNull(0) else null
        }
    } catch (e: Exception) {
        null
    }

    private fun sizeOf(uri: Uri): Long = try {
        app.contentResolver.query(uri, arrayOf(OpenableColumns.SIZE), null, null, null)?.use { c ->
            if (c.moveToFirst() && !c.isNull(0)) c.getLong(0) else -1L
        } ?: -1L
    } catch (e: Exception) {
        -1L
    }

    private data class Tags(val title: String?, val album: String?, val author: String?, val picture: ByteArray?)

    /**
     * The first file's title, author and cover: Android's reader first, then Earshot's own M4A/M4B tag
     * reader for whatever it left out (on some phones Android returns no tags or cover for an m4b at all).
     */
    private fun readTags(uri: Uri): Tags? {
        val sys = androidTags(uri)
        if (sys?.picture != null && sys.title != null && sys.author != null) return sys
        val own = mp4Tags(uri) ?: return sys
        val merged = Tags(
            title = sys?.title ?: own.title,
            album = sys?.album ?: own.album,
            author = sys?.author ?: own.albumArtist ?: own.artist,
            picture = sys?.picture ?: own.cover,
        )
        return if (merged.title == null && merged.album == null && merged.author == null && merged.picture == null) null else merged
    }

    private fun mp4Tags(uri: Uri): EmbeddedChapters.Mp4Tags? = try {
        app.contentResolver.openFileDescriptor(uri, "r")?.use { fd ->
            java.io.FileInputStream(fd.fileDescriptor).use { EmbeddedChapters.mp4Tags(ChapterLoader.ContentSource(it.channel, fd.statSize)) }
        }
    } catch (e: Exception) {
        Log.w(TAG, "Couldn't read the M4B tags of $uri", e)
        null
    }

    private fun androidTags(uri: Uri): Tags? = try {
        val r = MediaMetadataRetriever()
        try {
            r.setDataSource(app, uri)
            Tags(
                title = r.extractMetadata(MediaMetadataRetriever.METADATA_KEY_TITLE)?.trim()?.ifBlank { null },
                album = r.extractMetadata(MediaMetadataRetriever.METADATA_KEY_ALBUM)?.trim()?.ifBlank { null },
                author = (r.extractMetadata(MediaMetadataRetriever.METADATA_KEY_ALBUMARTIST)
                    ?: r.extractMetadata(MediaMetadataRetriever.METADATA_KEY_ARTIST)
                    ?: r.extractMetadata(MediaMetadataRetriever.METADATA_KEY_AUTHOR))?.trim()?.ifBlank { null },
                picture = r.embeddedPicture,
            )
        } finally {
            r.release()
        }
    } catch (e: Exception) {
        Log.w(TAG, "Couldn't read the tags of $uri", e)
        null
    }

    private fun durationOf(uri: Uri): Long = try {
        val r = MediaMetadataRetriever()
        try {
            r.setDataSource(app, uri)
            r.extractMetadata(MediaMetadataRetriever.METADATA_KEY_DURATION)?.toLongOrNull() ?: 0L
        } finally {
            r.release()
        }
    } catch (e: Exception) {
        0L
    }

    private fun coverFile(podcastId: Long) = File(File(app.filesDir, COVER_DIR).apply { mkdirs() }, "book-$podcastId.jpg")

    /**
     * Copies the cover (the folder's picture, else the one inside the first file) into Earshot's own
     * files, and returns its address through Earshot's file provider: the app, the notification and
     * Android Auto can all show it from there (the car gets read access when the player starts).
     */
    private fun saveCover(podcastId: Long, folderPicture: Uri?, embedded: ByteArray?): String? {
        val out = coverFile(podcastId)
        try {
            val copied = folderPicture?.let { pic ->
                app.contentResolver.openInputStream(pic)?.use { input -> out.outputStream().use { input.copyTo(it) } }
            } != null
            if (!copied) {
                if (embedded == null || embedded.isEmpty()) return null
                out.writeBytes(embedded)
            }
        } catch (e: Exception) {
            Log.w(TAG, "Couldn't save the cover of book $podcastId", e)
            return null
        }
        // A new address each time, so a changed cover isn't served from an image cache.
        return FileProvider.getUriForFile(app, coverAuthority(app), out).buildUpon()
            .appendQueryParameter("v", out.lastModified().toString()).build().toString()
    }

    private fun mimeFor(name: String): String? = when (Books.extension(name)) {
        "mp3" -> "audio/mpeg"
        "m4a", "m4b", "mp4" -> "audio/mp4"
        "aac" -> "audio/aac"
        "ogg", "oga" -> "audio/ogg"
        "opus" -> "audio/opus"
        "flac" -> "audio/flac"
        "wav" -> "audio/wav"
        else -> null
    }

    private fun Cursor.getStringOrNull(i: Int): String? = if (isNull(i)) null else getString(i)

    companion object {
        private const val TAG = "Earshot"
        private const val COVER_DIR = "books/covers"

        fun coverAuthority(context: Context) = context.packageName + ".exports"

        /** The folder of book covers as the file provider serves it (Android Auto is given read access to it). */
        fun coverFolderUri(context: Context): Uri = Uri.parse("content://${coverAuthority(context)}/book_covers/")
    }
}
