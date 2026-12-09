"""Camera/gimbal simulator over TCP.

protocol="skysim": SKYSIM-CAM/1, a line protocol defined by this project (see CameraProtocol.kt).
protocol="viewpro": accepts the Viewpro A10T EB90/55AADC command frames reproduced from the
operator-supplied samples (see ViewproA10TProtocol.kt). Tracking (E1 start/stop in frame 0x30,
coordinates in frame 0x31) and the status reply (frame 0x40 to a 0x00 handshake) follow the
layout used by ArduPilot's AP_Mount_Viewpro driver. This is a SIMULATION of that layout for
testing the GCS; it proves nothing about the real A10T firmware.
"""
from __future__ import annotations

import socket
import threading
import time
from dataclasses import dataclass
from typing import List, Optional

from .events import EventLog


@dataclass
class GimbalState:
    pan: float = 0.0
    tilt: float = -45.0
    zoom: float = 1.0
    mode: str = "EO"
    pan_rate: float = 0.0
    tilt_rate: float = 0.0
    zoom_dir: int = 0
    track: int = 0           # 0 stopped, 1 searching, 2 tracking, 3 lost (Viewpro status bits)
    track_source: str = ""   # "EO" / "IR"
    track_point: Optional[tuple] = None


@dataclass
class CameraFaults:
    malformed: bool = False   # emit garbage lines with status
    no_ack: bool = False      # do not ACK commands
    refuse: bool = False      # close new connections immediately
    track_lost: bool = False  # tracker reports LOST instead of TRACKING
    no_status: bool = False   # viewpro: ignore status requests (camera that sends no feedback)


