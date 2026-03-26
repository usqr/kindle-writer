package com.kindlewriter

import fi.iki.elonen.NanoHTTPD
import org.json.JSONObject
import java.io.BufferedReader
import java.io.InputStreamReader
import java.net.HttpURLConnection
import java.net.URL

class WriterServer(port: Int) : NanoHTTPD(port) {

    override fun serve(session: IHTTPSession): Response {
        val uri = session.uri ?: "/"
        val method = session.method
        val parms = session.parms ?: emptyMap()

        return when {
            method == Method.GET && (uri == "/" || uri == "/writer") -> serveHtml(KINDLE_PAGE)
            method == Method.GET && uri == "/api/text" -> handleText(parms)
            method == Method.POST && uri == "/api/keystroke" -> handleKeystroke(session)
            method == Method.POST && uri == "/api/batch" -> handleBatch(session)
            method == Method.POST && uri == "/api/config" -> handleConfig(session)
            method == Method.POST && uri == "/api/save" -> handleSave(session)
            method == Method.POST && uri == "/api/load" -> handleLoad(session)
            method == Method.POST && uri == "/api/new" -> handleNew()
            else -> newFixedLengthResponse(Response.Status.NOT_FOUND, "text/plain", "Not found")
        }
    }

    private fun readBody(session: IHTTPSession): String {
        val contentLength = session.headers["content-length"]?.toIntOrNull() ?: 0
        if (contentLength == 0) return "{}"
        val buf = ByteArray(contentLength)
        session.inputStream.read(buf, 0, contentLength)
        return String(buf)
    }

    /** Long polling: if ?v=N is provided and matches current version, block until change */
    private fun handleText(parms: Map<String, String>): Response {
        val clientVersion = parms["v"]?.toLongOrNull() ?: -1
        val snap = if (clientVersion >= 0 && clientVersion == WriterState.version) {
            WriterState.waitForChange(clientVersion, 25000)
        } else {
            WriterState.snapshot()
        }
        return serveJson(snap)
    }

    private fun handleKeystroke(session: IHTTPSession): Response {
        val json = JSONObject(readBody(session))
        WriterState.processKey(
            json.optString("key", ""),
            json.optBoolean("ctrl", false),
            json.optBoolean("alt", false)
        )
        return serveJson(mapOf("ok" to true))
    }

    private fun handleBatch(session: IHTTPSession): Response {
        val json = JSONObject(readBody(session))
        WriterState.insertBatch(json.optString("text", ""))
        return serveJson(mapOf("ok" to true))
    }

    private fun handleConfig(session: IHTTPSession): Response {
        val json = JSONObject(readBody(session))
        if (json.has("title")) WriterState.title = json.getString("title")
        if (json.has("gist_token") && json.optString("gist_token").isNotEmpty())
            WriterState.gistToken = json.getString("gist_token")
        if (json.has("gist_id")) WriterState.gistId = json.getString("gist_id")
        if (json.has("google_script_url") && json.optString("google_script_url").isNotEmpty())
            WriterState.googleScriptUrl = json.getString("google_script_url")
        return serveJson(mapOf("ok" to true))
    }

    private fun handleSave(session: IHTTPSession): Response {
        val json = try { JSONObject(readBody(session)) } catch (_: Exception) { JSONObject() }
        val target = json.optString("target", "gist")

        return when (target) {
            "google" -> saveToGoogle()
            else -> saveToGist()
        }
    }

    private fun saveToGist(): Response {
        val token = WriterState.gistToken ?: return serveJson(mapOf("ok" to false, "error" to "No GitHub token"))
        val snap = WriterState.snapshot()
        val title = snap["title"] as String
        val text = snap["text"] as String
        val gistId = snap["gist_id"] as String?

        val payload = JSONObject().apply {
            put("description", "Kindle Writer: $title")
            put("public", false)
            put("files", JSONObject().put("$title.md", JSONObject().put("content", text.ifEmpty { "(empty)" })))
        }

        return try {
            val url = if (gistId != null) "https://api.github.com/gists/$gistId" else "https://api.github.com/gists"
            val method = if (gistId != null) "PATCH" else "POST"
            val conn = (URL(url).openConnection() as HttpURLConnection).apply {
                requestMethod = method
                setRequestProperty("Authorization", "token $token")
                setRequestProperty("Content-Type", "application/json")
                doOutput = true; connectTimeout = 10000; readTimeout = 10000
            }
            conn.outputStream.write(payload.toString().toByteArray())
            val respJson = JSONObject(BufferedReader(InputStreamReader(conn.inputStream)).readText())
            WriterState.gistId = respJson.getString("id")
            serveJson(mapOf("ok" to true, "url" to respJson.getString("html_url"), "gist_id" to respJson.getString("id")))
        } catch (e: Exception) {
            serveJson(mapOf("ok" to false, "error" to (e.message ?: "Unknown error")))
        }
    }

