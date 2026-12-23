package com.earshot.app.data.notes

import android.content.ContentResolver
import android.content.Context
import android.content.Intent
import android.net.Uri
import android.provider.DocumentsContract
import android.util.Log
import androidx.core.content.edit
import com.earshot.app.EarshotApp
import com.earshot.app.data.transcript.MarkdownExport
import com.earshot.app.work.NotesFolderWorker
import kotlinx.coroutines.FlowPreview
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.debounce
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.drop
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.launch
import java.io.File

/**
 * Row 38 (H6): a notes folder kept up to date. She picks a folder once (Android's folder picker, which
 * needs no storage permission); every episode with bookmarks is kept there as
 * "<Podcast> - <Episode>.md" (the same Markdown as Export bookmarks), rewritten whenever a bookmark is
 * added, edited, titled or deleted, here or on the web. Writing runs in [NotesFolderWorker].
 *
 * The choice lives in the app's "settings" preferences. If Android takes the access away (the folder
 * was moved or deleted), [State.lost] is set and Settings asks her to pick it again.
 */
object NotesFolder {
    private const val KEY_TREE = "notes_folder_tree"
    private const val KEY_NAME = "notes_folder_name"
    private const val KEY_LOST = "notes_folder_lost"
    private const val KEY_LAST = "notes_folder_last_written"
    private const val RECORD = "notes_folder.json"
    private const val TAG = "Earshot"

    data class State(val tree: String? = null, val name: String = "", val lost: Boolean = false, val lastWrittenAt: Long = 0) {
        val on get() = tree != null
    }

    private fun prefs(context: Context) = context.getSharedPreferences("settings", Context.MODE_PRIVATE)

    private var flow: MutableStateFlow<State>? = null

    private fun stateFlow(context: Context): MutableStateFlow<State> = synchronized(this) {
        flow ?: MutableStateFlow(read(context)).also { flow = it }
    }

    private fun read(context: Context): State {
        val p = prefs(context)
        return State(p.getString(KEY_TREE, null), p.getString(KEY_NAME, "").orEmpty(), p.getBoolean(KEY_LOST, false), p.getLong(KEY_LAST, 0))
    }

    fun state(context: Context): StateFlow<State> = stateFlow(context).asStateFlow()

    private fun publish(context: Context) {
        stateFlow(context).value = read(context)
    }

    /** After the folder picker: keep access across restarts, remember it and write everything into it. */
    fun choose(context: Context, tree: Uri) {
        val resolver = context.contentResolver
        val old = prefs(context).getString(KEY_TREE, null)
        resolver.takePersistableUriPermission(tree, Intent.FLAG_GRANT_READ_URI_PERMISSION or Intent.FLAG_GRANT_WRITE_URI_PERMISSION)
        if (old != null && old != tree.toString()) releaseQuietly(context, Uri.parse(old))
        prefs(context).edit {
            putString(KEY_TREE, tree.toString())
            putString(KEY_NAME, folderName(resolver, tree))
            putBoolean(KEY_LOST, false)
        }
        publish(context)
        NotesFolderWorker.enqueue(context)
    }

    /** Stops keeping the folder up to date. Files already there are left as they are. */
    fun turnOff(context: Context) {
        prefs(context).getString(KEY_TREE, null)?.let { releaseQuietly(context, Uri.parse(it)) }
        prefs(context).edit {
            remove(KEY_TREE)
            remove(KEY_NAME)
            remove(KEY_LOST)
        }
        File(context.filesDir, RECORD).delete()
        publish(context)
    }

    private fun releaseQuietly(context: Context, tree: Uri) {
        // The weekly backup and the Audiobooks folder may use the same folder: they still need the access.
        val p = prefs(context)
        if (tree.toString() == p.getString("auto_backup_tree", null) || tree.toString() == p.getString("books_folder", null)) return
        runCatching {
            context.contentResolver.releasePersistableUriPermission(tree, Intent.FLAG_GRANT_READ_URI_PERMISSION or Intent.FLAG_GRANT_WRITE_URI_PERMISSION)
        }
    }

    private fun folderName(resolver: ContentResolver, tree: Uri): String = runCatching {
        val doc = DocumentsContract.buildDocumentUriUsingTree(tree, DocumentsContract.getTreeDocumentId(tree))
        resolver.query(doc, arrayOf(DocumentsContract.Document.COLUMN_DISPLAY_NAME), null, null, null)?.use { c ->
            if (c.moveToFirst()) c.getString(0) else null
        }
    }.getOrNull() ?: tree.lastPathSegment?.substringAfterLast(':')?.ifBlank { null } ?: "Chosen folder"

    /**
     * Called once at app start: whenever the bookmarks change (added, edited, titled, deleted, or synced
     * from the web), the worker runs a few seconds later.
     */
    @OptIn(FlowPreview::class)
    fun watch(app: EarshotApp) {
        app.appScope.launch {
            app.db.bookmarks().observeAll()
                .map { list -> list.sumOf { (it.id + it.note + it.title.orEmpty() + it.positionMs + it.changedAt).hashCode().toLong() } to list.size }
                .distinctUntilChanged()
                .drop(1) // the first value is what's already there; a run at start catches anything missed
                .debounce(3_000)
                .collect { if (read(app).on) NotesFolderWorker.enqueue(app) }
        }
        if (read(app).on) NotesFolderWorker.enqueue(app)
    }

