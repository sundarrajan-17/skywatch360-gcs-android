"""Minimal, dependency-free MAVLink 2 codec used by the XAG SKYWATCH GCS Windows simulator.

Only the messages the GCS uses are defined. Field lists are given in *wire order*
(sorted by type size, as the MAVLink generator does) and CRC_EXTRA values are
recomputed from those field lists at import time and compared with the values
published in common.xml / ardupilotmega.xml. A mismatch raises immediately, so a
typo in a layout cannot silently produce frames ArduPilot would reject.
"""
from __future__ import annotations

import struct
from dataclasses import dataclass, field
from typing import Dict, List, Optional, Tuple

STX_V2 = 0xFD
STX_V1 = 0xFE

_TYPES = {
    "uint8_t": ("B", 1), "int8_t": ("b", 1), "char": ("s", 1),
    "uint16_t": ("H", 2), "int16_t": ("h", 2),
    "uint32_t": ("I", 4), "int32_t": ("i", 4), "float": ("f", 4),
    "uint64_t": ("Q", 8), "int64_t": ("q", 8), "double": ("d", 8),
}


def x25_accumulate(data: bytes, crc: int = 0xFFFF) -> int:
    for b in data:
        tmp = b ^ (crc & 0xFF)
        tmp = (tmp ^ (tmp << 4)) & 0xFF
        crc = ((crc >> 8) ^ (tmp << 8) ^ (tmp << 3) ^ (tmp >> 4)) & 0xFFFF
    return crc


@dataclass
class Field:
    type: str
    name: str
    count: int = 0  # array length, 0 = scalar

    @property
    def size(self) -> int:
        return _TYPES[self.type][1] * max(1, self.count)

    @property
    def fmt(self) -> str:
        code, _ = _TYPES[self.type]
        if self.type == "char":
            return f"{self.count}s"
        return f"{self.count}{code}" if self.count else code


@dataclass
class MsgDef:
    id: int
    name: str
    fields: List[Field]
    published_crc_extra: int
    crc_extra: int = 0
    fmt: str = ""
    length: int = 0

    def __post_init__(self):
        self.fmt = "<" + "".join(f.fmt for f in self.fields)
        self.length = struct.calcsize(self.fmt)
        self.crc_extra = compute_crc_extra(self.name, self.fields)


def compute_crc_extra(name: str, fields: List[Field]) -> int:
    crc = x25_accumulate((name + " ").encode())
    for f in fields:
        crc = x25_accumulate((f.type + " ").encode(), crc)
        crc = x25_accumulate((f.name + " ").encode(), crc)
        if f.count:
            crc = x25_accumulate(bytes([f.count]), crc)
    return (crc & 0xFF) ^ (crc >> 8)


def _f(spec: str) -> List[Field]:
    out = []
    for item in spec.split(","):
        t, n = item.split()
        cnt = 0
        if "[" in n:
            n, c = n.rstrip("]").split("[")
            cnt = int(c)
        out.append(Field(t, n, cnt))
    return out


