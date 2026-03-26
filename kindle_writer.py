#!/usr/bin/env python3
"""
Kindle Writer — turn your Kindle into a distraction-free typewriter.

Architecture:
  - /writer    → Kindle-facing page (polls for text, e-ink optimized)
  - /keyboard  → Mac-facing page (captures keystrokes, sends to server)
  - /api/*     → JSON API for text sync and Gist save
"""

import http.server
import json
import os
import threading
import time
import urllib.request
import urllib.parse
from urllib.parse import urlparse, parse_qs

PORT = 3333
HOST = "0.0.0.0"

# Shared state
state_lock = threading.Lock()
document = {
    "text": "",
    "cursor": 0,  # cursor position in text
    "version": 0,
    "title": "untitled",
    "gist_id": None,
    "gist_token": None,
}

# ─── Gist helpers ───

def save_to_gist():
    with state_lock:
        text = document["text"]
        title = document["title"]
        gist_id = document["gist_id"]
        token = document["gist_token"]

    if not token:
        return False, "No GitHub token configured"

    filename = f"{title}.md"
    payload = json.dumps({
        "description": f"Kindle Writer: {title}",
        "public": False,
        "files": {filename: {"content": text or "(empty)"}}
    }).encode()

    if gist_id:
        url = f"https://api.github.com/gists/{gist_id}"
        method = "PATCH"
    else:
        url = "https://api.github.com/gists"
        method = "POST"

    req = urllib.request.Request(url, data=payload, method=method, headers={
        "Authorization": f"token {token}",
        "Content-Type": "application/json",
        "Accept": "application/vnd.github.v3+json",
    })

    try:
        with urllib.request.urlopen(req, timeout=10) as resp:
            data = json.loads(resp.read())
            with state_lock:
                document["gist_id"] = data["id"]
            return True, data["html_url"]
    except Exception as e:
        return False, str(e)


# ─── Keystroke processing ───

def process_keystroke(key, ctrl=False, alt=False, shift=False):
    with state_lock:
        text = document["text"]
        cursor = document["cursor"]

        if ctrl and key == "a":
            document["cursor"] = 0
        elif ctrl and key == "e":
            # end of line
            nl = text.find("\n", cursor)
            document["cursor"] = nl if nl != -1 else len(text)
        elif ctrl and key == "k":
            # kill to end of line
            nl = text.find("\n", cursor)
            if nl == -1:
                nl = len(text)
            document["text"] = text[:cursor] + text[nl:]
        elif key == "Backspace":
            if cursor > 0:
                document["text"] = text[:cursor-1] + text[cursor:]
                document["cursor"] = cursor - 1
        elif key == "Delete":
            if cursor < len(text):
                document["text"] = text[:cursor] + text[cursor+1:]
        elif key == "ArrowLeft":
            if ctrl:
                # word left
                p = cursor - 1
                while p > 0 and text[p-1] == " ":
                    p -= 1
                while p > 0 and text[p-1] != " ":
                    p -= 1
                document["cursor"] = p
            else:
                document["cursor"] = max(0, cursor - 1)
        elif key == "ArrowRight":
            if ctrl:
                p = cursor
                while p < len(text) and text[p] != " ":
                    p += 1
                while p < len(text) and text[p] == " ":
                    p += 1
                document["cursor"] = p
            else:
                document["cursor"] = min(len(text), cursor + 1)
        elif key == "ArrowUp":
            # move to previous line
            line_start = text.rfind("\n", 0, cursor)
            if line_start == -1:
                document["cursor"] = 0
            else:
                col = cursor - line_start - 1
                prev_line_start = text.rfind("\n", 0, line_start)
                prev_line_start = prev_line_start + 1 if prev_line_start != -1 else 0
                prev_line_len = line_start - prev_line_start
                document["cursor"] = prev_line_start + min(col, prev_line_len)
        elif key == "ArrowDown":
            line_start = text.rfind("\n", 0, cursor)
            line_start = line_start + 1 if line_start != -1 else 0
            col = cursor - line_start
            next_nl = text.find("\n", cursor)
            if next_nl == -1:
                document["cursor"] = len(text)
            else:
                next_line_start = next_nl + 1
                next_nl2 = text.find("\n", next_line_start)
                next_line_len = (next_nl2 if next_nl2 != -1 else len(text)) - next_line_start
                document["cursor"] = next_line_start + min(col, next_line_len)
        elif key == "Home":
            line_start = text.rfind("\n", 0, cursor)
            document["cursor"] = line_start + 1 if line_start != -1 else 0
        elif key == "End":
            nl = text.find("\n", cursor)
            document["cursor"] = nl if nl != -1 else len(text)
        elif key == "Enter":
            document["text"] = text[:cursor] + "\n" + text[cursor:]
            document["cursor"] = cursor + 1
        elif key == "Tab":
            document["text"] = text[:cursor] + "    " + text[cursor:]
            document["cursor"] = cursor + 4
        elif len(key) == 1 and not ctrl and not alt:
            document["text"] = text[:cursor] + key + text[cursor:]
            document["cursor"] = cursor + 1

        document["version"] += 1


