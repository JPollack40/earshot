package com.earshot.app.data.notes

import org.json.JSONObject
import java.security.MessageDigest

/**
 * Row 38 (H6): the notes folder's pure rules, unit-tested in NotesFilesTest. File names, and which files
 * to write, rename or remove, given what was written last time.
 */
object NotesFiles {
    private const val MAX_NAME = 140 // characters before ".md"; well under the 255-byte limit of most file systems

    /**
     * "<Podcast> - <Episode>.md", safe on every file system Android writes to (FAT on SD cards included):
     * no `\ / : * ? " < > |` or control characters, no leading dots, no trailing dots or spaces.
     * Letters from every language and emoji are kept.
     */
    fun fileName(podcast: String, episode: String): String {
        val p = clean(podcast).ifEmpty { "Podcast" }
        val e = clean(episode).ifEmpty { "Episode" }
        var base = "$p - $e"
        if (base.length > MAX_NAME) {
            base = base.take(MAX_NAME)
            // don't leave half of a surrogate pair (an emoji) at the end
            if (base.isNotEmpty() && Character.isHighSurrogate(base.last())) base = base.dropLast(1)
            base = base.trimEnd(' ', '.', '-')
        }
        return "$base.md"
    }

    private fun clean(s: String): String = s
        .replace(':', '-')
        .replace(Regex("[\\\\/*?\"<>|\\p{Cntrl}]"), " ")
        .replace(Regex("\\s+"), " ")
        .trim()
        .trimStart('.', ' ')
        .trimEnd('.', ' ')

    fun hash(text: String): String =
        MessageDigest.getInstance("SHA-256").digest(text.toByteArray(Charsets.UTF_8)).joinToString("") { "%02x".format(it) }.take(32)

    /** What was written for one episode last time. [doc] is the file's document address in the folder. */
    data class Written(val name: String, val hash: String, val doc: String?)

    /** One episode's current notes. */
    data class Note(val episodeId: String, val name: String, val markdown: String)

    data class Write(
        val episodeId: String,
        val name: String,
        val markdown: String,
        val hash: String,
        /** The file to overwrite (same name as last time), if known. */
        val doc: String?,
    )

    data class Plan(
        val writes: List<Write>,
        /** Files to remove: the episode's bookmarks are all gone, or its file was renamed. */
        val deletes: List<String>,
        /** Episodes whose file is now gone (drop them from the record). */
        val dropped: List<String>,
    )

    /**
     * What to do now. Two episodes with the same name (two "Trailer"s of one show) get " (2)", " (3)" in a
     * stable order. Unchanged files are left alone, so a run with nothing new writes nothing.
     */
    fun plan(notes: List<Note>, previous: Map<String, Written>): Plan {
        val named = uniqueNames(notes)
        val writes = mutableListOf<Write>()
        val deletes = mutableListOf<String>()
        for (n in named) {
            val h = hash(n.markdown)
            val before = previous[n.episodeId]
            when {
                before == null -> writes += Write(n.episodeId, n.name, n.markdown, h, null)
                before.name != n.name -> {
                    before.doc?.let { deletes += it }
                    writes += Write(n.episodeId, n.name, n.markdown, h, null)
                }
                before.hash != h || before.doc == null -> writes += Write(n.episodeId, n.name, n.markdown, h, before.doc)
            }
        }
        val current = named.map { it.episodeId }.toSet()
        val dropped = previous.keys.filter { it !in current }
        for (id in dropped) previous[id]?.doc?.let { deletes += it }
        return Plan(writes, deletes, dropped)
    }

    private fun uniqueNames(notes: List<Note>): List<Note> {
        val out = mutableListOf<Note>()
        for ((_, group) in notes.groupBy { it.name.lowercase() }) {
            if (group.size == 1) {
                out += group
                continue
            }
            group.sortedBy { it.episodeId }.forEachIndexed { i, n ->
                out += if (i == 0) n else n.copy(name = n.name.removeSuffix(".md") + " (${i + 1}).md")
            }
        }
        return out
    }

    // ---- the record of what was written, kept in the app's own files ----

    fun encode(folder: String, written: Map<String, Written>): String {
        val files = JSONObject()
        for ((id, w) in written) {
            files.put(id, JSONObject().put("name", w.name).put("hash", w.hash).put("doc", w.doc ?: JSONObject.NULL))
        }
        return JSONObject().put("folder", folder).put("files", files).toString()
    }

    /** The record for [folder]; empty when there is none or it was for another folder (so all is written again). */
    fun decode(json: String?, folder: String): Map<String, Written> {
        if (json.isNullOrBlank()) return emptyMap()
        return runCatching {
            val o = JSONObject(json)
            if (o.optString("folder") != folder) return emptyMap()
            val files = o.optJSONObject("files") ?: return emptyMap()
            files.keys().asSequence().associateWith { id ->
                val f = files.getJSONObject(id)
                Written(f.optString("name"), f.optString("hash"), if (f.isNull("doc")) null else f.optString("doc"))
            }
        }.getOrDefault(emptyMap())
    }
}
