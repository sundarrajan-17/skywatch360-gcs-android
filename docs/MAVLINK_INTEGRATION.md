# MAVLink 2 Integration

## Transport

* UDP, one socket. Two modes selected by `mavRemoteHost`:
  * **client** (host set): send to `host:remotePort`, receive on the same socket (`localPort` 0 =
    ephemeral). Used for the simulator/SITL (`10.0.2.2:14560` from the emulator, `127.0.0.1` on
    loopback). With `mavAcceptAnyPeer=false`, datagrams from other addresses are dropped and counted.
  * **server** (host blank): bind `localPort` (default 14550) and reply to the address that sent
    the last valid frame. Typical for telemetry radios/companion routers streaming to the GCS.
* "UDP RECEIVING" only means datagrams arrive. **Vehicle CONNECTED requires a heartbeat** from the
  vehicle selected by `VehicleSelector`: the first heartbeat with a vehicle MAV_TYPE (not GCS,
  camera, gimbal, ADS-B, onboard controller, …) and `autopilot != INVALID`. Its source sysid/compid
  become the command target (nothing is configured). Heartbeats from other vehicles are logged once
  and ignored while the selected one is alive; after 10 s of silence the next valid vehicle is
  selected. Commands are not sent before a vehicle is detected. In server mode the reply address is
  learned only from the selected vehicle's frames.
* GCS heartbeat (type GCS, autopilot INVALID) at 1 Hz from sysid 255 / compid 190.
* **Datagram ≠ frame.** Serial-to-UDP bridges (telemetry radios with Wi-Fi, ESP8266/ESP32
  bridges, some companion routers) pack the serial byte stream into datagrams of a fixed size, so
  a MAVLink frame can start in one datagram and end in the next. The parser keeps the partial
  frame until the rest arrives (one parser per source address). Earlier versions reset the
  parser after every datagram, losing every split frame; at ~1 Hz heartbeats this produced the
  periodic "TELEMETRY STALE" for a few seconds every 20–40 s. The heartbeat timeout (3 s) was not
  changed.
* While the app is in front it holds a Wi-Fi low-latency lock (high-performance before Android 10)
  and a multicast lock, so the radio's power save does not hold back incoming UDP.

### Link diagnostics (System → Event log, category MAVLINK)
* `Heartbeat gap N ms: during gap … datagrams, … frames, … CRC errors, … dropped bytes, … reassembled`
  for any vehicle-heartbeat interval above 1.8 s;
* `Link CONNECTED -> STALE: last vehicle heartbeat … ago, last datagram … ago, rx …, CRC errors …,
  receive errors …` and `Link STALE -> CONNECTED: recovered after … ms`;
* every 10 s (DEBUG): packets/s, frames/s, heartbeats, CRC errors, dropped bytes, reassembled
  frames, unknown messages, foreign-peer datagrams, receive errors.
HOME → Status shows HB AGE and RX RATE live.

### Landed state
`EXTENDED_SYS_STATE` (245) is requested at 1 Hz. When the autopilot reports `landed_state`, the
GCS uses it for "on the ground" (TAKEOFF, DISARM, MOTOR TEST); otherwise a disarmed vehicle counts
as on the ground and an armed one uses altitude < 1 m and ground speed < 1 m/s.

## Codec

Own implementation (`mavlink/MavlinkCodec.kt`, `MavMessages.kt`): MAVLink 2 and v1 parsing, X.25
CRC with CRC_EXTRA, trailing-zero payload truncation on send and zero-padding on receive,
resynchronisation after CRC errors, unknown message IDs skipped and counted. Signed frames are
parsed (signature skipped, **not verified**).

### Verification of layouts

`simulator/skywatch_sim/mavlink2.py` declares the same fields in wire order and **recomputes every
CRC_EXTRA from the field list** (same algorithm as pymavlink) at import, failing if it differs from
the value published in common.xml/ardupilotmega.xml. All 24 messages match. Kotlin unit tests then
compare byte-for-byte against frames produced by that Python codec.