# ─── HTML Pages ───

KINDLE_PAGE = """<!DOCTYPE html>
<html>
<head>
<meta charset="utf-8">
<meta name="viewport" content="width=device-width,initial-scale=1">
<title>Writer</title>
<style>
*{margin:0;padding:0;box-sizing:border-box}
body{background:#fff;color:#000;font-family:serif;font-size:18px;line-height:1.6;padding:12px}
#title{font-size:14px;color:#666;border-bottom:1px solid #ccc;padding-bottom:4px;margin-bottom:8px}
#text{white-space:pre-wrap;word-wrap:break-word;min-height:90vh}
#cursor{background:#000;color:#fff;font-weight:bold}
#status{position:fixed;bottom:0;left:0;right:0;background:#eee;color:#666;font-size:11px;padding:2px 8px;border-top:1px solid #ccc}
</style>
</head>
<body>
<div id="title"></div>
<div id="text"></div>
<div id="status">connecting...</div>
<script>
var v=-1;
function poll(){
  var x=new XMLHttpRequest();
  x.open("GET","/api/text?v="+v,true);
  x.timeout=5000;
  x.onreadystatechange=function(){
    if(x.readyState==4&&x.status==200){
      try{
        var d=JSON.parse(x.responseText);
        if(d.version!=v){
          v=d.version;
          var t=d.text||"";
          var c=d.cursor;
          var before=t.substring(0,c);
          var at=t.substring(c,c+1)||" ";
          var after=t.substring(c+1);
          document.getElementById("text").innerHTML=esc(before)+'<span id="cursor">'+esc(at)+'</span>'+esc(after);
          document.getElementById("title").innerText=d.title+(d.gist_id?" [saved]":"");
          var lines=t.substring(0,c).split("\\n");
          var ln=lines.length;
          var col=lines[ln-1].length+1;
          var wc=t.split(/\\s+/).filter(function(w){return w.length>0}).length;
          document.getElementById("status").innerText="L"+ln+" C"+col+" | "+wc+" words | "+t.length+" chars";
        }
      }catch(e){}
    }
  };
  x.onerror=function(){};
  x.send();
}
function esc(s){
  var d=document.createElement("div");
  d.appendChild(document.createTextNode(s));
  return d.innerHTML;
}
setInterval(poll,2000);
poll();
</script>
</body>
</html>"""

