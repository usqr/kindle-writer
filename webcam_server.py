#!/usr/bin/env python3
"""Webcam server with live view and start/stop video recording at 30/60 FPS."""

import http.server
import subprocess
import tempfile
import os
import time
import threading
import signal
from urllib.parse import urlparse, parse_qs

PORT = 8080
CAPTURE_DIR = tempfile.mkdtemp()
IMAGE_PATH = os.path.join(CAPTURE_DIR, "frame.jpg")
CLIPS_DIR = os.path.join(os.path.dirname(os.path.abspath(__file__)), "clips")
CAMERA_INDEX = "0"  # HD Pro Webcam C920
CAMERA_NAME = "HD Pro Webcam C920"

os.makedirs(CLIPS_DIR, exist_ok=True)

# Recording state
recording_lock = threading.Lock()
recording_process = None
recording_file = None
recording_fps = None

def capture_loop():
    """Continuously capture still frames for the live preview."""
    while True:
        try:
            subprocess.run(
                ["imagesnap", "-q", "-d", CAMERA_NAME, IMAGE_PATH],
                capture_output=True,
                timeout=10,
            )
        except Exception as e:
            print(f"Capture error: {e}")
        time.sleep(1)

def start_recording(fps):
    global recording_process, recording_file, recording_fps
    with recording_lock:
        if recording_process is not None:
            return False, "Already recording"
        recording_fps = fps
        ts = int(time.time())
        recording_file = os.path.join(CLIPS_DIR, f"clip_{fps}fps_{ts}.mp4")
        recording_process = subprocess.Popen(
            [
                "ffmpeg", "-y",
                "-f", "avfoundation",
                "-framerate", str(fps),
                "-i", f"{CAMERA_INDEX}:none",
                "-c:v", "libx264",
                "-preset", "ultrafast",
                "-pix_fmt", "yuv420p",
                recording_file,
            ],
            stdin=subprocess.PIPE,
            stdout=subprocess.PIPE,
            stderr=subprocess.PIPE,
        )
        return True, f"Recording at {fps} FPS"

def stop_recording():
    global recording_process, recording_file, recording_fps
    with recording_lock:
        if recording_process is None:
            return None, "Not recording"
        proc = recording_process
        path = recording_file
        recording_process = None
        recording_file = None
        recording_fps = None

    # Send SIGINT outside the lock so we don't block other requests
    proc.send_signal(signal.SIGINT)
    try:
        proc.wait(timeout=10)
    except subprocess.TimeoutExpired:
        proc.kill()
        proc.wait(timeout=5)

    if path and os.path.exists(path) and os.path.getsize(path) > 0:
        return path, "Recording saved"
    return None, "Recording failed"

