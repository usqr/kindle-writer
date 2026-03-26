package com.kindlewriter

import android.accessibilityservice.AccessibilityServiceInfo
import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.content.Intent
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.provider.Settings
import android.view.KeyEvent
import android.view.View
import android.view.WindowManager
import android.view.accessibility.AccessibilityManager
import android.widget.Button
import android.widget.EditText
import android.widget.LinearLayout
import android.widget.TextView
import android.widget.Toast
import androidx.appcompat.app.AppCompatActivity
import java.io.BufferedReader
import java.io.InputStreamReader
import java.net.HttpURLConnection
import java.net.Inet4Address
import java.net.NetworkInterface
import java.net.URL
import org.json.JSONObject

class MainActivity : AppCompatActivity() {

    private lateinit var statusText: TextView
    private lateinit var urlText: TextView
    private lateinit var previewText: TextView
    private lateinit var wordCountText: TextView
    private lateinit var saveStatusText: TextView
    private lateinit var titleInput: EditText
    private lateinit var ghTokenInput: EditText
    private lateinit var googleScriptInput: EditText
    private lateinit var startButton: Button
    private var serverRunning = false

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContentView(R.layout.activity_main)

        window.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)

        statusText = findViewById(R.id.statusText)
        urlText = findViewById(R.id.urlText)
        previewText = findViewById(R.id.previewText)
        wordCountText = findViewById(R.id.wordCountText)
        saveStatusText = findViewById(R.id.saveStatusText)
        titleInput = findViewById(R.id.titleInput)
        ghTokenInput = findViewById(R.id.ghTokenInput)
        googleScriptInput = findViewById(R.id.googleScriptInput)
        startButton = findViewById(R.id.startButton)

        startButton.setOnClickListener { toggleServer() }
        findViewById<Button>(R.id.clearButton).setOnClickListener {
            WriterState.clear()
            titleInput.setText("untitled")
            updatePreview()
        }
        findViewById<Button>(R.id.saveButton).setOnClickListener { quickSave() }
        findViewById<Button>(R.id.saveGistButton).setOnClickListener { saveToGist() }
        findViewById<Button>(R.id.saveGoogleButton).setOnClickListener { saveToGoogle() }

        // Settings panel
        val setupPanel = findViewById<LinearLayout>(R.id.setupPanel)
        val scriptPreview = findViewById<TextView>(R.id.scriptPreview)
        scriptPreview.text = GOOGLE_APPS_SCRIPT

        findViewById<Button>(R.id.settingsButton).setOnClickListener {
            setupPanel.visibility = if (setupPanel.visibility == View.GONE) View.VISIBLE else View.GONE
        }
        findViewById<View>(R.id.closeSetupButton).setOnClickListener {
            setupPanel.visibility = View.GONE
        }
        findViewById<View>(R.id.githubTokenLink).setOnClickListener {
            startActivity(Intent(Intent.ACTION_VIEW, Uri.parse(
                "https://github.com/settings/tokens/new?scopes=gist&description=Kindle+Writer"
            )))
        }
        findViewById<View>(R.id.googleScriptLink).setOnClickListener {
            startActivity(Intent(Intent.ACTION_VIEW, Uri.parse("https://script.google.com/home/start")))
        }
        findViewById<View>(R.id.copyScriptButton).setOnClickListener {
            val clipboard = getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager
            clipboard.setPrimaryClip(ClipData.newPlainText("Google Apps Script", GOOGLE_APPS_SCRIPT))
            Toast.makeText(this, "Script copied to clipboard!", Toast.LENGTH_SHORT).show()
        }

        WriterState.onTextChanged = { runOnUiThread { updatePreview() } }

        if (!isAccessibilityEnabled()) {
            statusText.text = "Enable accessibility service for locked-screen typing"
        }
    }

    override fun onResume() {
        super.onResume()
        if (serverRunning) updateAccessibilityStatus()
    }

    override fun dispatchKeyEvent(event: KeyEvent): Boolean {
        if (!serverRunning || event.action != KeyEvent.ACTION_DOWN) return super.dispatchKeyEvent(event)
        if (titleInput.isFocused || ghTokenInput.isFocused || googleScriptInput.isFocused) return super.dispatchKeyEvent(event)

        val kc = event.keyCode
        if (kc in listOf(KeyEvent.KEYCODE_VOLUME_UP, KeyEvent.KEYCODE_VOLUME_DOWN,
                KeyEvent.KEYCODE_POWER, KeyEvent.KEYCODE_BACK,
                KeyEvent.KEYCODE_HOME, KeyEvent.KEYCODE_APP_SWITCH)) {
            return super.dispatchKeyEvent(event)
        }

        // Ctrl+S = save
        if (event.isCtrlPressed && kc == KeyEvent.KEYCODE_S) {
            quickSave()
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
                return super.dispatchKeyEvent(event)
            }
        }
        WriterState.processKey(key, event.isCtrlPressed)
        return true
    }

    private fun applySettings() {
        val ghToken = ghTokenInput.text.toString().trim()
        val scriptUrl = googleScriptInput.text.toString().trim()
        if (ghToken.isNotEmpty()) WriterState.gistToken = ghToken
        if (scriptUrl.isNotEmpty()) WriterState.googleScriptUrl = scriptUrl
    }

    private fun quickSave() {
        applySettings()
        when {
            !WriterState.gistToken.isNullOrEmpty() -> saveToGist()
            !WriterState.googleScriptUrl.isNullOrEmpty() -> saveToGoogle()
            else -> {
                saveStatusText.text = "Set up GitHub or Google Docs in Settings first"
                findViewById<LinearLayout>(R.id.setupPanel).visibility = View.VISIBLE
            }
        }
    }

    private fun saveToGist() {
        applySettings()
        val token = WriterState.gistToken
        if (token.isNullOrEmpty()) {
            saveStatusText.text = "Enter GitHub token in Settings"
            return
        }
        WriterState.title = titleInput.text.toString().ifEmpty { "untitled" }
        saveStatusText.text = "Saving to GitHub Gist..."

        Thread {
            try {
                val snap = WriterState.snapshot()
                val title = snap["title"] as String
                val text = snap["text"] as String
                val gistId = snap["gist_id"] as String?

                val payload = JSONObject().apply {
                    put("description", "Kindle Writer: $title")
                    put("public", false)
                    put("files", JSONObject().put("$title.md", JSONObject().put("content", text.ifEmpty { "(empty)" })))
                }

                val url = if (gistId != null) "https://api.github.com/gists/$gistId" else "https://api.github.com/gists"
                val method = if (gistId != null) "PATCH" else "POST"
                val conn = (URL(url).openConnection() as HttpURLConnection).apply {
                    requestMethod = method
                    setRequestProperty("Authorization", "token $token")
                    setRequestProperty("Content-Type", "application/json")
                    doOutput = true; connectTimeout = 10000; readTimeout = 10000
                }
                conn.outputStream.write(payload.toString().toByteArray())
                val resp = JSONObject(BufferedReader(InputStreamReader(conn.inputStream)).readText())
                WriterState.gistId = resp.getString("id")
                val gistUrl = resp.getString("html_url")

                runOnUiThread { saveStatusText.text = "Saved! $gistUrl" }
            } catch (e: Exception) {
                runOnUiThread { saveStatusText.text = "Save failed: ${e.message}" }
            }
        }.start()
    }

    private fun saveToGoogle() {
        applySettings()
        val scriptUrl = WriterState.googleScriptUrl
        if (scriptUrl.isNullOrEmpty()) {
            saveStatusText.text = "Enter Google Apps Script URL in Settings"
            return
        }
        WriterState.title = titleInput.text.toString().ifEmpty { "untitled" }
        saveStatusText.text = "Saving to Google Docs..."

        Thread {
            try {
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
                conn.outputStream.write(payload.toString().toByteArray())
                val code = conn.responseCode
                if (code in 200..399) {
                    runOnUiThread { saveStatusText.text = "Saved to Google Docs!" }
                } else {
                    runOnUiThread { saveStatusText.text = "Failed: HTTP $code" }
                }
            } catch (e: Exception) {
                runOnUiThread { saveStatusText.text = "Save failed: ${e.message}" }
            }
        }.start()
    }

    private fun toggleServer() {
        if (serverRunning) {
            stopService(Intent(this, WriterService::class.java))
            serverRunning = false
            WriterState.isActive = false
            startButton.text = "Start Writing"
            statusText.text = "Server stopped"
            urlText.text = ""
        } else {
            if (!isAccessibilityEnabled()) {
                Toast.makeText(this, "Enable Kindle Writer in Accessibility settings", Toast.LENGTH_LONG).show()
                startActivity(Intent(Settings.ACTION_ACCESSIBILITY_SETTINGS))
                return
            }

            applySettings()
            WriterState.title = titleInput.text.toString().ifEmpty { "untitled" }
            WriterState.isActive = true

            val serviceIntent = Intent(this, WriterService::class.java)
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
                startForegroundService(serviceIntent)
            } else {
                startService(serviceIntent)
            }
            serverRunning = true
            startButton.text = "Stop"

            val ip = getLocalIpAddress()
            statusText.text = "Running! Ctrl+S to save. Keyboard works with screen locked."
            urlText.text = "Kindle URL:\nhttp://$ip:3333/writer"

            titleInput.clearFocus()
            ghTokenInput.clearFocus()
            googleScriptInput.clearFocus()
            findViewById<android.view.View>(android.R.id.content).requestFocus()
        }
    }

    private fun isAccessibilityEnabled(): Boolean {
        val am = getSystemService(ACCESSIBILITY_SERVICE) as AccessibilityManager
        val enabled = am.getEnabledAccessibilityServiceList(AccessibilityServiceInfo.FEEDBACK_ALL_MASK)
        return enabled.any { it.resolveInfo.serviceInfo.name == KeyCaptureService::class.java.name }
    }

    private fun updateAccessibilityStatus() {
        if (isAccessibilityEnabled()) {
            statusText.text = "Running! Ctrl+S to save. Keyboard works with screen locked."
        } else {
            statusText.text = "Warning: Enable accessibility for locked-screen typing"
        }
    }

    private fun updatePreview() {
        val snap = WriterState.snapshot()
        val text = snap["text"] as String
        val cursor = snap["cursor"] as Int
        val words = text.split(Regex("\\s+")).count { it.isNotEmpty() }

        val previewStart = maxOf(0, cursor - 250)
        val previewEnd = minOf(text.length, cursor + 250)
        previewText.text = text.substring(previewStart, previewEnd).ifEmpty { "(empty - start typing)" }

        val lines = text.substring(0, cursor).split("\n")
        wordCountText.text = "L${lines.size} C${lines.last().length + 1} | $words words | ${text.length} chars"
    }

    private fun getLocalIpAddress(): String {
        try {
            val interfaces = NetworkInterface.getNetworkInterfaces()
            while (interfaces.hasMoreElements()) {
                val iface = interfaces.nextElement()
                if (iface.isLoopback || !iface.isUp) continue
                val addresses = iface.inetAddresses
                while (addresses.hasMoreElements()) {
                    val addr = addresses.nextElement()
                    if (addr is Inet4Address && !addr.isLoopbackAddress) return addr.hostAddress ?: "0.0.0.0"
                }
            }
        } catch (_: Exception) {}
        return "0.0.0.0"
    }

    override fun onDestroy() {
        WriterState.onTextChanged = null
        super.onDestroy()
    }

    companion object {
        const val GOOGLE_APPS_SCRIPT = """function doPost(e) {
  try {
    var data = JSON.parse(e.postData.contents);
    var title = data.title || "Kindle Writer";
    var text = data.text || "";
    var files = DriveApp.getFilesByName(title);
    var doc;
    if (files.hasNext()) {
      doc = DocumentApp.openById(files.next().getId());
      doc.getBody().clear();
    } else {
      doc = DocumentApp.create(title);
    }
    var body = doc.getBody();
    var paragraphs = text.split('\n');
    for (var i = 0; i < paragraphs.length; i++) {
      if (i === 0) {
        body.getParagraphs()[0].setText(paragraphs[i]);
      } else {
        body.appendParagraph(paragraphs[i]);
      }
    }
    doc.saveAndClose();
    return ContentService.createTextOutput(JSON.stringify({
      ok: true, url: doc.getUrl(), id: doc.getId()
    })).setMimeType(ContentService.MimeType.JSON);
  } catch (err) {
    return ContentService.createTextOutput(JSON.stringify({
      ok: false, error: err.toString()
    })).setMimeType(ContentService.MimeType.JSON);
  }
}"""
    }
}
