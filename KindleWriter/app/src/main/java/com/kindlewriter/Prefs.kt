package com.kindlewriter

import android.content.Context
import android.content.SharedPreferences

/**
 * Save settings that survive app restarts: GitHub token, Google Apps Script URL,
 * the chosen save destination, and the gist each document title was last saved to.
 */
object Prefs {
    const val TARGET_GIST = "gist"
    const val TARGET_GOOGLE = "google"
    const val TARGET_BOTH = "both"

    private const val KEY_TOKEN = "gist_token"
    private const val KEY_SCRIPT_URL = "google_script_url"
    private const val KEY_TARGET = "save_target"
    private const val KEY_GIST_PREFIX = "gist_id:"

    @Volatile private var sp: SharedPreferences? = null

    @Volatile var gistToken: String? = null
        set(value) { field = value?.trim()?.ifEmpty { null }; put(KEY_TOKEN, field) }

    @Volatile var googleScriptUrl: String? = null
        set(value) { field = value?.trim()?.ifEmpty { null }; put(KEY_SCRIPT_URL, field) }

    /** Where Save / Ctrl+S goes when both destinations are configured. */
    @Volatile var saveTarget: String = TARGET_GIST
        set(value) {
            if (!isValidTarget(value)) return
            field = value
            put(KEY_TARGET, value)
        }

    fun init(context: Context) {
        val prefs = context.applicationContext.getSharedPreferences("kindle_writer", Context.MODE_PRIVATE)
        gistToken = prefs.getString(KEY_TOKEN, null)
        googleScriptUrl = prefs.getString(KEY_SCRIPT_URL, null)
        saveTarget = prefs.getString(KEY_TARGET, null) ?: TARGET_GIST
        sp = prefs
    }

    fun isValidTarget(target: String?) =
        target == TARGET_GIST || target == TARGET_GOOGLE || target == TARGET_BOTH

    val hasGist: Boolean get() = !gistToken.isNullOrEmpty()
    val hasGoogle: Boolean get() = !googleScriptUrl.isNullOrEmpty()

    /** The gist a document with this title was last saved to, if any. */
    fun gistIdFor(title: String): String? = sp?.getString(KEY_GIST_PREFIX + title, null)

    fun setGistIdFor(title: String, gistId: String?) = put(KEY_GIST_PREFIX + title, gistId)

    private fun put(key: String, value: String?) {
        val editor = sp?.edit() ?: return
        if (value == null) editor.remove(key) else editor.putString(key, value)
        editor.apply()
    }
}