    private fun saveToGoogle(): Response {
        val scriptUrl = WriterState.googleScriptUrl
            ?: return serveJson(mapOf("ok" to false, "error" to "No Google Apps Script URL"))
        val snap = WriterState.snapshot()

        val payload = JSONObject().apply {
            put("title", snap["title"])
            put("text", snap["text"])
        }

        return try {
            val conn = (URL(scriptUrl).openConnection() as HttpURLConnection).apply {
                requestMethod = "POST"
                setRequestProperty("Content-Type", "application/json")
                doOutput = true; connectTimeout = 15000; readTimeout = 15000
                instanceFollowRedirects = true
            }
            conn.outputStream.write(payload.toString().toByteArray())
            // Google Apps Script redirects — follow it
            val code = conn.responseCode
            if (code in 200..399) {
                val resp = try { BufferedReader(InputStreamReader(conn.inputStream)).readText() } catch (_: Exception) { "" }
                serveJson(mapOf("ok" to true, "message" to "Saved to Google Docs", "response" to resp))
            } else {
                serveJson(mapOf("ok" to false, "error" to "HTTP $code"))
            }
        } catch (e: Exception) {
            serveJson(mapOf("ok" to false, "error" to (e.message ?: "Unknown error")))
        }
    }

    private fun handleLoad(session: IHTTPSession): Response {
        val json = JSONObject(readBody(session))
        val gistId = json.optString("gist_id", "")
        if (gistId.isEmpty()) return serveJson(mapOf("ok" to false, "error" to "No gist_id"))

        val token = json.optString("gist_token", "").ifEmpty { WriterState.gistToken }
        if (token != null && token.isNotEmpty()) WriterState.gistToken = token

        return try {
            val conn = (URL("https://api.github.com/gists/$gistId").openConnection() as HttpURLConnection).apply {
                setRequestProperty("Accept", "application/vnd.github.v3+json")
                if (!token.isNullOrEmpty()) setRequestProperty("Authorization", "token $token")
                connectTimeout = 10000; readTimeout = 10000
            }
            val gist = JSONObject(BufferedReader(InputStreamReader(conn.inputStream)).readText())
            val files = gist.getJSONObject("files")
            val firstFile = files.keys().next()
            val content = files.getJSONObject(firstFile).getString("content")
            val fname = files.getJSONObject(firstFile).getString("filename")
            WriterState.title = if (fname.contains(".")) fname.substringBeforeLast(".") else fname
            WriterState.gistId = gistId
            WriterState.setText(content)
            serveJson(mapOf("ok" to true))
        } catch (e: Exception) {
            serveJson(mapOf("ok" to false, "error" to (e.message ?: "Unknown error")))
        }
    }

    private fun handleNew(): Response {
        WriterState.clear()
        return serveJson(mapOf("ok" to true))
    }

    private fun serveHtml(html: String): Response {
        return newFixedLengthResponse(Response.Status.OK, "text/html; charset=utf-8", html).apply {
            addHeader("Cache-Control", "no-cache")
        }
    }

    private fun serveJson(data: Map<String, Any?>): Response {
        return newFixedLengthResponse(Response.Status.OK, "application/json", JSONObject(data).toString()).apply {
            addHeader("Cache-Control", "no-cache")
        }
    }

    companion object {
        // Kindle page uses long polling: sends ?v=VERSION, server blocks until change
        // Only redraws the line around the cursor to minimize e-ink flicker
        const val KINDLE_PAGE = """<!DOCTYPE html>
<html>
<head>
<meta charset="utf-8">
<meta name="viewport" content="width=device-width,initial-scale=1">
<title>Writer</title>
<style>
*{margin:0;padding:0;box-sizing:border-box}
body{background:#fff;color:#000;font-family:serif;font-size:20px;line-height:1.5;padding:8px 12px}
#title{font-size:13px;color:#666;border-bottom:1px solid #999;padding-bottom:3px;margin-bottom:6px}
#text{white-space:pre-wrap;word-wrap:break-word;min-height:95vh}
#cursor{background:#000;color:#fff}
#status{position:fixed;bottom:0;left:0;right:0;background:#ddd;color:#444;font-size:10px;padding:1px 6px;border-top:1px solid #999}
</style>
</head>
<body>
<div id="title"></div>
<div id="text"></div>
<div id="status">...</div>
<script>
var v=-1;
var polling=false;
function poll(){
  if(polling)return;
  polling=true;
  var x=new XMLHttpRequest();
  x.open("GET","/api/text?v="+v,true);
  x.timeout=30000;
  x.onreadystatechange=function(){
    if(x.readyState==4){
      polling=false;
      if(x.status==200){
        try{
          var d=JSON.parse(x.responseText);
          if(d.version!=v){
            v=d.version;
            render(d);
          }
        }catch(e){}
      }
      setTimeout(poll,100);
    }
  };
  x.ontimeout=function(){polling=false;setTimeout(poll,100);};
  x.onerror=function(){polling=false;setTimeout(poll,2000);};
  x.send();
}
function render(d){
  var t=d.text||"";
  var c=d.cursor;
  var before=t.substring(0,c);
  var at=t.substring(c,c+1)||" ";
  var after=t.substring(c+1);
  document.getElementById("text").innerHTML=esc(before)+'<span id="cursor">'+esc(at)+'</span>'+esc(after);
  document.getElementById("title").innerText=d.title+(d.gist_id?" [saved]":"");
  var lines=t.substring(0,c).split("\n");
  var wc=t.split(/\s+/).filter(function(w){return w.length>0}).length;
  document.getElementById("status").innerText="L"+lines.length+" C"+(lines[lines.length-1].length+1)+" | "+wc+"w | "+t.length+"c";
}
function esc(s){var d=document.createElement("div");d.appendChild(document.createTextNode(s));return d.innerHTML;}
poll();
</script>
</body>
</html>"""
    }
}
