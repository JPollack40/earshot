package com.earshot.app.data.labs

import android.content.Context
import android.util.Log
import androidx.core.content.edit
import com.earshot.app.BuildConfig
import com.earshot.app.EarshotApp
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import org.json.JSONObject

/**
 * Row 39: Settings > Labs, Serena's trials. Both are off until she turns them on, and only she sees them:
 * the section shows on debug builds (her phone) and for an account in public.app_owners (the owner console's
 * list, 014_owner_console.sql; checked with is_owner() and remembered on the phone). A friend's phone never
 * shows it, and a lab that isn't visible is off whatever its switch says.
 *  - J2 [AD_QUESTIONS]: after an episode finishes, "You skipped 12:10 to 14:05. Was that an ad?"
 *  - J5 [LEVEL_MEMORY]: learns the speed / Smart Speed / Voice Boost she picks per output and show, and after a few
 *    weeks suggests a Car profile or a show's own settings.
 */
object Labs {
    const val AD_QUESTIONS = "lab_ad_questions"
    const val LEVEL_MEMORY = "lab_level_memory"
    private const val KEY_OWNER = "lab_owner"

    private fun prefs(context: Context) = context.getSharedPreferences("settings", Context.MODE_PRIVATE)

    private var owner: MutableStateFlow<Boolean>? = null
    private val flags = mutableMapOf<String, MutableStateFlow<Boolean>>()

    private fun ownerFlow(context: Context) = synchronized(this) {
        owner ?: MutableStateFlow(prefs(context).getBoolean(KEY_OWNER, false)).also { owner = it }
    }

    private fun flag(context: Context, key: String) = synchronized(this) {
        flags.getOrPut(key) { MutableStateFlow(prefs(context).getBoolean(key, false)) }
    }

    /** The account signed in here is an owner (last answer from the server). */
    fun owner(context: Context): StateFlow<Boolean> = ownerFlow(context).asStateFlow()

    /** Whether Settings shows the Labs section on this phone. */
    fun visible(context: Context): Boolean = visible(BuildConfig.DEBUG, ownerFlow(context).value)

    fun visible(debugBuild: Boolean, isOwner: Boolean): Boolean = debugBuild || isOwner

    /** The switch as set. */
    fun switch(context: Context, key: String): StateFlow<Boolean> = flag(context, key).asStateFlow()

    /** The lab is on: switched on, and the section is visible here. */
    fun on(context: Context, key: String): Boolean = flag(context, key).value && visible(context)

    fun set(context: Context, key: String, value: Boolean) {
        flag(context, key).value = value
        prefs(context).edit { putBoolean(key, value) }
    }

    /** Asks the server whether the signed-in account is an owner and remembers it. Signed out: not an owner. */
    suspend fun refreshOwner(app: EarshotApp) {
        val answer = if (!app.sync.canSync) false else try {
            isTrue(app.sync.supabase.rpc("is_owner", JSONObject()))
        } catch (e: kotlinx.coroutines.CancellationException) {
            throw e
        } catch (e: Exception) {
            Log.i("Earshot", "Labs: couldn't check the owner list (${e.message})")
            return // keep the last answer when offline
        }
        ownerFlow(app).value = answer
        prefs(app).edit { putBoolean(KEY_OWNER, answer) }
    }

    /** PostgREST returns a boolean function's answer as `true` / `false`. */
    fun isTrue(body: String): Boolean = body.trim().trim('"').equals("true", ignoreCase = true)
}