class CameraSim:
    PAN_LIMIT = (-170.0, 170.0)
    TILT_LIMIT = (-90.0, 30.0)
    ZOOM_LIMIT = (1.0, 10.0)
    ZOOM_RATE = 1.5  # x per second

    VIDEO_MODES = {"EO", "IR_WHITE", "IR_BLACK", "IR_PSEUDO", "EO_IR_WHITE", "IR_EO_WHITE", "EO_IR_BLACK",
                   "IR_EO_BLACK", "EO_IR_PSEUDO", "IR_EO_PSEUDO"}
    VIEWPRO_C1 = {0x0381: "EO", 0x0382: "IR_WHITE", 0x0383: "EO_IR_WHITE", 0x0384: "IR_EO_WHITE", 0x03C2: "IR_BLACK",
                  0x03C3: "EO_IR_BLACK", 0x03C4: "IR_EO_BLACK", 0x0482: "IR_PSEUDO", 0x0483: "EO_IR_PSEUDO",
                  0x0484: "IR_EO_PSEUDO"}
    VIEWPRO_FULL_SCALE_DPS = 30.0  # 2000 counts; matches ViewproA10TProtocol default

    def __init__(self, events: EventLog, port: int = 5760, bind: str = "0.0.0.0", status_hz: float = 5.0,
                 protocol: str = "skysim"):
        self.protocol = protocol
        self.recording = False
        self.osd = True
        self.photos = 0
        self.events = events
        self.state = GimbalState()
        self.faults = CameraFaults()
        self.status_hz = status_hz
        self.srv = socket.socket(socket.AF_INET, socket.SOCK_STREAM)
        self.srv.setsockopt(socket.SOL_SOCKET, socket.SO_REUSEADDR, 1)
        self.srv.bind((bind, port))
        self.srv.listen(4)
        self.srv.settimeout(0.2)
        self.port = self.srv.getsockname()[1]
        self.clients: List[socket.socket] = []
        self.commands: List[str] = []
        self._lock = threading.Lock()
        self._stop = threading.Event()
        self._threads: List[threading.Thread] = []

    def start(self):
        for fn in (self._accept_loop, self._motion_loop):
            t = threading.Thread(target=fn, daemon=True)
            t.start()
            self._threads.append(t)
        self.events.add("CAM", "start", f"TCP :{self.port} {'SKYSIM-CAM/1' if self.protocol == 'skysim' else 'Viewpro EB90 frames'}")
        return self

    def stop(self):
        self._stop.set()
        self.drop_clients()
        for t in self._threads:
            t.join(timeout=2)
        self.srv.close()
        self.events.add("CAM", "stop", "")

    def drop_clients(self):
        with self._lock:
            for c in self.clients:
                try:
                    c.close()
                except OSError:
                    pass
            n = len(self.clients)
            self.clients.clear()
        if n:
            self.events.add("CAM", "disconnect", f"dropped {n} client(s)")

    def _accept_loop(self):
        while not self._stop.is_set():
            try:
                c, addr = self.srv.accept()
            except socket.timeout:
                continue
            except OSError:
                return
            if self.faults.refuse:
                c.close()
                self.events.add("CAM", "refused", f"{addr}")
                continue
            c.settimeout(0.2)
            with self._lock:
                self.clients.append(c)
            self.events.add("CAM", "connect", f"{addr[0]}:{addr[1]}")
            threading.Thread(target=self._client_loop, args=(c,), daemon=True).start()

    def _client_loop(self, c: socket.socket):
        buf = b""
        while not self._stop.is_set():
            try:
                data = c.recv(1024)
            except socket.timeout:
                continue
            except OSError:
                break
            if not data:
                break
            buf += data
            if self.protocol == "viewpro":
                buf = self._viewpro_feed(buf)
                continue
            while b"\n" in buf:
                line, buf = buf.split(b"\n", 1)
                self._command(c, line.decode(errors="replace").strip())
        with self._lock:
            if c in self.clients:
                self.clients.remove(c)
        # A dropped TCP link must not leave the gimbal moving in the simulator either.
        self.state.pan_rate = self.state.tilt_rate = 0.0
        self.state.zoom_dir = 0
        self.events.add("CAM", "client_closed", "motion stopped")

    def _reply(self, c: socket.socket, text: str):
        try:
            c.sendall((text + "\n").encode())
        except OSError:
            pass

    def _command(self, c: socket.socket, line: str):
        if not line:
            return
        self.commands.append(line)
        self.events.add("CAM", "cmd", line)
        s = self.state
        parts = line.split()
        verb = parts[0].upper()
        ok = True
        try:
            if verb == "RATE" and len(parts) == 3:
                s.pan_rate, s.tilt_rate = float(parts[1]), float(parts[2])
            elif verb == "STOP":
                s.pan_rate = s.tilt_rate = 0.0
            elif verb == "ZOOM" and len(parts) == 2:
                s.zoom_dir = {"IN": 1, "OUT": -1, "STOP": 0}[parts[1].upper()]
            elif verb == "MODE" and len(parts) == 2 and parts[1].upper() in self.VIDEO_MODES:
                s.mode = parts[1].upper()
            elif verb == "CENTER":
                s.pan, s.tilt, s.pan_rate, s.tilt_rate = 0.0, -45.0, 0.0, 0.0
            elif verb == "DZOOM" and len(parts) == 2 and parts[1].upper() in ("IN", "OUT"):
                s.zoom = max(self.ZOOM_LIMIT[0], min(self.ZOOM_LIMIT[1], s.zoom + (0.5 if parts[1].upper() == "IN" else -0.5)))
            elif verb == "PHOTO":
                self.photos += 1
            elif verb == "REC" and len(parts) == 2 and parts[1].upper() in ("START", "STOP"):
                self.recording = parts[1].upper() == "START"
            elif verb == "OSD" and len(parts) == 2:
                self.osd = parts[1].upper() == "ON"
            elif verb == "AIOSD" and len(parts) == 2:
                pass
            elif verb == "TRACK" and len(parts) == 3 and parts[1].upper() in ("START", "STOP") and parts[2].upper() in ("EO", "IR"):
                if parts[1].upper() == "START":
                    s.track, s.track_source = 1, parts[2].upper()
                else:
                    s.track, s.track_point = 0, None
            elif verb == "TRACK" and len(parts) in (4, 6) and parts[1].upper() in ("POINT", "BOX"):
                xs = [int(v) for v in parts[2:]]
                if not all(-960 <= xs[i] <= 960 if i % 2 == 0 else -540 <= xs[i] <= 540 for i in range(len(xs))):
                    raise ValueError("coordinate out of range")
                s.track = 3 if self.faults.track_lost else 2
                s.track_point = tuple(xs)
            elif verb == "STATUS?":
                self._reply(c, self._status_line())
                return
            else:
                ok = False
        except (ValueError, KeyError):
            ok = False
        if self.faults.no_ack:
            return
        self._reply(c, f"ACK {' '.join(parts)}" if ok else f"NAK {verb} bad_command")

    # ------------------------------------------------------------------ Viewpro framing
    def _viewpro_feed(self, buf: bytes) -> bytes:
        while True:
            i = buf.find(b"\xEB\x90")
            if i < 0:
                return buf[-1:] if buf.endswith(b"\xEB") else b""
            buf = buf[i:]
            if len(buf) < 4 or len(buf) < 3 + buf[2] + 1:
                return buf
            n = buf[2]
            inner, cs = buf[3:3 + n], buf[3 + n]
            if sum(inner) & 0xFF != cs or inner[:3] != b"\x55\xAA\xDC":
                self.events.add("CAM", "bad_frame", buf[:4 + n].hex(" "))
                buf = buf[1:]
                continue
            ln = inner[3] & 0x3F
            x = 0
            for b in inner[3:3 + ln - 1]:
                x ^= b
            if ln + 3 != len(inner) or x != inner[-1]:
                self.events.add("CAM", "bad_xor", inner.hex(" "))
            else:
                self._viewpro_frame(inner[4], inner[5:-1])
            buf = buf[4 + n:]

    def _viewpro_frame(self, frame_id: int, p: bytes):
        s = self.state
        if frame_id == 0x01 and len(p) == 2:
            self.osd = p[1] == 0x00  # sample "OsdOn" = 05 00
            self._log_cmd(f"VP OSD {'ON' if self.osd else 'OFF'}")
            return
        if frame_id == 0x00:
            if not self.faults.no_status:
                self._send_status()
            return
        if frame_id == 0x31 and len(p) == 10:
            # A2 (4) | C2 (1) | E2 = cmd, x int16 BE, y int16 BE
            cmd = p[5]
            x = int.from_bytes(p[6:8], "big", signed=True)
            y = int.from_bytes(p[8:10], "big", signed=True)
            if cmd in (0x0A, 0x0B, 0x0C) and -960 <= x <= 960 and -540 <= y <= 540:
                s.track = 3 if self.faults.track_lost else 2
                if not s.track_source:
                    s.track_source = "IR" if s.mode.startswith("IR") else "EO"
                s.track_point = (x, y)
                self._log_cmd(f"VP TRACK {({0x0A: 'POINT', 0x0B: 'RECT_TL', 0x0C: 'RECT_BR'})[cmd]} x={x} y={y}")
            else:
                self._log_cmd(f"VP E2 cmd=0x{cmd:02X} x={x} y={y} (rejected)")
            return
        if frame_id != 0x30 or len(p) != 14:
            self._log_cmd(f"VP frame 0x{frame_id:02X} len={len(p)} (ignored)")
            return
        mode = p[0]
        yaw = int.from_bytes(p[1:3], "big", signed=True)
        pitch = int.from_bytes(p[3:5], "big", signed=True)
        c1 = int.from_bytes(p[9:11], "big")
        e1 = p[11:14]
        if mode == 0x01:
            # Viewpro: a manual angular-rate command takes the gimbal away from the tracker.
            if s.track and e1[1] != 0x01:
                s.track, s.track_point = 0, None
                self._log_cmd("VP tracking cancelled by rate command")
            s.pan_rate = yaw / 2000 * self.VIEWPRO_FULL_SCALE_DPS
            s.tilt_rate = pitch / 2000 * self.VIEWPRO_FULL_SCALE_DPS
            self._log_cmd(f"VP RATE yaw={yaw} pitch={pitch}" + (f" E1={e1.hex()}" if any(e1) else ""))
        elif mode == 0x04:
            s.pan, s.tilt, s.pan_rate, s.tilt_rate = 0.0, -45.0, 0.0, 0.0
            self._log_cmd("VP HOME")
        if e1[1] in (0x01, 0x03) and e1[0] in (0x01, 0x02):
            src = "EO" if e1[0] == 0x01 else "IR"
            if e1[1] == 0x03:
                s.track, s.track_source, s.track_point = 1, src, None
                self._log_cmd(f"VP TRACK START {src}")
            else:
                s.track, s.track_point = 0, None
                self._log_cmd(f"VP TRACK STOP {src}")
        if mode == 0x0F or c1:
            if c1 == 0x0278:
                s.zoom_dir = 1
            elif c1 == 0x0238:
                s.zoom_dir = -1
            elif c1 == 0x0040:
                s.zoom_dir = 0
            elif c1 in self.VIEWPRO_C1:
                s.mode = self.VIEWPRO_C1[c1]
            elif c1 == 0x04D0:
                self.photos += 1
            elif c1 in (0x0510, 0x0550):
                self.recording = c1 == 0x0510
            elif c1 in (0x06D0, 0x0710):
                s.zoom = max(self.ZOOM_LIMIT[0], min(self.ZOOM_LIMIT[1], s.zoom + (0.5 if c1 == 0x06D0 else -0.5)))
            self._log_cmd(f"VP C1=0x{c1:04X} E1={e1.hex()}")

    SENSOR = {"EO": 1, "IR": 2, "EO_IR": 3, "IR_EO": 4}

    def _status_frame(self) -> bytes:
        """Frame 0x40 (T1_F1_B1_D1) with the offsets ArduPilot's driver decodes."""
        s = self.state
        d = bytearray(45)
        d[22] = (s.track & 0x03) << 3
        d[25:27] = (int(round(s.pan * 65536 / 360)) & 0xFFFF).to_bytes(2, "big")
        d[27:29] = (int(round(-s.tilt * 65536 / 360)) & 0xFFFF).to_bytes(2, "big")
        key = "EO_IR" if s.mode.startswith("EO_IR") else "IR_EO" if s.mode.startswith("IR_EO") else "IR" if s.mode.startswith("IR") else "EO"
        ir_zoom = max(0, min(15, int(s.zoom) - 1))
        d[29] = ((self.SENSOR[key] - 1) & 0x07) | (ir_zoom << 3)
        d[32] = 1 if self.recording else 2
        d[39:41] = int(round(s.zoom * 10)).to_bytes(2, "big")
        inner = bytearray([0x55, 0xAA, 0xDC]) + bytes([len(d) + 3, 0x40]) + d
        x = 0
        for b in inner[3:]:
            x ^= b
        inner.append(x)
        return bytes([0xEB, 0x90, len(inner)]) + bytes(inner) + bytes([sum(inner) & 0xFF])

    def _send_status(self):
        frame = self._status_frame()
        with self._lock:
            clients = list(self.clients)
        for c in clients:
            try:
                c.sendall(frame)
            except OSError:
                pass

    def _log_cmd(self, text: str):
        self.commands.append(text)
        self.events.add("CAM", "cmd", text)

    def _status_line(self) -> str:
        s = self.state
        track = ["STOPPED", "SEARCHING", "TRACKING", "LOST"][s.track]
        return f"STATUS pan={s.pan:.2f} tilt={s.tilt:.2f} zoom={s.zoom:.2f} mode={s.mode} track={track}"

    def _motion_loop(self):
        last = time.time()
        next_status = 0.0
        while not self._stop.is_set():
            now = time.time()
            dt, last = now - last, now
            s = self.state
            s.pan = max(self.PAN_LIMIT[0], min(self.PAN_LIMIT[1], s.pan + s.pan_rate * dt))
            s.tilt = max(self.TILT_LIMIT[0], min(self.TILT_LIMIT[1], s.tilt + s.tilt_rate * dt))
            s.zoom = max(self.ZOOM_LIMIT[0], min(self.ZOOM_LIMIT[1], s.zoom + s.zoom_dir * self.ZOOM_RATE * dt))
            if now >= next_status and self.status_hz > 0 and self.protocol == "skysim":
                next_status = now + 1.0 / self.status_hz
                with self._lock:
                    clients = list(self.clients)
                for c in clients:
                    self._reply(c, self._status_line())
                    if self.faults.malformed:
                        self._reply(c, "STATUS pan=?? garbage\x01\x02")
            time.sleep(0.02)
