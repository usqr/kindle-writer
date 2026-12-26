package com.kindlewriter

import org.json.JSONObject
import java.io.FileNotFoundException
import java.net.HttpURLConnection
import java.net.URL

/** The one place documents are saved from: Save button, Ctrl+S and /api/save all use it. */
object Saver {

    data class Result(
        val target: String,
        val ok: Boolean,
        val message: String,
        val url: String? = null,
        val gistId: String? = null
    )

    /** Called (on a background thread) with progress and result text for the UI. */
    @Volatile var onStatus: ((String) -> Unit)? = null

    /**
     * Destinations a save goes to. An explicit [requested] target wins; otherwise the
     * saved choice is used when both are configured, else whichever one is configured.
     */
    fun resolveTargets(requested: String? = null): List<String> {
        val target = when {
            Prefs.isValidTarget(requested) -> requested
            Prefs.hasGist && Prefs.hasGoogle -> Prefs.saveTarget
            Prefs.hasGist -> Prefs.TARGET_GIST
            Prefs.hasGoogle -> Prefs.TARGET_GOOGLE
            else -> return emptyList()
        }
        return if (target == Prefs.TARGET_BOTH) listOf(Prefs.TARGET_GIST, Prefs.TARGET_GOOGLE)
        else listOf(target!!)
    }

    fun saveAsync(requested: String? = null) {
        Thread { save(requested) }.start()
    }

    /** Blocking; call off the main thread. */
    fun save(requested: String? = null): List<Result> {
        val targets = resolveTargets(requested)
        if (targets.isEmpty()) {
            val result = Result("none", false, "Set up GitHub or Google Docs in Settings first")
            onStatus?.invoke(result.message)
            return listOf(result)
        }
        onStatus?.invoke("Saving to " + targets.joinToString(" and ") { label(it) } + "...")
        val results = targets.map { if (it == Prefs.TARGET_GOOGLE) saveToGoogle() else saveToGist() }
        onStatus?.invoke(results.joinToString("\n") { it.message })
        return results
    }

    private fun label(target: String) = if (target == Prefs.TARGET_GOOGLE) "Google Docs" else "GitHub Gist"

    private fun saveToGist(): Result {
        val target = Prefs.TARGET_GIST
        val token = Prefs.gistToken
        if (token.isNullOrEmpty()) return Result(target, false, "Enter GitHub token in Settings")
        return try {
            val snap = WriterState.snapshot()
            val title = snap["title"] as String
            val text = snap["text"] as String
            val knownId = snap["gist_id"] as String? ?: Prefs.gistIdFor(title)

            val payload = JSONObject().apply {
                put("description", "Kindle Writer: $title")
                put("public", false)
                put("files", JSONObject().put("$title.md", JSONObject().put("content", text.ifEmpty { "(empty)" })))
            }.toString()

            val resp = try {
                sendGist(token, knownId, payload)
            } catch (e: FileNotFoundException) {
                // The remembered gist was deleted: create a new one instead.
                if (knownId == null) throw e
                sendGist(token, null, payload)
            }
            val id = resp.getString("id")
            val url = resp.getString("html_url")
            WriterState.gistId = id
            Prefs.setGistIdFor(title, id)
            Result(target, true, "Saved to GitHub Gist: $url", url, id)
        } catch (e: Exception) {
            Result(target, false, "GitHub save failed: ${e.message ?: "Unknown error"}")
        }
    }

    private fun sendGist(token: String, gistId: String?, payload: String): JSONObject {
        val url = if (gistId != null) "https://api.github.com/gists/$gistId" else "https://api.github.com/gists"
        val conn = (URL(url).openConnection() as HttpURLConnection).apply {
            requestMethod = if (gistId != null) "PATCH" else "POST"
            setRequestProperty("Authorization", "token $token")
            setRequestProperty("Content-Type", "application/json")
            doOutput = true; connectTimeout = 10000; readTimeout = 10000
        }
        conn.outputStream.use { it.write(payload.toByteArray()) }
        return JSONObject(conn.inputStream.bufferedReader().use { it.readText() })
    }

    private fun saveToGoogle(): Result {
        val target = Prefs.TARGET_GOOGLE
        val scriptUrl = Prefs.googleScriptUrl
        if (scriptUrl.isNullOrEmpty()) return Result(target, false, "Enter Google Apps Script URL in Settings")
        return try {
            val snap = WriterState.snapshot()
            val payload = JSONObject().apply {
                put("title", snap["title"])
                put("text", snap["text"])
            }
            val conn = (URL(scriptUrl).openConnection() as HttpURLConnection).apply {
                requestMethod = "POST"
                setRequestProperty("Content-Type", "application/json")
                doOutput = true; connectTimeout = 15000; readTimeout = 15000
                instanceFollowRedirects = true
            }
            conn.outputStream.use { it.write(payload.toString().toByteArray()) }
            // Google Apps Script redirects — reading the response code follows it
            val code = conn.responseCode
            if (code !in 200..399) return Result(target, false, "Google Docs save failed: HTTP $code")

            // The script answers with JSON {ok, url} or {ok:false, error}; anything else is treated as before.
            val body = try { conn.inputStream.bufferedReader().use { it.readText() } } catch (_: Exception) { "" }
            val json = try { JSONObject(body) } catch (_: Exception) { null }
            if (json != null && json.has("ok") && !json.optBoolean("ok")) {
                return Result(target, false, "Google Docs save failed: ${json.optString("error", "Unknown error")}")
            }
            val docUrl = json?.optString("url", "")?.ifEmpty { null }
            Result(target, true, "Saved to Google Docs" + (if (docUrl != null) ": $docUrl" else "!"), docUrl)
        } catch (e: Exception) {
            Result(target, false, "Google Docs save failed: ${e.message ?: "Unknown error"}")
        }
    }
}