class Handler(http.server.BaseHTTPRequestHandler):
    def do_GET(self):
        parsed = urlparse(self.path)

        if parsed.path == "/":
            with recording_lock:
                is_recording = recording_process is not None
                fps = recording_fps
            self.send_response(200)
            self.send_header("Content-Type", "text/html")
            self.end_headers()
            self.wfile.write(f"""<!DOCTYPE html>
<html><head><title>Webcam</title>
<style>
body {{ margin:0; background:#111; color:#fff; font-family:sans-serif; display:flex; flex-direction:column; align-items:center; }}
img {{ max-width:100%; max-height:65vh; margin-top:20px; border-radius:8px; }}
.controls {{ margin:20px; display:flex; gap:12px; flex-wrap:wrap; justify-content:center; }}
button {{ padding:10px 24px; font-size:15px; cursor:pointer; background:#333; color:#fff; border:1px solid #555; border-radius:5px; }}
button:hover {{ background:#555; }}
button.rec {{ background:#b00; border-color:#d00; }}
button.rec:hover {{ background:#d00; }}
button.stop {{ background:#c60; border-color:#e80; }}
button.stop:hover {{ background:#e80; }}
#status {{ color:#aaa; margin:10px; font-size:14px; }}
.recording {{ color:#f44; font-weight:bold; }}
.clips {{ margin:20px; max-width:800px; width:100%; }}
.clips a {{ color:#4af; display:block; padding:4px 0; }}
</style></head>
<body>
<img id="cam" src="/frame.jpg">
<div class="controls">
  <button class="rec" onclick="startRec(15)">Record 15 FPS</button>
  <button class="rec" onclick="startRec(30)">Record 30 FPS</button>
  <button class="stop" onclick="stopRec()">Stop Recording</button>
</div>
<div id="status">{'<span class="recording">Recording at '+str(fps)+' FPS...</span>' if is_recording else 'Ready'}</div>
<div class="clips" id="clips"></div>
<script>
setInterval(()=>{{
  document.getElementById('cam').src='/frame.jpg?t='+Date.now();
  fetch('/status').then(r=>r.json()).then(d=>{{
    const s=document.getElementById('status');
    if(d.recording) s.innerHTML='<span class="recording">Recording at '+d.fps+' FPS... ('+d.duration+'s)</span>';
    else s.textContent='Ready';
  }});
}},1000);

function startRec(fps) {{
  fetch('/record/start?fps='+fps).then(r=>r.json()).then(d=>{{
    document.getElementById('status').innerHTML=d.ok
      ? '<span class="recording">'+d.message+'</span>'
      : d.message;
  }});
}}

function stopRec() {{
  document.getElementById('status').textContent='Stopping...';
  fetch('/record/stop').then(r=>r.json()).then(d=>{{
    document.getElementById('status').textContent=d.message;
    if(d.filename) loadClips();
  }});
}}

function loadClips() {{
  fetch('/clips').then(r=>r.json()).then(files=>{{
    const el=document.getElementById('clips');
    el.innerHTML='<h3>Saved Clips</h3>'+files.map(f=>
      '<a href="/clips/'+f+'" download>'+f+'</a>').join('');
  }});
}}
loadClips();
</script>
</body></html>""".encode())

        elif parsed.path.startswith("/frame.jpg"):
            try:
                with open(IMAGE_PATH, "rb") as f:
                    data = f.read()
                self.send_response(200)
                self.send_header("Content-Type", "image/jpeg")
                self.send_header("Content-Length", str(len(data)))
                self.send_header("Cache-Control", "no-cache")
                self.end_headers()
                self.wfile.write(data)
            except FileNotFoundError:
                self.send_response(503)
                self.end_headers()
                self.wfile.write(b"No frame captured yet")

        elif parsed.path == "/status":
            with recording_lock:
                is_rec = recording_process is not None
                fps = recording_fps
                start_file = recording_file
            duration = 0
            if is_rec and start_file and os.path.exists(start_file):
                duration = int(time.time() - os.path.getmtime(start_file))
            self.send_response(200)
            self.send_header("Content-Type", "application/json")
            self.end_headers()
            self.wfile.write(f'{{"recording":{str(is_rec).lower()},"fps":{fps or 0},"duration":{duration}}}'.encode())

        elif parsed.path == "/record/start":
            params = parse_qs(parsed.query)
            fps = int(params.get("fps", [30])[0])
            if fps not in (15, 30):
                fps = 30
            ok, msg = start_recording(fps)
            self.send_response(200)
            self.send_header("Content-Type", "application/json")
            self.end_headers()
            self.wfile.write(f'{{"ok":{str(ok).lower()},"message":"{msg}"}}'.encode())

        elif parsed.path == "/record/stop":
            path, msg = stop_recording()
            filename = os.path.basename(path) if path else None
            self.send_response(200)
            self.send_header("Content-Type", "application/json")
            self.end_headers()
            fn_json = f'"{filename}"' if filename else 'null'
            self.wfile.write(f'{{"ok":{str(path is not None).lower()},"message":"{msg}","filename":{fn_json}}}'.encode())

        elif parsed.path == "/clips":
            files = sorted([f for f in os.listdir(CLIPS_DIR) if f.endswith(".mp4")], reverse=True)
            self.send_response(200)
            self.send_header("Content-Type", "application/json")
            self.end_headers()
            self.wfile.write(f'[{",".join(f""""{f}\"""" for f in files)}]'.encode())

        elif parsed.path.startswith("/clips/"):
            filename = os.path.basename(parsed.path)
            filepath = os.path.join(CLIPS_DIR, filename)
            if os.path.exists(filepath) and filename.endswith(".mp4"):
                with open(filepath, "rb") as f:
                    data = f.read()
                self.send_response(200)
                self.send_header("Content-Type", "video/mp4")
                self.send_header("Content-Length", str(len(data)))
                self.send_header("Content-Disposition", f'attachment; filename="{filename}"')
                self.end_headers()
                self.wfile.write(data)
            else:
                self.send_response(404)
                self.end_headers()

        else:
            self.send_response(404)
            self.end_headers()

    def log_message(self, format, *args):
        pass

if __name__ == "__main__":
    t = threading.Thread(target=capture_loop, daemon=True)
    t.start()
    print("Capturing first frame...")
    time.sleep(2)
    print(f"Webcam server running at http://localhost:{PORT}")
    print(f"Clips saved to: {CLIPS_DIR}")
    server = http.server.HTTPServer(("", PORT), Handler)
    server.serve_forever()