_DEFS = [
    (0, "HEARTBEAT", "uint32_t custom_mode,uint8_t type,uint8_t autopilot,uint8_t base_mode,uint8_t system_status,uint8_t mavlink_version", 50),
    (1, "SYS_STATUS", "uint32_t onboard_control_sensors_present,uint32_t onboard_control_sensors_enabled,uint32_t onboard_control_sensors_health,uint16_t load,uint16_t voltage_battery,int16_t current_battery,uint16_t drop_rate_comm,uint16_t errors_comm,uint16_t errors_count1,uint16_t errors_count2,uint16_t errors_count3,uint16_t errors_count4,int8_t battery_remaining", 124),
    (24, "GPS_RAW_INT", "uint64_t time_usec,int32_t lat,int32_t lon,int32_t alt,uint16_t eph,uint16_t epv,uint16_t vel,uint16_t cog,uint8_t fix_type,uint8_t satellites_visible", 24),
    (30, "ATTITUDE", "uint32_t time_boot_ms,float roll,float pitch,float yaw,float rollspeed,float pitchspeed,float yawspeed", 39),
    (33, "GLOBAL_POSITION_INT", "uint32_t time_boot_ms,int32_t lat,int32_t lon,int32_t alt,int32_t relative_alt,int16_t vx,int16_t vy,int16_t vz,uint16_t hdg", 104),
    (40, "MISSION_REQUEST", "uint16_t seq,uint8_t target_system,uint8_t target_component", 230),
    (42, "MISSION_CURRENT", "uint16_t seq", 28),
    (43, "MISSION_REQUEST_LIST", "uint8_t target_system,uint8_t target_component", 132),
    (44, "MISSION_COUNT", "uint16_t count,uint8_t target_system,uint8_t target_component", 221),
    (45, "MISSION_CLEAR_ALL", "uint8_t target_system,uint8_t target_component", 232),
    (46, "MISSION_ITEM_REACHED", "uint16_t seq", 11),
    (47, "MISSION_ACK", "uint8_t target_system,uint8_t target_component,uint8_t type", 153),
    (51, "MISSION_REQUEST_INT", "uint16_t seq,uint8_t target_system,uint8_t target_component", 196),
    (73, "MISSION_ITEM_INT", "float param1,float param2,float param3,float param4,int32_t x,int32_t y,float z,uint16_t seq,uint16_t command,uint8_t target_system,uint8_t target_component,uint8_t frame,uint8_t current,uint8_t autocontinue", 38),
    (74, "VFR_HUD", "float airspeed,float groundspeed,float alt,float climb,int16_t heading,uint16_t throttle", 20),
    (75, "COMMAND_INT", "float param1,float param2,float param3,float param4,int32_t x,int32_t y,float z,uint16_t command,uint8_t target_system,uint8_t target_component,uint8_t frame,uint8_t current,uint8_t autocontinue", 158),
    (76, "COMMAND_LONG", "float param1,float param2,float param3,float param4,float param5,float param6,float param7,uint16_t command,uint8_t target_system,uint8_t target_component,uint8_t confirmation", 152),
    (77, "COMMAND_ACK", "uint16_t command,uint8_t result", 143),
    (86, "SET_POSITION_TARGET_GLOBAL_INT", "uint32_t time_boot_ms,int32_t lat_int,int32_t lon_int,float alt,float vx,float vy,float vz,float afx,float afy,float afz,float yaw,float yaw_rate,uint16_t type_mask,uint8_t target_system,uint8_t target_component,uint8_t coordinate_frame", 5),
    (147, "BATTERY_STATUS", "int32_t current_consumed,int32_t energy_consumed,int16_t temperature,uint16_t voltages[10],int16_t current_battery,uint8_t id,uint8_t battery_function,uint8_t type,int8_t battery_remaining", 154),
    (193, "EKF_STATUS_REPORT", "float velocity_variance,float pos_horiz_variance,float pos_vert_variance,float compass_variance,float terrain_alt_variance,uint16_t flags", 71),
    (242, "HOME_POSITION", "int32_t latitude,int32_t longitude,int32_t altitude,float x,float y,float z,float q[4],float approach_x,float approach_y,float approach_z", 104),
    (245, "EXTENDED_SYS_STATE", "uint8_t vtol_state,uint8_t landed_state", 130),
    (253, "STATUSTEXT", "uint8_t severity,char text[50]", 83),
    (271, "CAMERA_FOV_STATUS", "uint32_t time_boot_ms,int32_t lat_camera,int32_t lon_camera,int32_t alt_camera,int32_t lat_image,int32_t lon_image,int32_t alt_image,float q[4],float hfov,float vfov", 22),
]

MESSAGES: Dict[int, MsgDef] = {}
BY_NAME: Dict[str, MsgDef] = {}
for _id, _name, _spec, _crc in _DEFS:
    _m = MsgDef(_id, _name, _f(_spec), _crc)
    if _m.crc_extra != _crc:
        raise AssertionError(f"{_name}: computed CRC_EXTRA {_m.crc_extra} != published {_crc}")
    MESSAGES[_id] = _m
    BY_NAME[_name] = _m


@dataclass
class Message:
    name: str
    values: Dict[str, object]
    sysid: int = 0
    compid: int = 0
    frame_seq: int = 0  # not "seq": several payloads have a "seq" field, read via attribute access

    @property
    def id(self) -> int:
        return BY_NAME[self.name].id

    def __getattr__(self, item):
        try:
            return self.values[item]
        except KeyError as e:
            raise AttributeError(item) from e


