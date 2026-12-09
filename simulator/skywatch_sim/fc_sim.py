"""Simulated ArduCopter flight controller and camera target source (MAVLink 2 over UDP).

SIMULATION ONLY. The simulator never forwards anything to real hardware. It binds a UDP port,
learns the GCS address from the first valid packet (or uses --gcs-addr), and streams telemetry.
The camera component (compid 100) publishes HEARTBEAT and CAMERA_FOV_STATUS from the
simulated target, with switchable fault modes.
"""
from __future__ import annotations

import math
import random
import socket
import threading
import time
from dataclasses import dataclass, field
from typing import Dict, List, Optional, Tuple

from . import mavlink2 as mav
from .events import EventLog

EARTH_R = 6371008.8
INT32_MAX = 2**31 - 1

MODES = {"STABILIZE": 0, "ACRO": 1, "ALT_HOLD": 2, "AUTO": 3, "GUIDED": 4, "LOITER": 5, "RTL": 6,
         "CIRCLE": 7, "LAND": 9, "POSHOLD": 16, "BRAKE": 17, "SMART_RTL": 21}
MODE_NAMES = {v: k for k, v in MODES.items()}

MAV_RESULT_ACCEPTED, MAV_RESULT_DENIED, MAV_RESULT_UNSUPPORTED, MAV_RESULT_FAILED = 0, 2, 3, 4
CMD_RTL, CMD_TAKEOFF, CMD_SET_MODE, CMD_CHANGE_SPEED, CMD_ARM, CMD_MSG_INTERVAL = 20, 22, 176, 178, 400, 511
CMD_MOTOR_TEST = 209


def destination(lat, lon, bearing_deg, dist_m):
    d = dist_m / EARTH_R
    b = math.radians(bearing_deg)
    p1, l1 = math.radians(lat), math.radians(lon)
    p2 = math.asin(math.sin(p1) * math.cos(d) + math.cos(p1) * math.sin(d) * math.cos(b))
    l2 = l1 + math.atan2(math.sin(b) * math.sin(d) * math.cos(p1), math.cos(d) - math.sin(p1) * math.sin(p2))
    return math.degrees(p2), (math.degrees(l2) + 540) % 360 - 180


def distance_bearing(lat1, lon1, lat2, lon2) -> Tuple[float, float]:
    p1, p2 = math.radians(lat1), math.radians(lat2)
    dp, dl = p2 - p1, math.radians(lon2 - lon1)
    h = math.sin(dp / 2) ** 2 + math.cos(p1) * math.cos(p2) * math.sin(dl / 2) ** 2
    dist = 2 * EARTH_R * math.asin(min(1.0, math.sqrt(h)))
    y = math.sin(dl) * math.cos(p2)
    x = math.cos(p1) * math.sin(p2) - math.sin(p1) * math.cos(p2) * math.cos(dl)
    return dist, (math.degrees(math.atan2(y, x)) + 360) % 360


@dataclass
class Faults:
    stale: bool = False          # stop all outgoing telemetry
    disconnect: bool = False     # drop all rx and tx
    packet_loss: float = 0.0     # 0..1 drop probability for tx
    invalid: bool = False        # interleave corrupted frames
    no_ack: bool = False         # never answer COMMAND_LONG
    heartbeat_only_stop: bool = False  # stop HEARTBEAT but keep other telemetry
    # >0: behave like a serial-to-UDP bridge that packs the byte stream into datagrams of this
    # many bytes (frames get split across datagrams); a partly filled buffer is sent after 100 ms idle.
    bridge_chunk: int = 0


@dataclass
class TargetSim:
    """Target ground point. mode: moving | static | sentinel | stale | jump | invalid"""
    mode: str = "moving"
    lat: float = 0.0
    lon: float = 0.0
    alt_msl: float = 488.0
    speed: float = 2.0
    heading: float = 90.0
    _jumped: bool = False

    def step(self, dt: float):
        if self.mode == "moving":
            self.heading = (self.heading + 6.0 * dt) % 360  # slow circle
            self.lat, self.lon = destination(self.lat, self.lon, self.heading, self.speed * dt)
        if self.mode == "jump" and not self._jumped:
            self.lat, self.lon = destination(self.lat, self.lon, 0.0, 1500.0)
            self._jumped = True
        if self.mode != "jump":
            self._jumped = False


