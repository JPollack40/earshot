package com.earshot.app.data.net

import com.earshot.app.BuildConfig
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.io.IOException
import java.net.HttpURLConnection
import java.net.URL

object Http {
    /** Sent by downloads, feed fetches and (row 26, A5) streaming. Carries the app's real version. */
    val USER_AGENT: String = "Earshot/${BuildConfig.VERSION_NAME} (Android; personal podcast player)"
    const val CONNECT_TIMEOUT_MS = 15_000
    const val READ_TIMEOUT_MS = 30_000

    /**
     * Opens a GET connection and follows redirects manually, including http -> https hops,
     * which HttpURLConnection will not follow on its own. Caller must disconnect().
     * Row 28 (K2): a 304 Not Modified (only ever sent for a conditional request) is returned as is;
     * the caller checks [HttpURLConnection.getResponseCode].
     */
    @Throws(IOException::class)
    fun open(url: String, maxRedirects: Int = 6, headers: Map<String, String> = emptyMap()): HttpURLConnection {
        var current = URL(url)
        for (attempt in 0..maxRedirects) {
            val conn = current.openConnection() as HttpURLConnection
            conn.instanceFollowRedirects = false
            conn.connectTimeout = CONNECT_TIMEOUT_MS
            conn.readTimeout = READ_TIMEOUT_MS
            conn.setRequestProperty("User-Agent", USER_AGENT)
            conn.setRequestProperty("Accept", "*/*")
            for ((k, v) in headers) conn.setRequestProperty(k, v)
            val code = conn.responseCode
            if (code == HttpURLConnection.HTTP_NOT_MODIFIED) return conn
            if (code in 300..399) {
                val location = conn.getHeaderField("Location")
                conn.disconnect()
                if (location.isNullOrBlank()) throw IOException("Redirect with no location from $current")
                current = URL(current, location)
                continue
            }
            if (code !in 200..299) {
                conn.disconnect()
                throw IOException("Server returned HTTP $code for $current")
            }
            return conn
        }
        throw IOException("Too many redirects for $url")
    }

    suspend fun getText(url: String, headers: Map<String, String> = emptyMap()): String = withContext(Dispatchers.IO) {
        val conn = open(url, headers = headers)
        try {
            conn.inputStream.bufferedReader().use { it.readText() }
        } finally {
            conn.disconnect()
        }
    }
}