def pack_payload(name: str, **values) -> bytes:
    m = BY_NAME[name]
    args = []
    for f in m.fields:
        v = values.get(f.name, 0)
        if f.type == "char":
            v = v.encode() if isinstance(v, str) else (v or b"")
            args.append(v[: f.count])
        elif f.count:
            seq = list(v) if v else []
            seq = (seq + [0] * f.count)[: f.count]
            args.extend(seq)
        else:
            args.append(v)
    return struct.pack(m.fmt, *args)


def unpack_payload(msg_id: int, payload: bytes) -> Dict[str, object]:
    m = MESSAGES[msg_id]
    padded = payload[: m.length] + bytes(max(0, m.length - len(payload)))
    raw = list(struct.unpack(m.fmt, padded))
    out: Dict[str, object] = {}
    for f in m.fields:
        if f.type == "char":
            out[f.name] = raw.pop(0).split(b"\0", 1)[0].decode(errors="replace")
        elif f.count:
            out[f.name] = [raw.pop(0) for _ in range(f.count)]
        else:
            out[f.name] = raw.pop(0)
    return out


class Encoder:
    def __init__(self, sysid: int, compid: int):
        self.sysid = sysid
        self.compid = compid
        self.seq = 0

    def encode(self, name: str, sysid: Optional[int] = None, compid: Optional[int] = None, **values) -> bytes:
        m = BY_NAME[name]
        payload = pack_payload(name, **values)
        n = len(payload)
        while n > 1 and payload[n - 1] == 0:  # MAVLink 2 trailing-zero truncation
            n -= 1
        payload = payload[:n]
        hdr = bytes([n, 0, 0, self.seq & 0xFF,
                     (self.sysid if sysid is None else sysid) & 0xFF,
                     (self.compid if compid is None else compid) & 0xFF,
                     m.id & 0xFF, (m.id >> 8) & 0xFF, (m.id >> 16) & 0xFF])
        crc = x25_accumulate(hdr + payload)
        crc = x25_accumulate(bytes([m.crc_extra]), crc)
        self.seq = (self.seq + 1) & 0xFF
        return bytes([STX_V2]) + hdr + payload + struct.pack("<H", crc)


@dataclass
class ParserStats:
    frames_ok: int = 0
    crc_errors: int = 0
    unknown: int = 0
    dropped_bytes: int = 0


class Parser:
    """Stream parser for MAVLink v1/v2. Frames with unknown IDs are counted and skipped
    because their CRC cannot be validated without CRC_EXTRA."""

    def __init__(self):
        self.buf = bytearray()
        self.stats = ParserStats()

    def feed(self, data: bytes) -> List[Message]:
        self.buf.extend(data)
        out: List[Message] = []
        while True:
            start = next((i for i, b in enumerate(self.buf) if b in (STX_V1, STX_V2)), None)
            if start is None:
                self.stats.dropped_bytes += len(self.buf)
                self.buf.clear()
                return out
            if start:
                self.stats.dropped_bytes += start
                del self.buf[:start]
            if len(self.buf) < 3:
                return out
            v2 = self.buf[0] == STX_V2
            plen = self.buf[1]
            hlen = 10 if v2 else 6
            sig = 13 if (v2 and self.buf[2] & 0x01) else 0
            total = hlen + plen + 2 + sig
            if len(self.buf) < total:
                return out
            frame = bytes(self.buf[:total])
            if v2:
                seq, sysid, compid = frame[4], frame[5], frame[6]
                msg_id = frame[7] | (frame[8] << 8) | (frame[9] << 16)
            else:
                seq, sysid, compid, msg_id = frame[2], frame[3], frame[4], frame[5]
            m = MESSAGES.get(msg_id)
            if m is None:
                self.stats.unknown += 1
                del self.buf[:total]
                continue
            crc = x25_accumulate(frame[1: hlen + plen])
            crc = x25_accumulate(bytes([m.crc_extra]), crc)
            got = frame[hlen + plen] | (frame[hlen + plen + 1] << 8)
            if crc != got:
                self.stats.crc_errors += 1
                del self.buf[:1]
                continue
            del self.buf[:total]
            self.stats.frames_ok += 1
            payload = frame[hlen: hlen + plen]
            out.append(Message(m.name, unpack_payload(msg_id, payload), sysid, compid, seq))