| Message | ID | Len | CRC_EXTRA | Direction |
|---|---|---|---|---|
| HEARTBEAT | 0 | 9 | 50 | both |
| SYS_STATUS | 1 | 31 | 124 | in |
| GPS_RAW_INT | 24 | 30 | 24 | in |
| ATTITUDE | 30 | 28 | 39 | in |
| GLOBAL_POSITION_INT | 33 | 28 | 104 | in |
| MISSION_REQUEST | 40 | 4 | 230 | in |
| MISSION_CURRENT | 42 | 2 | 28 | in |
| MISSION_REQUEST_LIST | 43 | 2 | 132 | out |
| MISSION_COUNT | 44 | 4 | 221 | both |
| MISSION_CLEAR_ALL | 45 | 2 | 232 | (defined) |
| MISSION_ITEM_REACHED | 46 | 2 | 11 | in |
| MISSION_ACK | 47 | 3 | 153 | both |
| MISSION_REQUEST_INT | 51 | 4 | 196 | both |
| MISSION_ITEM_INT | 73 | 37 | 38 | both |
| VFR_HUD | 74 | 20 | 20 | in |
| COMMAND_LONG | 76 | 33 | 152 | out |
| COMMAND_ACK | 77 | 3 | 143 | in |
| SET_POSITION_TARGET_GLOBAL_INT | 86 | 53 | 5 | out |
| BATTERY_STATUS | 147 | 36 | 154 | in |
| EKF_STATUS_REPORT (ardupilotmega) | 193 | 22 | 71 | in |
| HOME_POSITION | 242 | 52 | 104 | in |
| EXTENDED_SYS_STATE | 245 | 2 | 130 | in |
| STATUSTEXT | 253 | 51 | 83 | in |
| CAMERA_FOV_STATUS | 271 | 52 | 22 | in |

## Units and conventions

| Field | Scaling used |
|---|---|
| lat/lon (`*_INT`, `lat_image`…) | degE7 → `/1e7` |
| `GLOBAL_POSITION_INT.alt` / `relative_alt` | mm → m (MSL / above home) |
| `hdg` | cdeg, `UINT16_MAX` = unknown |
| `SYS_STATUS.voltage_battery` | mV, `UINT16_MAX` = unknown; `current_battery` cA, −1 unknown; `battery_remaining` −1 unknown |
| `GPS_RAW_INT.eph` | HDOP×100, `UINT16_MAX` unknown; `satellites_visible` 255 unknown |
| `CAMERA_FOV_STATUS.lat_image/lon_image` | degE7; **`INT32_MAX` = no ground intersection** → rejected |
| `alt_image` | mm AMSL, `INT32_MAX` unknown |

## Commands

| Action | Message | Parameters |
|---|---|---|
| Mode change (GUIDED/LOITER/RTL/AUTO) | COMMAND_LONG `MAV_CMD_DO_SET_MODE` (176) | p1 = 1 (custom mode enabled), p2 = ArduCopter mode number |
| Follow speed limit | `MAV_CMD_DO_CHANGE_SPEED` (178) | p1 = 1 (ground speed), p2 = m/s, p3 = −1 |
| Telemetry rates | `MAV_CMD_SET_MESSAGE_INTERVAL` (511) | p1 = msg id, p2 = interval µs |
| Follow setpoint | `SET_POSITION_TARGET_GLOBAL_INT` | frame 6 (GLOBAL_RELATIVE_ALT_INT), type_mask 0x0DF8 (position only) |
| Mission | MISSION_REQUEST_LIST / COUNT / REQUEST_INT / ITEM_INT / ACK | mission type 0 |

`CommandManager`: one in-flight instance per command ID (ACKs carry only the ID), 1.5 s ACK
timeout, 3 attempts with `confirmation` 0,1,2; outcomes ACCEPTED, TEMPORARILY_REJECTED, DENIED,
UNSUPPORTED, FAILED, IN_PROGRESS, CANCELLED, TIMEOUT, NOT_SENT. Every request and result is logged.

ArduCopter mode numbers used: STABILIZE 0, ALT_HOLD 2, AUTO 3, GUIDED 4, LOITER 5, RTL 6, LAND 9,
POSHOLD 16, BRAKE 17, SMART_RTL 21 (full table in `MavConstants.kt`).

## CAMERA_FOV_STATUS routing — to be confirmed on hardware

The GCS accepts it from the configured vehicle **system** ID and any component (the camera itself
is typically compid 100; ArduPilot's AP_Camera/AP_Mount may also emit it from compid 1). Camera
`HEARTBEAT` (type CAMERA) only sets "camera present"; it never provides target coordinates.
Confirm with the real system: emitting component, rate (request at 5 Hz via SET_MESSAGE_INTERVAL
is attempted), and whether the Viewpro image-centre point is the tracked object or merely the
boresight ground intersection.

## Not implemented / not verified

* MAVLink 2 signing verification; PARAM protocol; fence/rally download; FTP.
* Behaviour against real ArduCopter firmware has **not** been tested (no hardware/SITL run in this
  environment). Use docs/WINDOWS_SETUP.md § SITL.