KEYBOARD_PAGE = """<!DOCTYPE html>
<html>
<head>
<meta charset="utf-8">
<meta name="viewport" content="width=device-width,initial-scale=1,maximum-scale=1,user-scalable=no">
<title>Kindle Writer</title>
<link href="https://fonts.googleapis.com/css2?family=Newsreader:opsz,wght@6..72,300;6..72,400&family=Outfit:wght@300;400;500&display=swap" rel="stylesheet">
<style>
:root{
  --bg:#0d0b09;--surface:#17140f;--editor-bg:#12100d;
  --text:#d8cfc4;--text-dim:#8a7e72;--text-muted:#5a5048;
  --accent:#c4956a;--accent-glow:rgba(196,149,106,0.15);
  --border:#2a2520;--border-sub:#1f1c18;--green:#7a9a6a;
}
*{margin:0;padding:0;box-sizing:border-box}
body{background:var(--bg);color:var(--text);font-family:'Outfit',-apple-system,sans-serif;font-weight:300;font-size:14px;min-height:100vh;display:flex;flex-direction:column}
body::before{content:'';position:fixed;top:0;left:0;right:0;height:180px;background:linear-gradient(180deg,rgba(196,149,106,0.03) 0%,transparent 100%);pointer-events:none;z-index:0}
.wrap{max-width:640px;margin:0 auto;padding:20px 16px 60px;width:100%;position:relative;z-index:1;flex:1;display:flex;flex-direction:column}
.hdr{text-align:center;margin-bottom:24px}
.hdr h1{font-family:'Outfit',sans-serif;font-weight:300;font-size:12px;letter-spacing:0.35em;text-transform:uppercase;color:var(--text-dim)}
.hdr .rule{width:36px;height:1px;background:var(--accent);margin:8px auto 0;opacity:0.5}
#hidden-input{position:fixed;top:-100px;left:0;width:1px;height:1px;opacity:0.01;font-size:16px;z-index:-1}
.focus-btn{display:block;width:100%;padding:14px;margin-bottom:20px;background:transparent;border:1px solid var(--accent);color:var(--accent);font-family:'Outfit',sans-serif;font-weight:400;font-size:13px;letter-spacing:0.1em;cursor:pointer;transition:all 0.3s ease;text-transform:uppercase}
.focus-btn:active{background:var(--accent);color:var(--bg)}
.bar{display:flex;gap:8px;margin-bottom:16px;align-items:center}
.bar input[type=text]{flex:1;background:var(--surface);border:1px solid var(--border-sub);color:var(--text);font-family:'Outfit',sans-serif;font-weight:300;font-size:14px;padding:10px 12px;outline:none;transition:border-color 0.2s}
.bar input[type=text]:focus{border-color:var(--accent)}
.bar button{background:var(--surface);border:1px solid var(--border-sub);color:var(--text-dim);font-family:'Outfit',sans-serif;font-weight:400;font-size:11px;letter-spacing:0.06em;text-transform:uppercase;padding:10px 16px;cursor:pointer;transition:all 0.2s;white-space:nowrap}
.bar button:active{background:var(--border);color:var(--text)}
.bar button.save{border-color:var(--accent);color:var(--accent)}
.bar button.save:active{background:var(--accent);color:var(--bg)}
#editor{background:var(--editor-bg);border:1px solid var(--border-sub);padding:16px;min-height:45vh;font-family:'Newsreader',Georgia,serif;font-optical-sizing:auto;font-weight:300;font-size:17px;line-height:1.75;color:var(--text);white-space:pre-wrap;word-wrap:break-word;cursor:text;-webkit-tap-highlight-color:transparent;transition:border-color 0.3s,box-shadow 0.3s;flex:1}
#editor.focused{border-color:rgba(196,149,106,0.3);box-shadow:inset 0 0 80px rgba(196,149,106,0.02)}
#cursor-char{background:var(--accent);color:var(--bg);font-weight:400}
#status{font-size:11px;color:var(--text-muted);margin-top:10px;letter-spacing:0.02em}
#gist-url{font-size:11px;margin-top:4px;word-break:break-all}
#gist-url a{color:var(--accent);text-decoration:none;border-bottom:1px solid rgba(196,149,106,0.3)}
.settings{background:transparent;border:none;padding:0;margin-top:14px;border-top:1px solid var(--border-sub);padding-top:4px}
.settings summary{cursor:pointer;color:var(--text-muted);font-size:11px;letter-spacing:0.05em;padding:8px 0;list-style:none}
.settings summary::before{content:'\25b8  ';font-size:9px}
.settings[open] summary::before{content:'\25be  '}
.settings .inner{padding:8px 0;display:flex;flex-direction:column;gap:8px}
.settings input{background:var(--surface);border:1px solid var(--border-sub);color:var(--text);font-family:'Outfit',sans-serif;font-weight:300;padding:8px 10px;font-size:13px;width:100%;outline:none;transition:border-color 0.2s}
.settings input:focus{border-color:var(--accent)}
.settings label{color:var(--text-muted);font-size:10px;letter-spacing:0.03em}
.help{font-size:10px;color:var(--text-muted);margin-top:12px;line-height:1.8;letter-spacing:0.01em}
.help kbd{background:var(--surface);border:1px solid var(--border);padding:1px 5px;font-family:'Outfit',sans-serif;font-size:10px;color:var(--text-dim)}
.sbar{position:fixed;bottom:0;left:0;right:0;background:var(--surface);border-top:1px solid var(--border-sub);padding:5px 16px;font-size:10px;color:var(--text-muted);letter-spacing:0.04em;z-index:10}
</style>
</head>
<body>
<div class="wrap">
  <div class="hdr"><h1>Kindle Writer</h1><div class="rule"></div></div>

  <textarea id="hidden-input" autocomplete="off" autocorrect="off" autocapitalize="off" spellcheck="false"></textarea>

  <button class="focus-btn" onclick="focusInput()">Tap to begin writing</button>

  <div class="bar">
    <input type="text" id="title" placeholder="Title" value="untitled">
    <button class="save" onclick="saveGist()">Save</button>
    <button onclick="loadGist()">Load</button>
    <button onclick="newDoc()">New</button>
  </div>

  <div id="editor" onclick="focusInput()"></div>
  <div id="status"></div>
  <div id="gist-url"></div>

  <details class="settings">
  <summary>Settings</summary>
  <div class="inner">
    <label>GitHub token (gist scope)</label>
    <input type="password" id="gh-token" placeholder="ghp_..." onchange="setToken()">
    <label>Gist ID (load existing)</label>
    <input type="text" id="gist-id" placeholder="abc123...">
  </div>
  </details>

  <div class="help">
    <kbd>Ctrl+A</kbd> start <kbd>Ctrl+E</kbd> end <kbd>Ctrl+K</kbd> kill line <kbd>Ctrl+S</kbd> save <kbd>&uarr;&darr;&larr;&rarr;</kbd> nav
  </div>
</div>
<div class="sbar" id="sbar">ready</div>

<script>
var version = -1;
var hiddenInput = document.getElementById("hidden-input");
var editorEl = document.getElementById("editor");
var composing = false;

function focusInput() {
  hiddenInput.focus();
  editorEl.className = "focused";
  document.getElementById("status").innerText = "keyboard active";
}

function sendKey(key, ctrl, alt, shift) {
  var x = new XMLHttpRequest();
  x.open("POST", "/api/keystroke", true);
  x.setRequestHeader("Content-Type", "application/json");
  x.send(JSON.stringify({key:key, ctrl:!!ctrl, alt:!!alt, shift:!!shift}));
}

function sendBatch(text) {
  var x = new XMLHttpRequest();
  x.open("POST", "/api/batch", true);
  x.setRequestHeader("Content-Type", "application/json");
  x.send(JSON.stringify({text:text}));
}

function refreshDisplay() {
  var x = new XMLHttpRequest();
  x.open("GET", "/api/text", true);
  x.onreadystatechange = function() {
    if (x.readyState == 4 && x.status == 200) {
      var d = JSON.parse(x.responseText);
      version = d.version;
      var t = d.text || "";
      var c = d.cursor;
      var before = escHtml(t.substring(0, c));
      var at = escHtml(t.substring(c, c + 1) || " ");
      var after = escHtml(t.substring(c + 1));
      editorEl.innerHTML = before + '<span id="cursor-char">' + at + '</span>' + after;
      document.getElementById("title").value = d.title;
      if (d.gist_id) document.getElementById("gist-id").value = d.gist_id;
      var lines = t.substring(0, c).split("\\n");
      var wc = t.split(/\\s+/).filter(function(w){return w.length>0}).length;
      document.getElementById("status").innerText = "L" + lines.length + " C" + (lines[lines.length-1].length+1) + " \u00b7 " + wc + " words \u00b7 " + t.length + " chars";
      document.getElementById("sbar").innerText = "L" + lines.length + " C" + (lines[lines.length-1].length+1) + " \u00b7 " + wc + "w \u00b7 " + t.length + "c";
    }
  };
  x.send();
}

function escHtml(s) {
  var d = document.createElement("div");
  d.appendChild(document.createTextNode(s));
  return d.innerHTML;
}

// Capture keydown from hidden textarea (works with BT keyboards on Android)
hiddenInput.addEventListener("compositionstart", function() { composing = true; });
hiddenInput.addEventListener("compositionend", function() { composing = false; });

hiddenInput.addEventListener("keydown", function(e) {
  if (composing) return;
  var dominated = ["Backspace","Delete","Tab","Enter","ArrowLeft","ArrowRight","ArrowUp","ArrowDown","Home","End"];

  if (e.ctrlKey && e.key === "s") {
    e.preventDefault();
    saveGist();
    return;
  }
  if (e.ctrlKey && ["a","e","k"].indexOf(e.key) !== -1) {
    e.preventDefault();
    sendKey(e.key, true, false, false);
    setTimeout(refreshDisplay, 80);
    return;
  }
  if (dominated.indexOf(e.key) !== -1) {
    e.preventDefault();
    sendKey(e.key, e.ctrlKey, e.altKey, e.shiftKey);
    setTimeout(refreshDisplay, 80);
    return;
  }
  if (e.key.length === 1 && !e.ctrlKey && !e.altKey && !e.metaKey) {
    e.preventDefault();
    sendKey(e.key, false, false, e.shiftKey);
    setTimeout(refreshDisplay, 80);
    // Clear the hidden input to prevent buildup
    setTimeout(function(){ hiddenInput.value = ""; }, 10);
  }
});

// Fallback: catch input events (some Android keyboards fire input without keydown)
var lastVal = "";
hiddenInput.addEventListener("input", function(e) {
  if (composing) return;
  var val = hiddenInput.value;
  if (val.length > lastVal.length) {
    var added = val.substring(lastVal.length);
    if (added.length > 0) {
      sendBatch(added);
      setTimeout(refreshDisplay, 80);
    }
  }
  lastVal = val;
  // Periodically clear to prevent overflow
  if (val.length > 1000) {
    hiddenInput.value = "";
    lastVal = "";
  }
});

// Keep focus on hidden input
hiddenInput.addEventListener("blur", function() {
  editorEl.className = "";
  document.getElementById("status").innerText = "tap to activate";
});

function saveGist() {
  var title = document.getElementById("title").value || "untitled";
  var token = document.getElementById("gh-token").value;
  var x = new XMLHttpRequest();
  x.open("POST", "/api/config", true);
  x.setRequestHeader("Content-Type", "application/json");
  x.onreadystatechange = function() {
    if (x.readyState == 4) {
      var x2 = new XMLHttpRequest();
      x2.open("POST", "/api/save", true);
      x2.onreadystatechange = function() {
        if (x2.readyState == 4) {
          var d = JSON.parse(x2.responseText);
          if (d.ok) {
            document.getElementById("gist-url").innerHTML = 'Saved: <a href="' + d.url + '" target="_blank">' + d.url + '</a>';
            document.getElementById("status").innerText = "Saved to Gist!";
            if (d.gist_id) document.getElementById("gist-id").value = d.gist_id;
          } else {
            document.getElementById("status").innerText = "Save failed: " + d.error;
          }
        }
      };
      x2.send();
    }
  };
  x.send(JSON.stringify({title: title, gist_token: token || undefined}));
}

function loadGist() {
  var gistId = document.getElementById("gist-id").value;
  var token = document.getElementById("gh-token").value;
  if (!gistId) { alert("Enter a Gist ID first"); return; }
  var x = new XMLHttpRequest();
  x.open("POST", "/api/load", true);
  x.setRequestHeader("Content-Type", "application/json");
  x.onreadystatechange = function() {
    if (x.readyState == 4) {
      var d = JSON.parse(x.responseText);
      if (d.ok) {
        document.getElementById("status").innerText = "Loaded!";
        refreshDisplay();
      } else {
        document.getElementById("status").innerText = "Load failed: " + d.error;
      }
    }
  };
  x.send(JSON.stringify({gist_id: gistId, gist_token: token || undefined}));
}

function newDoc() {
  if (!confirm("Start new document?")) return;
  var x = new XMLHttpRequest();
  x.open("POST", "/api/new", true);
  x.onreadystatechange = function() { if (x.readyState == 4) refreshDisplay(); };
  x.send();
  document.getElementById("gist-url").innerHTML = "";
}

function setToken() {
  var token = document.getElementById("gh-token").value;
  var x = new XMLHttpRequest();
  x.open("POST", "/api/config", true);
  x.setRequestHeader("Content-Type", "application/json");
  x.send(JSON.stringify({gist_token: token}));
}

setInterval(refreshDisplay, 1000);
refreshDisplay();
</script>
</body>
</html>"""


