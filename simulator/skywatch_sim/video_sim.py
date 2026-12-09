"""HTTP video source for the app's video panel (progressive MP4 with Range support).

Serves a user-supplied sample video at /video.mp4. Set `failing = True` to answer 503 and
simulate video loss; clear it to simulate recovery. For an RTSP test stream see
docs/WINDOWS_SETUP.md (MediaMTX + ffmpeg).
"""
from __future__ import annotations

import os
import threading
from http.server import BaseHTTPRequestHandler, ThreadingHTTPServer
from typing import Optional

from .events import EventLog


class VideoSim:
    def __init__(self, events: EventLog, port: int = 8090, bind: str = "0.0.0.0", video_path: Optional[str] = None):
        self.events = events
        self.video_path = video_path
        self.failing = False
        sim = self

        class Handler(BaseHTTPRequestHandler):
            def log_message(self, fmt, *args):
                pass

            def do_GET(self):
                if self.path.split("?")[0] not in ("/video.mp4", "/health"):
                    self.send_error(404)
                    return
                if sim.failing:
                    sim.events.add("VIDEO", "fail_503", self.path)
                    self.send_error(503, "simulated video failure")
                    return
                if self.path.startswith("/health"):
                    body = b"ok"
                    self.send_response(200)
                    self.send_header("Content-Length", str(len(body)))
                    self.end_headers()
                    self.wfile.write(body)
                    return
                if not sim.video_path or not os.path.isfile(sim.video_path):
                    self.send_error(404, "no sample video configured (--video-file)")
                    return
                size = os.path.getsize(sim.video_path)
                start, end = 0, size - 1
                rng = self.headers.get("Range")
                if rng and rng.startswith("bytes="):
                    a, _, b = rng[6:].partition("-")
                    start = int(a) if a else 0
                    end = int(b) if b else size - 1
                    self.send_response(206)
                    self.send_header("Content-Range", f"bytes {start}-{end}/{size}")
                else:
                    self.send_response(200)
                self.send_header("Content-Type", "video/mp4")
                self.send_header("Accept-Ranges", "bytes")
                self.send_header("Content-Length", str(end - start + 1))
                self.end_headers()
                with open(sim.video_path, "rb") as f:
                    f.seek(start)
                    remaining = end - start + 1
                    try:
                        while remaining > 0 and not sim.failing:
                            chunk = f.read(min(65536, remaining))
                            if not chunk:
                                break
                            self.wfile.write(chunk)
                            remaining -= len(chunk)
                    except (ConnectionResetError, BrokenPipeError):
                        pass

        self.httpd = ThreadingHTTPServer((bind, port), Handler)
        self.port = self.httpd.server_address[1]
        self._thread: Optional[threading.Thread] = None

    def start(self):
        self._thread = threading.Thread(target=self.httpd.serve_forever, daemon=True)
        self._thread.start()
        self.events.add("VIDEO", "start", f"HTTP :{self.port}/video.mp4 file={self.video_path or 'none'}")
        return self

    def stop(self):
        self.httpd.shutdown()
        self.httpd.server_close()
        self.events.add("VIDEO", "stop", "")

    def set_failing(self, failing: bool):
        self.failing = failing
        self.events.add("VIDEO", "failure" if failing else "recovered", "")
