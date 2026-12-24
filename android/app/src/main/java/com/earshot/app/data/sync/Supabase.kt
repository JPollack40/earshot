package com.earshot.app.data.sync

import androidx.core.content.edit
import android.content.Context
import com.earshot.app.BuildConfig
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import org.json.JSONArray
import org.json.JSONObject
import java.io.IOException
import java.net.HttpURLConnection
import java.net.URL

/** The signed-in account, or null. */
data class Session(val email: String, val userId: String)

/**
 * A request Supabase refused, with its HTTP status and message. [errorCode] is Supabase's
 * `error_code` (or the older `error` field) when the answer had one (row 26, A10).
 */
class SupabaseException(val status: Int, message: String, val errorCode: String? = null) : IOException(message)

/**
 * Minimal Supabase client over plain HTTPS: password sign-in (Supabase Auth) and the Data API
 * (PostgREST). Tokens are kept in the app's private preferences; the password never is.
 * Project URL and publishable key come from BuildConfig (android/local.properties).
 */
class Supabase(context: Context) {
    private val prefs = context.getSharedPreferences("sync_auth", Context.MODE_PRIVATE)
    private val base = BuildConfig.SUPABASE_URL.trimEnd('/')
    private val key = BuildConfig.SUPABASE_KEY
    private val refreshLock = Mutex()

    val configured: Boolean get() = base.isNotBlank() && key.isNotBlank()

    private val _session = MutableStateFlow(loadSession())
    val session: StateFlow<Session?> = _session.asStateFlow()

    private fun loadSession(): Session? {
        val email = prefs.getString("email", null) ?: return null
        val user = prefs.getString("user_id", null) ?: return null
        if (prefs.getString("refresh_token", null) == null) return null
        return Session(email, user)
    }

    // ---- Auth ----

    suspend fun signIn(email: String, password: String): Session = withContext(Dispatchers.IO) {
        val body = JSONObject().put("email", email.trim()).put("password", password)
        val res = request("POST", "/auth/v1/token?grant_type=password", body.toString(), auth = false)
        saveTokens(JSONObject(res), email.trim())
        notice.edit { remove(KEY_ENDED_AT) }
        _sessionEndedAt.value = 0L
        requireNotNull(_session.value)
    }

    /** Signs this phone out (her choice): clears the tokens and any "session ended" notice. */
    fun signOut() {
        prefs.edit { clear() }
        notice.edit { remove(KEY_ENDED_AT) }
        _sessionEndedAt.value = 0L
        _session.value = null
    }

    // Row 26 (A10): when the server ended the session by itself, Settings > Sync says so (until the
    // next sign-in). Kept apart from the tokens, which a sign-out clears.
    private val notice = context.getSharedPreferences("sync_notice", Context.MODE_PRIVATE)
    private val _sessionEndedAt = MutableStateFlow(notice.getLong(KEY_ENDED_AT, 0L))

    /** When the server last ended this phone's session by itself (wall clock ms), or 0. */
    val sessionEndedAt: StateFlow<Long> = _sessionEndedAt.asStateFlow()

    /** The server said the session is gone: sign out, and remember to tell her. */
    private fun sessionEnded() {
        val now = System.currentTimeMillis()
        prefs.edit { clear() }
        notice.edit { putLong(KEY_ENDED_AT, now) }
        _sessionEndedAt.value = now
        _session.value = null
    }

    /**
     * Row 30 (I3): checks [current] by signing in with it again (so someone holding an unlocked phone
     * can't change it), then saves [next]. The phone stays signed in; other devices stay signed in too.
     */
    suspend fun changePassword(current: String, next: String) = withContext(Dispatchers.IO) {
        val email = _session.value?.email ?: throw SupabaseException(401, "Not signed in")
        val body = JSONObject().put("email", email).put("password", current)
        val res = try {
            request("POST", "/auth/v1/token?grant_type=password", body.toString(), auth = false)
        } catch (e: SupabaseException) {
            if (e.status == 400) throw SupabaseException(400, "Your current password isn't right.")
            throw e
        }
        saveTokens(JSONObject(res), email)
        authed("PUT", "/auth/v1/user", JSONObject().put("password", next).toString(), null)
        Unit
    }

