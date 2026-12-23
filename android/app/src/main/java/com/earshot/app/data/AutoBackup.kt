package com.earshot.app.data

import android.content.Context
import android.content.Intent
import android.net.Uri
import android.provider.DocumentsContract
import android.util.Log
import androidx.core.content.edit
import com.earshot.app.EarshotApp
import com.earshot.app.work.AutoBackupWorker
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow

/** Which files the weekly backup owns in the folder, and which of them go. Pure, unit-tested. */
object AutoBackupFiles {
    /** The newest weekly backups that stay: about a month to notice that something is wrong. */
    const val KEEP = 4
    private val NAME = Regex("""earshot-auto-(\d{4}-\d{2}-\d{2})\.zip""")

    fun name(now: Long): String =
        "earshot-auto-" + java.text.SimpleDateFormat("yyyy-MM-dd", java.util.Locale.US).format(java.util.Date(now)) + ".zip"

    /** The files to delete once a new one is in place. Anything not made by the weekly backup is left alone. */
    fun toDelete(names: Collection<String>, keep: Int = KEEP): List<String> =
        names.filter { NAME.matches(it) }.sortedDescending().drop(keep)
}

/**
 * Phase 22: "Back up everything" once a week by itself, into a folder she picks once (Android's folder picker).
 * The file is the same as the manual one, so it restores the same way. Off until a folder is picked. The choice
 * is this phone's: after a restore or a move to a new phone Android has no access to the folder, and Settings
 * says to pick it again.
 */
object AutoBackup {
    private const val TAG = "Backup"
    private const val KEY_TREE = "auto_backup_tree"
    private const val KEY_NAME = "auto_backup_name"
    private const val KEY_LAST = "auto_backup_last"
    private const val KEY_ERROR = "auto_backup_error"

    data class State(val tree: String? = null, val name: String = "", val lastAt: Long = 0, val error: String? = null) {
        val on get() = tree != null
    }

    private fun prefs(context: Context) = context.getSharedPreferences("settings", Context.MODE_PRIVATE)

    private var flow: MutableStateFlow<State>? = null

    private fun stateFlow(context: Context): MutableStateFlow<State> = synchronized(this) {
        flow ?: MutableStateFlow(read(context)).also { flow = it }
    }

    private fun read(context: Context): State {
        val p = prefs(context)
        return State(p.getString(KEY_TREE, null), p.getString(KEY_NAME, "").orEmpty(), p.getLong(KEY_LAST, 0), p.getString(KEY_ERROR, null))
    }

    fun state(context: Context): StateFlow<State> = stateFlow(context).asStateFlow()

    private fun publish(context: Context) {
        stateFlow(context).value = read(context)
    }

    /** After the folder picker: keeps access across restarts and makes the first backup now. */
    fun choose(context: Context, tree: Uri) {
        val old = prefs(context).getString(KEY_TREE, null)
        context.contentResolver.takePersistableUriPermission(tree, FLAGS)
        if (old != null && old != tree.toString()) release(context, old)
        prefs(context).edit {
            putString(KEY_TREE, tree.toString())
            putString(KEY_NAME, folderName(context, tree))
            remove(KEY_LAST)
            remove(KEY_ERROR)
        }
        publish(context)
        AutoBackupWorker.schedule(context, restart = true)
    }

    /** Stops the weekly backup. Files already made stay. */
    fun turnOff(context: Context) {
        prefs(context).getString(KEY_TREE, null)?.let { release(context, it) }
        prefs(context).edit { listOf(KEY_TREE, KEY_NAME, KEY_LAST, KEY_ERROR).forEach { remove(it) } }
        AutoBackupWorker.cancel(context)
        publish(context)
    }

    /** At app start: a restored or moved-over setting gets its schedule back (and then says if the folder is out of reach). */
    fun start(context: Context) {
        if (read(context).on) AutoBackupWorker.schedule(context, restart = false)
    }

    /** Makes the backup, then removes the oldest weekly ones. Returns false when it failed (said in Settings). */
    suspend fun run(app: EarshotApp): Boolean {
        val tree = prefs(app).getString(KEY_TREE, null)?.let(Uri::parse) ?: return true
        val resolver = app.contentResolver
        var created: Uri? = null
        try {
            if (resolver.persistedUriPermissions.none { it.uri == tree && it.isWritePermission }) {
                throw Backup.BackupException("Earshot can't reach the folder any more. Pick it again.")
            }
            val name = AutoBackupFiles.name(System.currentTimeMillis())
            val today = children(app, tree)[name]
            val target = today
                ?: DocumentsContract.createDocument(resolver, root(tree), "application/zip", name)?.also { created = it }
                ?: throw Backup.BackupException("The folder wouldn't make the file")
            Backup.export(app, target)
            created = null // complete: from here on it stays
            val now = children(app, tree)
            for (old in AutoBackupFiles.toDelete(now.keys)) {
                runCatching { DocumentsContract.deleteDocument(resolver, now.getValue(old)) }
                    .onFailure { Log.i(TAG, "Weekly backup: couldn't remove $old (${it.message})") }
            }
            prefs(app).edit { putLong(KEY_LAST, System.currentTimeMillis()); remove(KEY_ERROR) }
            Log.i(TAG, "Weekly backup written: $name")
            return true
        } catch (e: Exception) {
            // Half a file would look like a backup.
            created?.let { runCatching { DocumentsContract.deleteDocument(resolver, it) } }
            if (e is CancellationException) throw e
            Log.w(TAG, "Weekly backup failed", e)
            prefs(app).edit { putString(KEY_ERROR, (e as? Backup.BackupException)?.message ?: "Couldn't write to the folder (${e.message})") }
            return false
        } finally {
            publish(app)
        }
    }

    private const val FLAGS = Intent.FLAG_GRANT_READ_URI_PERMISSION or Intent.FLAG_GRANT_WRITE_URI_PERMISSION

    private fun release(context: Context, tree: String) {
        // The notes folder and the Audiobooks folder keep their own access when it's the same folder.
        val p = prefs(context)
        if (tree == p.getString("notes_folder_tree", null) || tree == p.getString("books_folder", null)) return
        runCatching { context.contentResolver.releasePersistableUriPermission(Uri.parse(tree), FLAGS) }
    }

    private fun root(tree: Uri): Uri = DocumentsContract.buildDocumentUriUsingTree(tree, DocumentsContract.getTreeDocumentId(tree))

    private fun folderName(context: Context, tree: Uri): String = runCatching {
        context.contentResolver.query(root(tree), arrayOf(DocumentsContract.Document.COLUMN_DISPLAY_NAME), null, null, null)
            ?.use { c -> if (c.moveToFirst()) c.getString(0) else null }
    }.getOrNull() ?: "Chosen folder"

    private fun children(context: Context, tree: Uri): Map<String, Uri> {
        val list = DocumentsContract.buildChildDocumentsUriUsingTree(tree, DocumentsContract.getTreeDocumentId(tree))
        val out = mutableMapOf<String, Uri>()
        context.contentResolver.query(
            list,
            arrayOf(DocumentsContract.Document.COLUMN_DOCUMENT_ID, DocumentsContract.Document.COLUMN_DISPLAY_NAME),
            null, null, null,
        )?.use { c ->
            while (c.moveToNext()) {
                val id = c.getString(0) ?: continue
                out[c.getString(1) ?: continue] = DocumentsContract.buildDocumentUriUsingTree(tree, id)
            }
        } ?: throw java.io.IOException("the folder couldn't be listed")
        return out
    }
}
