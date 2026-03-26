package com.kindlewriter

import android.accessibilityservice.AccessibilityService
import android.view.KeyEvent
import android.view.accessibility.AccessibilityEvent

/**
 * Accessibility service that captures BT keyboard input even when screen is locked.
 * User must enable this in Settings > Accessibility > Kindle Writer.
 */
class KeyCaptureService : AccessibilityService() {

    override fun onKeyEvent(event: KeyEvent): Boolean {
        // Only capture key DOWN events
        if (event.action != KeyEvent.ACTION_DOWN) return false

        // Don't capture volume, power, etc.
        val kc = event.keyCode
        if (kc == KeyEvent.KEYCODE_VOLUME_UP || kc == KeyEvent.KEYCODE_VOLUME_DOWN ||
            kc == KeyEvent.KEYCODE_POWER || kc == KeyEvent.KEYCODE_BACK ||
            kc == KeyEvent.KEYCODE_HOME || kc == KeyEvent.KEYCODE_APP_SWITCH) {
            return false
        }

        // Only capture when server is active
        if (!WriterState.isActive) return false

        // Ctrl+S = save (works with screen locked)
        if (event.isCtrlPressed && kc == KeyEvent.KEYCODE_S) {
            Thread {
                if (!WriterState.gistToken.isNullOrEmpty()) triggerGistSave()
                else if (!WriterState.googleScriptUrl.isNullOrEmpty()) triggerGoogleSave()
            }.start()
            return true
        }

        val key = when (kc) {
            KeyEvent.KEYCODE_DEL -> "Backspace"
            KeyEvent.KEYCODE_FORWARD_DEL -> "Delete"
            KeyEvent.KEYCODE_ENTER -> "Enter"
            KeyEvent.KEYCODE_TAB -> "Tab"
            KeyEvent.KEYCODE_DPAD_LEFT -> "ArrowLeft"
            KeyEvent.KEYCODE_DPAD_RIGHT -> "ArrowRight"
            KeyEvent.KEYCODE_DPAD_UP -> "ArrowUp"
            KeyEvent.KEYCODE_DPAD_DOWN -> "ArrowDown"
            KeyEvent.KEYCODE_MOVE_HOME -> "Home"
            KeyEvent.KEYCODE_MOVE_END -> "End"
            KeyEvent.KEYCODE_SPACE -> " "
            else -> {
                val char = event.unicodeChar.toChar()
                if (char.code > 31) {
                    WriterState.processKey(char.toString(), event.isCtrlPressed, event.isAltPressed)
                    return true
                }
                return false
            }
        }

        WriterState.processKey(key, event.isCtrlPressed)
        return true
    }

    private fun triggerGistSave() {
        try {
            val token = WriterState.gistToken ?: return
            val snap = WriterState.snapshot()
            val title = snap["title"] as String
            val text = snap["text"] as String
            val gistId = snap["gist_id"] as String?

            val payload = org.json.JSONObject().apply {
                put("description", "Kindle Writer: $title")
                put("public", false)
                put("files", org.json.JSONObject().put("$title.md", org.json.JSONObject().put("content", text.ifEmpty { "(empty)" })))
            }
            val url = if (gistId != null) "https://api.github.com/gists/$gistId" else "https://api.github.com/gists"
            val method = if (gistId != null) "PATCH" else "POST"
            val conn = (java.net.URL(url).openConnection() as java.net.HttpURLConnection).apply {
                requestMethod = method
                setRequestProperty("Authorization", "token $token")
                setRequestProperty("Content-Type", "application/json")
                doOutput = true; connectTimeout = 10000; readTimeout = 10000
            }
            conn.outputStream.write(payload.toString().toByteArray())
            val resp = org.json.JSONObject(java.io.BufferedReader(java.io.InputStreamReader(conn.inputStream)).readText())
            WriterState.gistId = resp.getString("id")
        } catch (_: Exception) {}
    }

    private fun triggerGoogleSave() {
        try {
            val scriptUrl = WriterState.googleScriptUrl ?: return
            val snap = WriterState.snapshot()
            val payload = org.json.JSONObject().apply {
                put("title", snap["title"])
                put("text", snap["text"])
            }
            val conn = (java.net.URL(scriptUrl).openConnection() as java.net.HttpURLConnection).apply {
                requestMethod = "POST"
                setRequestProperty("Content-Type", "application/json")
                doOutput = true; connectTimeout = 15000; readTimeout = 15000
                instanceFollowRedirects = true
            }
            conn.outputStream.write(payload.toString().toByteArray())
            conn.responseCode // trigger the request
        } catch (_: Exception) {}
    }

    override fun onAccessibilityEvent(event: AccessibilityEvent?) {}
    override fun onInterrupt() {}
}