    private fun saveTokens(o: JSONObject, email: String? = null) {
        val user = o.optJSONObject("user")
        val expiresIn = o.optLong("expires_in", 3600)
        prefs.edit()
            .putString("access_token", o.getString("access_token"))
            .putString("refresh_token", o.getString("refresh_token"))
            .putLong("expires_at", System.currentTimeMillis() + expiresIn * 1000)
            .apply {
                if (email != null) putString("email", email)
                if (user != null) putString("user_id", user.optString("id"))
            }
            .apply()
        _session.value = loadSession()
    }

    /** A valid access token, refreshed when it's about to expire. Throws if signed out. */
    private suspend fun accessToken(forceRefresh: Boolean = false): String = refreshLock.withLock {
        val token = prefs.getString("access_token", null)
        val expiresAt = prefs.getLong("expires_at", 0)
        if (token != null && !forceRefresh && System.currentTimeMillis() < expiresAt - 60_000) return token
        val refresh = prefs.getString("refresh_token", null) ?: throw SupabaseException(401, "Not signed in")
        try {
            val res = request("POST", "/auth/v1/token?grant_type=refresh_token", JSONObject().put("refresh_token", refresh).toString(), auth = false)
            saveTokens(JSONObject(res))
        } catch (e: SupabaseException) {
            // Row 26 (A10): only a real "session ended" answer signs out. A rate limit (429), a server
            // error or anything else keeps her signed in; the next sync tries again.
            if (AuthErrors.endsSession(e.status, e.errorCode, e.message)) {
                android.util.Log.w("Earshot", "Sync: the server ended this session (${e.status} ${e.errorCode ?: e.message}), signing out")
                sessionEnded()
            } else {
                android.util.Log.w("Earshot", "Sync: sign-in refresh failed (${e.status} ${e.message}), staying signed in")
            }
            throw e
        }
        prefs.getString("access_token", null) ?: throw SupabaseException(401, "Not signed in")
    }

    // ---- Data API ----

    /** GET /rest/v1/[path] as the signed-in user; returns the JSON array. */
    suspend fun select(path: String): JSONArray = withContext(Dispatchers.IO) {
        JSONArray(authed("GET", "/rest/v1/$path", null, null))
    }

    /**
     * Phase 16: GET /rest/v1/[path] with only the publishable key (no sign-in needed), for tables that
     * anyone may read, such as app_config.
     */
    suspend fun selectPublic(path: String): JSONArray = withContext(Dispatchers.IO) {
        JSONArray(request("GET", "/rest/v1/$path", null, auth = false, readTimeoutMs = 15_000))
    }

    /** Phase 16: adds [rows] to [table], skipping any that already exist (matched on [onConflict]). */
    suspend fun insertNew(table: String, onConflict: String, rows: JSONArray) = withContext(Dispatchers.IO) {
        if (rows.length() == 0) return@withContext
        authed("POST", "/rest/v1/$table?on_conflict=$onConflict", rows.toString(), "resolution=ignore-duplicates,return=minimal")
    }

    /** Inserts or updates [rows] in [table], matching on [onConflict] columns. */
    suspend fun upsert(table: String, onConflict: String, rows: JSONArray) = withContext(Dispatchers.IO) {
        if (rows.length() == 0) return@withContext
        authed("POST", "/rest/v1/$table?on_conflict=$onConflict", rows.toString(), "resolution=merge-duplicates,return=minimal")
    }

    /** Deletes the rows matching [path] (table plus filters, e.g. "browse_hidden?feed_url=eq.x"). */
    suspend fun delete(path: String) = withContext(Dispatchers.IO) {
        authed("DELETE", "/rest/v1/$path", null, "return=minimal")
    }

    /** Calls the Data API's RPC endpoint (a Postgres function); returns the JSON text. */
    suspend fun rpc(name: String, args: JSONObject): String = withContext(Dispatchers.IO) {
        authed("POST", "/rest/v1/rpc/$name", args.toString(), null)
    }