@dataclass
class VehicleSim:
    lat: float
    lon: float
    home_lat: float
    home_lon: float
    home_alt_msl: float
    alt_rel: float = 0.0
    heading: float = 0.0
    groundspeed: float = 0.0
    climb: float = 0.0
    mode: int = MODES["STABILIZE"]
    armed: bool = False
    battery_pct: float = 95.0
    voltage: float = 16.4
    sats: int = 14
    fix: int = 3
    speed_limit: float = 5.0
    guided_target: Optional[Tuple[float, float, float]] = None
    mission: List[dict] = field(default_factory=list)
    mission_seq: int = 1


class FlightControllerSim:
    def __init__(self, events: EventLog, port: int = 14560, bind: str = "0.0.0.0", sysid: int = 1, compid: int = 1,
                 home=(47.397742, 8.545594, 488.0), gcs_addr: Optional[Tuple[str, int]] = None,
                 start_armed_guided: bool = False, rate_hz: Optional[Dict[str, float]] = None, target_hz: float = 5.0):
        self.events = events
        self.faults = Faults()
        self.sysid, self.compid = sysid, compid
        self.enc = mav.Encoder(sysid, compid)
        self.cam_enc = mav.Encoder(sysid, 100)
        self.parser = mav.Parser()
        self.sock = socket.socket(socket.AF_INET, socket.SOCK_DGRAM)
        self.sock.setsockopt(socket.SOL_SOCKET, socket.SO_REUSEADDR, 1)
        self.sock.bind((bind, port))
        self.sock.settimeout(0.2)
        self.port = self.sock.getsockname()[1]
        self.gcs: Optional[Tuple[str, int]] = gcs_addr
        self.fixed_gcs = gcs_addr is not None
        self.v = VehicleSim(home[0], home[1], home[0], home[1], home[2])
        self.v.mission = self._default_mission()
        t_lat, t_lon = destination(home[0], home[1], 45.0, 120.0)
        self.target = TargetSim(lat=t_lat, lon=t_lon, alt_msl=home[2])
        self.rates = {"HEARTBEAT": 1, "SYS_STATUS": 1, "GPS_RAW_INT": 2, "GLOBAL_POSITION_INT": 5, "ATTITUDE": 5,
                      "VFR_HUD": 4, "BATTERY_STATUS": 1, "HOME_POSITION": 0.5, "EKF_STATUS_REPORT": 1,
                      "EXTENDED_SYS_STATE": 1}
        if rate_hz:
            self.rates.update(rate_hz)
        self.target_hz = target_hz
        if start_armed_guided:
            self.v.armed, self.v.mode, self.v.alt_rel = True, MODES["GUIDED"], 30.0
        self.received: List[mav.Message] = []
        self._upload: Optional[dict] = None
        self._stop = threading.Event()
        self._threads: List[threading.Thread] = []
        self.t0 = time.time()
        self.tx_count = 0
        self._bridge_buf = bytearray()
        self._bridge_since = 0.0
        self.datagrams_out = 0
        self.rx_count = 0

    # ------------------------------------------------------------------ lifecycle
    def start(self):
        self._stop.clear()
        for fn in (self._rx_loop, self._tx_loop):
            t = threading.Thread(target=fn, daemon=True)
            t.start()
            self._threads.append(t)
        self.events.add("FC", "start", f"UDP :{self.port} sysid={self.sysid} gcs={self.gcs or 'learn'}")
        return self

    def stop(self):
        self._stop.set()
        for t in self._threads:
            t.join(timeout=2)
        self._threads.clear()
        self.sock.close()
        self.events.add("FC", "stop", "")

    @property
    def running(self) -> bool:
        return bool(self._threads) and not self._stop.is_set()

    # ------------------------------------------------------------------ io
    def _send(self, name: str, enc: Optional[mav.Encoder] = None, **values):
        if self.gcs is None or self.faults.disconnect:
            return
        if self.faults.packet_loss and random.random() < self.faults.packet_loss:
            return
        frame = (enc or self.enc).encode(name, **values)
        self.tx_count += 1
        chunk = self.faults.bridge_chunk
        if chunk > 0:
            if not self._bridge_buf:
                self._bridge_since = time.time()
            self._bridge_buf += frame
            while len(self._bridge_buf) >= chunk:
                self._sendto(bytes(self._bridge_buf[:chunk]))
                del self._bridge_buf[:chunk]
        else:
            self._sendto(frame)

    def _sendto(self, data: bytes):
        try:
            self.sock.sendto(data, self.gcs)
            self.datagrams_out += 1
        except OSError as e:
            self.events.add("FC", "tx_error", str(e))

    def _flush_bridge(self):
        if not self._bridge_buf or time.time() - self._bridge_since < 0.1:
            return
        if self.gcs is not None and not self.faults.disconnect:
            self._sendto(bytes(self._bridge_buf))
        self._bridge_buf.clear()

    def _rx_loop(self):
        while not self._stop.is_set():
            try:
                data, addr = self.sock.recvfrom(4096)
            except socket.timeout:
                continue
            except ConnectionResetError:
                # Windows: an earlier datagram to a GCS port that was not open yet came back as
                # ICMP "port unreachable", reported on the next recvfrom. Not fatal for UDP.
                continue
            except OSError:
                return
            if self.faults.disconnect:
                continue
            msgs = self.parser.feed(data)  # partial frames stay buffered for the next datagram
            if msgs and not self.fixed_gcs and self.gcs != addr:
                self.gcs = addr
                self.events.add("FC", "gcs_peer", f"{addr[0]}:{addr[1]}")
            for m in msgs:
                self.rx_count += 1
                self.received.append(m)
                if len(self.received) > 5000:
                    del self.received[:1000]
                self._handle(m)

    def _tx_loop(self):
        next_due = {k: 0.0 for k in self.rates}
        next_target = 0.0
        last = time.time()
        while not self._stop.is_set():
            now = time.time()
            dt = now - last
            last = now
            self._physics(dt)
            self.target.step(dt)
            if not self.faults.stale:
                for name, hz in self.rates.items():
                    if hz <= 0 or now < next_due[name]:
                        continue
                    next_due[name] = now + 1.0 / hz
                    if name == "HEARTBEAT" and self.faults.heartbeat_only_stop:
                        continue
                    self._send_telemetry(name)
                if now >= next_target and self.target_hz > 0:
                    next_target = now + 1.0 / self.target_hz
                    self._send_camera()
                if self.faults.invalid and random.random() < 0.3:
                    self._send_invalid()
            self._flush_bridge()
            time.sleep(0.02)

    def _send_invalid(self):
        if self.gcs is None:
            return
        frame = bytearray(self.enc.encode("HEARTBEAT", custom_mode=self.v.mode, type=2, autopilot=3, base_mode=0, system_status=4, mavlink_version=3))
        frame[-1] ^= 0xFF  # bad CRC
        junk = bytes(random.getrandbits(8) for _ in range(17))
        self.sock.sendto(bytes(frame) + junk, self.gcs)
        self.events.add("FC", "invalid_tx", "corrupted frame + junk")

    def _boot_ms(self) -> int:
        return int((time.time() - self.t0) * 1000) & 0xFFFFFFFF

    def _send_telemetry(self, name: str):
        v = self.v
        base_mode = 1 | (128 if v.armed else 0) | 8 | 16
        if name == "HEARTBEAT":
            self._send("HEARTBEAT", custom_mode=v.mode, type=2, autopilot=3, base_mode=base_mode,
                       system_status=4 if v.armed else 3, mavlink_version=3)
        elif name == "SYS_STATUS":
            sensors = (1 << 5) | (1 << 21)
            self._send("SYS_STATUS", onboard_control_sensors_present=sensors, onboard_control_sensors_enabled=sensors,
                       onboard_control_sensors_health=sensors, load=300, voltage_battery=int(v.voltage * 1000),
                       current_battery=1250 if v.armed else 50, battery_remaining=int(v.battery_pct))
        elif name == "GPS_RAW_INT":
            self._send("GPS_RAW_INT", time_usec=int(time.time() * 1e6), lat=int(v.lat * 1e7), lon=int(v.lon * 1e7),
                       alt=int((v.home_alt_msl + v.alt_rel) * 1000), eph=80, epv=120, vel=int(v.groundspeed * 100),
                       cog=int(v.heading * 100), fix_type=v.fix, satellites_visible=v.sats)
        elif name == "GLOBAL_POSITION_INT":
            vn = v.groundspeed * math.cos(math.radians(v.heading))
            ve = v.groundspeed * math.sin(math.radians(v.heading))
            self._send("GLOBAL_POSITION_INT", time_boot_ms=self._boot_ms(), lat=int(v.lat * 1e7), lon=int(v.lon * 1e7),
                       alt=int((v.home_alt_msl + v.alt_rel) * 1000), relative_alt=int(v.alt_rel * 1000),
                       vx=int(vn * 100), vy=int(ve * 100), vz=int(-v.climb * 100), hdg=int(v.heading * 100) % 36000)
        elif name == "ATTITUDE":
            self._send("ATTITUDE", time_boot_ms=self._boot_ms(), roll=0.0, pitch=-0.05 if v.groundspeed > 0.5 else 0.0,
                       yaw=math.radians(v.heading if v.heading <= 180 else v.heading - 360))
        elif name == "VFR_HUD":
            self._send("VFR_HUD", airspeed=v.groundspeed, groundspeed=v.groundspeed, alt=v.home_alt_msl + v.alt_rel,
                       climb=v.climb, heading=int(v.heading), throttle=45 if v.armed else 0)
        elif name == "BATTERY_STATUS":
            cells = [int(v.voltage * 1000 / 4)] * 4 + [0xFFFF] * 6
            self._send("BATTERY_STATUS", current_consumed=1000, energy_consumed=-1, temperature=2500, voltages=cells,
                       current_battery=1250, id=0, battery_function=1, type=3, battery_remaining=int(v.battery_pct))
        elif name == "HOME_POSITION":
            self._send("HOME_POSITION", latitude=int(v.home_lat * 1e7), longitude=int(v.home_lon * 1e7),
                       altitude=int(v.home_alt_msl * 1000), q=[1, 0, 0, 0])
        elif name == "EXTENDED_SYS_STATE":
            # MAV_LANDED_STATE: 1 ON_GROUND, 2 IN_AIR
            self._send("EXTENDED_SYS_STATE", vtol_state=0, landed_state=1 if v.alt_rel < 0.2 and v.climb <= 0.0 else 2)
        elif name == "EKF_STATUS_REPORT":
            flags = 0x01 | 0x02 | 0x04 | 0x08 | 0x10 | 0x20 | 0x40 if v.fix >= 3 else 0x01
            self._send("EKF_STATUS_REPORT", velocity_variance=0.1, pos_horiz_variance=0.1, pos_vert_variance=0.1,
                       compass_variance=0.05, terrain_alt_variance=0.0, flags=flags)

    def _send_camera(self):
        self._send("HEARTBEAT", enc=self.cam_enc, custom_mode=0, type=30, autopilot=8, base_mode=0, system_status=4, mavlink_version=3)
        t = self.target
        if t.mode == "stale":
            return
        if t.mode == "sentinel":
            lat_i = lon_i = alt_i = INT32_MAX
        elif t.mode == "invalid":
            lat_i, lon_i, alt_i = 950_000_000, 0, 0
        else:
            lat_i, lon_i, alt_i = int(t.lat * 1e7), int(t.lon * 1e7), int(t.alt_msl * 1000)
        v = self.v
        self._send("CAMERA_FOV_STATUS", enc=self.cam_enc, time_boot_ms=self._boot_ms(),
                   lat_camera=int(v.lat * 1e7), lon_camera=int(v.lon * 1e7), alt_camera=int((v.home_alt_msl + v.alt_rel) * 1000),
                   lat_image=lat_i, lon_image=lon_i, alt_image=alt_i, q=[1, 0, 0, 0], hfov=62.0, vfov=36.0)

    # ------------------------------------------------------------------ physics
    def _move_toward(self, lat, lon, alt_rel, dt):
        v = self.v
        dist, brg = distance_bearing(v.lat, v.lon, lat, lon)
        step = min(dist, v.speed_limit * dt)
        if dist > 0.05:
            v.lat, v.lon = destination(v.lat, v.lon, brg, step)
            v.heading = brg
        v.groundspeed = step / dt if dt > 0 else 0.0
        dz = alt_rel - v.alt_rel
        climb = max(-2.5, min(2.5, dz / max(dt, 1e-3))) if abs(dz) > 0.05 else 0.0
        v.alt_rel += climb * dt
        v.climb = climb
        return dist

    def _physics(self, dt):
        v = self.v
        if v.armed:
            v.battery_pct = max(0.0, v.battery_pct - 0.004 * dt)
            v.voltage = 14.0 + 2.4 * v.battery_pct / 100
        mode = MODE_NAMES.get(v.mode, "")
        if not v.armed:
            v.groundspeed = v.climb = 0.0
            return
        if mode == "GUIDED" and v.guided_target:
            self._move_toward(*v.guided_target, dt)
        elif mode == "RTL":
            if self._move_toward(v.home_lat, v.home_lon, max(v.alt_rel, 15.0), dt) < 1.0:
                v.mode = MODES["LAND"]
        elif mode == "LAND":
            self._move_toward(v.lat, v.lon, 0.0, dt)
            if v.alt_rel <= 0.1:
                v.alt_rel, v.armed = 0.0, False
                self.events.add("FC", "landed", "disarmed")
        elif mode == "AUTO":
            items = [m for m in v.mission[1:] if m["command"] == 16]
            if v.mission_seq < len(v.mission):
                wp = v.mission[v.mission_seq]
                if self._move_toward(wp["x"] / 1e7, wp["y"] / 1e7, wp["z"], dt) < 2.0:
                    self._send("MISSION_ITEM_REACHED", seq=v.mission_seq)
                    v.mission_seq += 1
                    self._send("MISSION_CURRENT", seq=min(v.mission_seq, len(v.mission) - 1))
            elif not items:
                v.groundspeed = 0.0
        else:
            v.groundspeed = v.climb = 0.0

    # ------------------------------------------------------------------ commands
    def _ack(self, command: int, result: int):
        if self.faults.no_ack:
            self.events.add("FC", "ack_suppressed", f"cmd={command}")
            return
        self._send("COMMAND_ACK", command=command, result=result)
        self.events.add("FC", "ack", f"cmd={command} result={result}")

    def _handle(self, m: mav.Message):
        name = m.name
        if name == "HEARTBEAT":
            return
        self.events.add("FC", "rx", f"{name} from {m.sysid}/{m.compid} " + _short(m.values))
        tgt = m.values.get("target_system")
        if tgt is not None and tgt not in (0, self.sysid):
            return
        v = self.v
        if name == "COMMAND_LONG":
            c = m.command
            if c == CMD_SET_MODE:
                mode = int(m.param2)
                if mode in MODE_NAMES:
                    v.mode = mode
                    if MODE_NAMES[mode] in ("LOITER", "GUIDED"):
                        v.guided_target = None
                    if MODE_NAMES[mode] == "AUTO":
                        v.mission_seq = 1
                    self.events.add("FC", "mode", MODE_NAMES[mode])
                    self._ack(c, MAV_RESULT_ACCEPTED)
                else:
                    self._ack(c, MAV_RESULT_DENIED)
            elif c == CMD_ARM:
                v.armed = m.param1 == 1.0
                self._ack(c, MAV_RESULT_ACCEPTED)
            elif c == CMD_TAKEOFF:
                if v.armed and MODE_NAMES.get(v.mode) == "GUIDED":
                    v.guided_target = (v.lat, v.lon, float(m.param7))
                    self._ack(c, MAV_RESULT_ACCEPTED)
                else:
                    self._ack(c, MAV_RESULT_FAILED)
            elif c == CMD_CHANGE_SPEED:
                if m.param2 > 0:
                    v.speed_limit = float(m.param2)
                self._ack(c, MAV_RESULT_ACCEPTED)
            elif c == CMD_MSG_INTERVAL:
                self._ack(c, MAV_RESULT_ACCEPTED)
            elif c == CMD_MOTOR_TEST:
                # ArduPilot refuses motor test while armed; nothing spins in the simulator.
                ok = not v.armed and v.alt_rel < 1.0
                self.events.add("FC", "motor_test", f"motor={int(m.param1)} throttle={m.param3:.0f}% "
                                f"time={m.param4:.1f}s count={int(m.param5)} {'ok' if ok else 'refused'}")
                self._ack(c, MAV_RESULT_ACCEPTED if ok else MAV_RESULT_FAILED)
            elif c == CMD_RTL:
                v.mode = MODES["RTL"]
                self._ack(c, MAV_RESULT_ACCEPTED)
            else:
                self._ack(c, MAV_RESULT_UNSUPPORTED)
        elif name == "SET_POSITION_TARGET_GLOBAL_INT":
            if MODE_NAMES.get(v.mode) == "GUIDED" and v.armed:
                v.guided_target = (m.lat_int / 1e7, m.lon_int / 1e7, float(m.alt))
            else:
                self.events.add("FC", "setpoint_ignored", f"mode={MODE_NAMES.get(v.mode)} armed={v.armed}")
        elif name == "MISSION_REQUEST_LIST":
            self._send("MISSION_COUNT", count=len(v.mission), target_system=m.sysid, target_component=m.compid)
        elif name in ("MISSION_REQUEST_INT", "MISSION_REQUEST"):
            seq = m.seq
            if 0 <= seq < len(v.mission):
                it = dict(v.mission[seq])
                it.update(seq=seq, target_system=m.sysid, target_component=m.compid, current=1 if seq == 0 else 0)
                self._send("MISSION_ITEM_INT", **it)
        elif name == "MISSION_COUNT":
            self._upload = {"count": m.count, "items": [None] * m.count, "src": (m.sysid, m.compid)}
            if m.count == 0:
                v.mission = []
                self._send("MISSION_ACK", target_system=m.sysid, target_component=m.compid, type=0)
            else:
                self._send("MISSION_REQUEST_INT", seq=0, target_system=m.sysid, target_component=m.compid)
        elif name == "MISSION_ITEM_INT" and self._upload:
            up = self._upload
            if 0 <= m.seq < up["count"]:
                up["items"][m.seq] = {k: m.values[k] for k in ("param1", "param2", "param3", "param4", "x", "y", "z",
                                                               "command", "frame", "autocontinue")}
            nxt = next((i for i, x in enumerate(up["items"]) if x is None), None)
            if nxt is None:
                v.mission = up["items"]
                self._upload = None
                self._send("MISSION_ACK", target_system=m.sysid, target_component=m.compid, type=0)
                self.events.add("FC", "mission_uploaded", f"{len(v.mission)} items")
            else:
                self._send("MISSION_REQUEST_INT", seq=nxt, target_system=m.sysid, target_component=m.compid)

    def _default_mission(self) -> List[dict]:
        lat, lon = self.v.home_lat, self.v.home_lon
        pts = [(lat, lon, 0.0)] + [destination(lat, lon, b, d) + (a,) for b, d, a in ((0, 150, 30), (90, 200, 35), (200, 120, 30))]
        return [{"param1": 0.0, "param2": 0.0, "param3": 0.0, "param4": 0.0, "x": int(p[0] * 1e7), "y": int(p[1] * 1e7),
                 "z": float(p[2]), "command": 16, "frame": 0 if i == 0 else 6, "autocontinue": 1} for i, p in enumerate(pts)]


def _short(values: dict) -> str:
    keep = ("command", "param1", "param2", "seq", "count", "lat_int", "lon_int", "alt", "type", "result")
    return " ".join(f"{k}={values[k]:.4g}" if isinstance(values[k], float) else f"{k}={values[k]}" for k in keep if k in values)