# ─── HTTP Handler ───

class Handler(http.server.BaseHTTPRequestHandler):

    def do_GET(self):
        parsed = urlparse(self.path)

        if parsed.path in ("/", "/writer"):
            self._html(KINDLE_PAGE)

        elif parsed.path == "/keyboard":
            self._html(KEYBOARD_PAGE)

        elif parsed.path == "/api/text":
            with state_lock:
                self._json({
                    "text": document["text"],
                    "cursor": document["cursor"],
                    "version": document["version"],
                    "title": document["title"],
                    "gist_id": document["gist_id"],
                })

        else:
            self.send_response(404)
            self.end_headers()

    def do_POST(self):
        parsed = urlparse(self.path)
        body = self._read_body()

        if parsed.path == "/api/keystroke":
            data = json.loads(body)
            process_keystroke(
                data.get("key", ""),
                ctrl=data.get("ctrl", False),
                alt=data.get("alt", False),
                shift=data.get("shift", False),
            )
            self._json({"ok": True})

        elif parsed.path == "/api/batch":
            data = json.loads(body)
            text_to_insert = data.get("text", "")
            with state_lock:
                t = document["text"]
                c = document["cursor"]
                document["text"] = t[:c] + text_to_insert + t[c:]
                document["cursor"] = c + len(text_to_insert)
                document["version"] += 1
            self._json({"ok": True})

        elif parsed.path == "/api/config":
            data = json.loads(body)
            with state_lock:
                if "title" in data:
                    document["title"] = data["title"]
                if "gist_token" in data and data["gist_token"]:
                    document["gist_token"] = data["gist_token"]
                if "gist_id" in data:
                    document["gist_id"] = data["gist_id"]
            self._json({"ok": True})

        elif parsed.path == "/api/save":
            ok, result = save_to_gist()
            if ok:
                with state_lock:
                    gist_id = document["gist_id"]
                self._json({"ok": True, "url": result, "gist_id": gist_id})
            else:
                self._json({"ok": False, "error": result})

        elif parsed.path == "/api/load":
            data = json.loads(body)
            gist_id = data.get("gist_id")
            token = data.get("gist_token")
            if token:
                with state_lock:
                    document["gist_token"] = token
            with state_lock:
                t = document["gist_token"]
            if not gist_id:
                self._json({"ok": False, "error": "No gist_id"})
                return
            try:
                headers = {"Accept": "application/vnd.github.v3+json"}
                if t:
                    headers["Authorization"] = f"token {t}"
                req = urllib.request.Request(
                    f"https://api.github.com/gists/{gist_id}",
                    headers=headers,
                )
                with urllib.request.urlopen(req, timeout=10) as resp:
                    gist = json.loads(resp.read())
                files = gist.get("files", {})
                if files:
                    first_file = list(files.values())[0]
                    content = first_file.get("content", "")
                    fname = first_file.get("filename", "untitled")
                    title = fname.rsplit(".", 1)[0] if "." in fname else fname
                    with state_lock:
                        document["text"] = content
                        document["cursor"] = len(content)
                        document["version"] += 1
                        document["title"] = title
                        document["gist_id"] = gist_id
                    self._json({"ok": True})
                else:
                    self._json({"ok": False, "error": "Empty gist"})
            except Exception as e:
                self._json({"ok": False, "error": str(e)})

        elif parsed.path == "/api/new":
            with state_lock:
                document["text"] = ""
                document["cursor"] = 0
                document["version"] += 1
                document["title"] = "untitled"
                document["gist_id"] = None
            self._json({"ok": True})

        else:
            self.send_response(404)
            self.end_headers()

    def _read_body(self):
        length = int(self.headers.get("Content-Length", 0))
        return self.rfile.read(length).decode() if length else "{}"

    def _html(self, content):
        self.send_response(200)
        self.send_header("Content-Type", "text/html; charset=utf-8")
        self.send_header("Cache-Control", "no-cache")
        self.end_headers()
        self.wfile.write(content.encode())

    def _json(self, obj):
        data = json.dumps(obj).encode()
        self.send_response(200)
        self.send_header("Content-Type", "application/json")
        self.send_header("Content-Length", str(len(data)))
        self.send_header("Cache-Control", "no-cache")
        self.end_headers()
        self.wfile.write(data)

    def log_message(self, format, *args):
        pass