    /**
     * Calls an Edge Function (POST, JSON) as the signed-in user and returns its JSON answer.
     * [readTimeoutMs] allows for slow functions (transcribing takes a minute or two).
     */
    suspend fun function(name: String, body: JSONObject, readTimeoutMs: Int = 60_000): JSONObject = withContext(Dispatchers.IO) {
        JSONObject(authed("POST", "/functions/v1/$name", body.toString(), null, readTimeoutMs))
    }

    /** Like [function], for a function that takes a file: [bytes] go up as they are, as [type]. [query] is "a=b&c=d". */
    suspend fun functionWithFile(name: String, query: String, type: String, bytes: ByteArray, readTimeoutMs: Int): JSONObject =
        withContext(Dispatchers.IO) {
            JSONObject(authedBytes("POST", "/functions/v1/$name?$query", bytes, type, null, readTimeoutMs).asText())
        }

    /** Like [function], for a function that answers with a file: its bytes as they are. */
    suspend fun functionForFile(name: String, body: JSONObject, readTimeoutMs: Int): ByteArray = withContext(Dispatchers.IO) {
        authedBytes("POST", "/functions/v1/$name", body.toString().toByteArray(), JSON_TYPE, null, readTimeoutMs)
    }

    private suspend fun authed(method: String, path: String, body: String?, prefer: String?, readTimeoutMs: Int = 60_000): String =
        authedBytes(method, path, body?.toByteArray(), JSON_TYPE, prefer, readTimeoutMs).asText()

    /** An answer as text; an empty one (nothing to return) reads as an empty list. */
    private fun ByteArray.asText(): String = String(this).ifBlank { "[]" }

    private suspend fun authedBytes(method: String, path: String, body: ByteArray?, type: String, prefer: String?, readTimeoutMs: Int): ByteArray {
        return try {
            requestBytes(method, path, body, type, auth = true, token = accessToken(), prefer = prefer, readTimeoutMs = readTimeoutMs)
        } catch (e: SupabaseException) {
            if (e.status != 401) throw e
            requestBytes(method, path, body, type, auth = true, token = accessToken(forceRefresh = true), prefer = prefer, readTimeoutMs = readTimeoutMs)
        }
    }

    private fun request(
        method: String,
        path: String,
        body: String?,
        auth: Boolean,
        token: String? = null,
        prefer: String? = null,
        readTimeoutMs: Int = 60_000,
    ): String = requestBytes(method, path, body?.toByteArray(), JSON_TYPE, auth, token, prefer, readTimeoutMs).asText()

    private fun requestBytes(
        method: String,
        path: String,
        body: ByteArray?,
        type: String,
        auth: Boolean,
        token: String?,
        prefer: String?,
        readTimeoutMs: Int,
    ): ByteArray {
        if (!configured) throw IOException("Sync isn't set up in this build (no Supabase URL/key)")
        val conn = URL(base + path).openConnection() as HttpURLConnection
        try {
            conn.requestMethod = method
            conn.connectTimeout = 15_000
            conn.readTimeout = readTimeoutMs
            conn.setRequestProperty("apikey", key)
            conn.setRequestProperty("Accept", "application/json")
            if (auth && token != null) conn.setRequestProperty("Authorization", "Bearer $token")
            if (prefer != null) conn.setRequestProperty("Prefer", prefer)
            if (body != null) {
                conn.doOutput = true
                conn.setRequestProperty("Content-Type", type)
                conn.outputStream.use { it.write(body) }
            }
            val code = conn.responseCode
            val stream = if (code in 200..299) conn.inputStream else conn.errorStream
            val answer = stream?.use { it.readBytes() } ?: ByteArray(0)
            if (code !in 200..299) {
                val text = String(answer)
                val json = runCatching { JSONObject(text) }.getOrNull()
                val msg = json?.let {
                    it.optString("msg").ifBlank { it.optString("message") }.ifBlank { it.optString("error_description") }
                        .ifBlank { it.optString("error") }
                }?.ifBlank { null } ?: "HTTP $code"
                val errorCode = json?.let { it.optString("error_code").ifBlank { it.optString("error") } }?.ifBlank { null }
                throw SupabaseException(code, msg, errorCode)
            }
            return answer
        } finally {
            conn.disconnect()
        }
    }

    private companion object {
        const val JSON_TYPE = "application/json"
        const val KEY_ENDED_AT = "session_ended_at"
    }
}
