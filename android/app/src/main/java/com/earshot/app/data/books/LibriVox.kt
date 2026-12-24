package com.earshot.app.data.books

import com.earshot.app.data.net.Http
import kotlinx.coroutines.async
import kotlinx.coroutines.coroutineScope
import org.json.JSONObject
import java.io.IOException
import java.net.URLEncoder

/** One free audiobook from LibriVox. [feedUrl] is its own podcast feed, one episode per section. */
data class FreeBook(
    val id: String,
    val title: String,
    val author: String,
    val feedUrl: String,
    val coverUrl: String?,
    val language: String,
    val sections: Int,
    val totalMs: Long,
)

/**
 * LibriVox: public-domain books read by volunteers, free and without an account or key
 * (librivox.org/api/info). A book found here opens and is followed like any podcast.
 */
object LibriVox {
    private const val API = "https://librivox.org/api/feed/audiobooks"

    /** Books whose title has [query], then books by an author of that last name. */
    suspend fun search(query: String): List<FreeBook> = coroutineScope {
        val q = query.trim()
        if (q.isEmpty()) return@coroutineScope emptyList()
        val byTitle = async { runCatching { ask("title", q) } }
        // The author search goes by last name, so "Jane Austen" is asked as "Austen".
        val byAuthor = async { runCatching { ask("author", q.substringAfterLast(' ')) } }
        val title = byTitle.await()
        val author = byAuthor.await()
        if (title.isFailure && author.isFailure) throw title.exceptionOrNull()!!
        merge(q, title.getOrDefault(emptyList()), author.getOrDefault(emptyList()))
    }

    private suspend fun ask(field: String, value: String): List<FreeBook> {
        val v = URLEncoder.encode(value, "UTF-8")
        return try {
            parse(Http.getText("$API?$field=$v&format=json&coverart=1&limit=50"))
        } catch (e: IOException) {
            // LibriVox answers "not found" when nothing matches.
            if (e.message.orEmpty().startsWith("Server returned HTTP 404")) emptyList() else throw e
        }
    }

    /** Title matches first. With several words, an author match must have every word in the author's name. */
    fun merge(query: String, byTitle: List<FreeBook>, byAuthor: List<FreeBook>): List<FreeBook> {
        val words = query.lowercase().split(' ').filter { it.isNotBlank() }
        val authors = byAuthor.filter { b -> words.all { it in b.author.lowercase() } }
        return (byTitle + authors).distinctBy { it.id }
    }

    /** Reads the search answer; books without a feed (still being read) are left out. */
    fun parse(json: String): List<FreeBook> {
        val books = JSONObject(json).optJSONArray("books") ?: return emptyList()
        return (0 until books.length()).mapNotNull { i ->
            val o = books.optJSONObject(i) ?: return@mapNotNull null
            val feed = o.optString("url_rss").takeIf { it.startsWith("http") } ?: return@mapNotNull null
            val authors = o.optJSONArray("authors")
            FreeBook(
                id = o.optString("id"),
                title = o.optString("title").trim(),
                author = (0 until (authors?.length() ?: 0)).mapNotNull { authors?.optJSONObject(it) }
                    .joinToString(", ") { a -> (a.optString("first_name") + " " + a.optString("last_name")).trim() },
                feedUrl = feed,
                coverUrl = (o.optString("coverart_thumbnail").ifBlank { o.optString("coverart_jpg") }).takeIf { it.startsWith("http") },
                language = o.optString("language"),
                sections = o.optString("num_sections").toIntOrNull() ?: 0,
                totalMs = o.optLong("totaltimesecs") * 1000,
            )
        }
    }
}