    /**
     * Brings the folder up to date (called by [NotesFolderWorker], off the main thread). Writes only
     * files whose content changed. Returns false when the folder can't be reached (marked lost).
     */
    suspend fun sync(app: EarshotApp): Boolean {
        val treeStr = prefs(app).getString(KEY_TREE, null) ?: return true
        val tree = Uri.parse(treeStr)
        val resolver = app.contentResolver
        val granted = resolver.persistedUriPermissions.any { it.uri == tree && it.isWritePermission }
        if (!granted) {
            markLost(app, "no write permission any more")
            return false
        }
        val rootDoc = try {
            val id = DocumentsContract.getTreeDocumentId(tree)
            DocumentsContract.buildDocumentUriUsingTree(tree, id)
        } catch (e: Exception) {
            markLost(app, "bad folder address: ${e.message}")
            return false
        }

        // Current notes, one per episode with bookmarks.
        val all = app.db.bookmarks().getAll()
        val notes = all.groupBy { it.episodeId }.map { (episodeId, list) ->
            val info = app.transcripts.episodeInfo(episodeId)
                ?: list.first().let { MarkdownExport.EpisodeInfo(episodeId, it.episodeTitle, it.podcastTitle, it.audioUrl) }
            val md = MarkdownExport.episodeBookmarks(info, list.sortedBy { it.positionMs }, app.transcripts.get(episodeId)?.info())
            NotesFiles.Note(episodeId, NotesFiles.fileName(info.podcastTitle, info.title), md)
        }

        val recordFile = File(app.filesDir, RECORD)
        val previous = NotesFiles.decode(recordFile.takeIf { it.exists() }?.readText(), treeStr)
        val plan = NotesFiles.plan(notes, previous)
        if (plan.writes.isEmpty() && plan.deletes.isEmpty() && plan.dropped.isEmpty()) return true

        val written = previous.toMutableMap()
        try {
            val existing = children(resolver, tree)
            for (doc in plan.deletes) {
                runCatching { DocumentsContract.deleteDocument(resolver, Uri.parse(doc)) }
                    .onFailure { Log.i(TAG, "Notes folder: couldn't remove an old file (${it.message})") }
            }
            plan.dropped.forEach { written.remove(it) }
            for (w in plan.writes) {
                val target = w.doc?.let(Uri::parse)?.takeIf { exists(resolver, it) }
                    ?: existing[w.name]
                    ?: DocumentsContract.createDocument(resolver, rootDoc, "text/markdown", w.name)
                    ?: throw java.io.IOException("The folder wouldn't make ${w.name}")
                // "wt" truncates, so a shorter note doesn't keep the end of the old one.
                val out = resolver.openOutputStream(target, "wt") ?: throw java.io.IOException("Couldn't open ${w.name}")
                out.use { it.write(w.markdown.toByteArray(Charsets.UTF_8)) }
                written[w.episodeId] = NotesFiles.Written(w.name, w.hash, target.toString())
            }
        } catch (e: SecurityException) {
            recordFile.writeText(NotesFiles.encode(treeStr, written))
            markLost(app, e.message ?: "access denied")
            return false
        } catch (e: java.io.FileNotFoundException) {
            recordFile.writeText(NotesFiles.encode(treeStr, written))
            markLost(app, e.message ?: "folder gone")
            return false
        }
        recordFile.writeText(NotesFiles.encode(treeStr, written))
        prefs(app).edit {
            putLong(KEY_LAST, System.currentTimeMillis())
            putBoolean(KEY_LOST, false)
        }
        publish(app)
        Log.i(TAG, "Notes folder: wrote ${plan.writes.size}, removed ${plan.deletes.size}")
        return true
    }

    private fun markLost(context: Context, why: String) {
        Log.w(TAG, "Notes folder can't be reached: $why")
        prefs(context).edit { putBoolean(KEY_LOST, true) }
        publish(context)
    }

    /** The folder's files by name (only the top level; subfolders are hers). */
    private fun children(resolver: ContentResolver, tree: Uri): Map<String, Uri> {
        val parentId = DocumentsContract.getTreeDocumentId(tree)
        val list = DocumentsContract.buildChildDocumentsUriUsingTree(tree, parentId)
        val out = mutableMapOf<String, Uri>()
        resolver.query(
            list,
            arrayOf(DocumentsContract.Document.COLUMN_DOCUMENT_ID, DocumentsContract.Document.COLUMN_DISPLAY_NAME),
            null, null, null,
        )?.use { c ->
            while (c.moveToNext()) {
                val id = c.getString(0) ?: continue
                val name = c.getString(1) ?: continue
                out[name] = DocumentsContract.buildDocumentUriUsingTree(tree, id)
            }
        } ?: throw java.io.FileNotFoundException("The folder couldn't be listed")
        return out
    }

    private fun exists(resolver: ContentResolver, doc: Uri): Boolean = runCatching {
        resolver.query(doc, arrayOf(DocumentsContract.Document.COLUMN_DOCUMENT_ID), null, null, null)?.use { it.count > 0 } ?: false
    }.getOrDefault(false)
}