SAVE_DIR = os.path.join(os.path.dirname(os.path.abspath(__file__)), "drafts")
os.makedirs(SAVE_DIR, exist_ok=True)

def autosave_loop():
    """Auto-save document to local file every 30 seconds."""
    last_version = -1
    while True:
        time.sleep(30)
        with state_lock:
            if document["version"] == last_version:
                continue
            last_version = document["version"]
            text = document["text"]
            title = document["title"]
        if text:
            path = os.path.join(SAVE_DIR, f"{title}.md")
            try:
                with open(path, "w") as f:
                    f.write(text)
            except Exception as e:
                print(f"Autosave error: {e}")


class ThreadedHTTPServer(http.server.HTTPServer):
    """Handle requests in separate threads."""
    def process_request(self, request, client_address):
        t = threading.Thread(target=self._handle, args=(request, client_address))
        t.daemon = True
        t.start()

    def _handle(self, request, client_address):
        try:
            self.finish_request(request, client_address)
        except Exception:
            self.handle_error(request, client_address)
        finally:
            self.shutdown_request(request)


if __name__ == "__main__":
    # Get local IP for Kindle access
    import socket
    s = socket.socket(socket.AF_INET, socket.SOCK_DGRAM)
    try:
        s.connect(("8.8.8.8", 80))
        local_ip = s.getsockname()[0]
    except Exception:
        local_ip = "localhost"
    finally:
        s.close()

    # Start autosave
    threading.Thread(target=autosave_loop, daemon=True).start()

    print(f"Kindle Writer running!")
    print(f"")
    print(f"  Kindle (writer):   http://{local_ip}:{PORT}/writer")
    print(f"  Keyboard input:    http://{local_ip}:{PORT}/keyboard")
    print(f"                     http://localhost:{PORT}/keyboard")
    print(f"")
    print(f"  Setup (Android + BT keyboard):")
    print(f"    1. Pair BT keyboard with your Android phone")
    print(f"    2. Turn on phone hotspot (or use same WiFi)")
    print(f"    3. Open /keyboard in Chrome on your phone")
    print(f"    4. Tap 'Activate keyboard input' button")
    print(f"    5. On Kindle: Experimental Browser > enter /writer URL")
    print(f"    6. Type on your BT keyboard!")
    print(f"")
    print(f"  Also works: Mac/PC browser -> /keyboard")
    print(f"  Auto-saves to: {SAVE_DIR}")
    print(f"")

    server = ThreadedHTTPServer((HOST, PORT), Handler)
    server.serve_forever()
