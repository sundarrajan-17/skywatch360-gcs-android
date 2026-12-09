# XAG SKYWATCH 360 GCS — UI redesign and bug fixes (2026-12-08)

Work was done on the existing source. No protocol was replaced, no feature was removed and no
dependency was added. Video, MAVLink and camera processing stay on separate coroutines; nothing
new runs on the main thread.

## 1. UI redesign (hand-drawn reference layout)

* **Header**: ☰ menu button, title "XAG SKYWATCH 360 GCS" with the current page, and status chips:
  VEHICLE, MAVLINK UDP, MODE, BATTERY, GPS, ALT REL/MSL, GND SPD, CAMERA, TRACKING, FOLLOW, GCS TIME.
  The chips scroll sideways on narrow screens instead of being clipped.
* **Navigation**: a modal drawer with HOME, MAP, TRACKING, PAYLOAD, MISSION and SYSTEM. It closes
  after a choice, marks the selected page and shows it under the title. The old side rail is gone,
  so the page body gets the full width.
* **HOME**:
  * The video fills the area.
  * The map floats bottom-right as a picture-in-picture (about a third of the width):
    * ⤡ drag to resize it (22–60 % of the width);
    * ⇄ SWAP it with the video;
    * » collapse it, then « restore it.
  * The map keeps tap = fly to here, plus zoom, recenter and layers.
  * The player and the map are never recreated when swapped or resized.
  * The STATUS column on the right shows, one value per line: link, mode, armed, lat, lon,
    alt rel, alt MSL, heading, ground speed, climb, GPS, sats, target distance, battery,
    heartbeat age, RX rate, last command, last autopilot message.
  * Bottom bar: ARM · MOTOR TEST · TAKEOFF · GUIDED · FOLLOW · FOLLOW STOP · LOITER · MISSION · RTL,
    plus ACK while follow is latched.
    * The buttons are equal-width with two-line labels, so nothing is clipped.
    * Colour coding: red = ARM/RTL/FOLLOW STOP, amber = MOTOR TEST/LOITER, cyan = flight modes,
      green = FOLLOW.
* **Video overlay**: camera status, sensor, recording, zoom, pan/tilt, the crosshair and
  +/−/STOP are kept. It adds TRACK POINT, TRACK BOX, SRC (AUTO/EO/IR) and STOP TRACK, plus the
  camera-reported tracking state.

## 2. Camera tracking: root causes and fixes

| # | Root cause | Fix |
|---|---|---|
| 1 | There was **no start-tracking command** at all, only STOP TRACK | Point start uses the operator's `BuildTrackingCommand` frame byte-for-byte (frame 0x31 · A2 0 · C2 0 · E2 `0A X Y`). Box start uses E2 `0B`/`0C`. An explicit EO/IR source first sends E1 `src 03 00` (ArduPilot sequence) |
| 2 | A tap on the video went to an **unused callback**, so it did nothing | TRACK POINT (tap) / TRACK BOX (drag) on the video, and TRACK CENTRE on PAYLOAD. Touches are converted to picture coordinates without the letter-box bars, then to ±960/±540 |
| 3 | The GCS **cancelled tracking itself**: every focus loss, screen change or pause sent a gimbal "rate 0" frame, and on Viewpro a rate command takes the gimbal away from the tracker | Automatic stops are sent only if the GCS was actually moving or zooming the gimbal. The operator's STOP / STOP ALL still always sends |
| 4 | **No status decoding**: the tracking state could not be shown | The status request (frame 0x00) is polled every 200 ms. Frame 0x40 is decoded for tracker state, yaw/pitch, sensor, recording and zoom (ArduPilot layout). The value goes to "not reported" after 2 s without a reply. The tracking state is shown only as the camera reports it; a sent command is shown as "START SENT", never as "TRACKING" |
| 5 | Failures were silent | A start is refused with a reason if the camera is disconnected or the protocol has no tracking. Send failures, LOST and disconnects are shown on the overlay and in the Event log |

IP/port are unchanged (System → Configuration). Packets and checksums are golden-tested against
the samples, and the simulator verifies both checksums of every frame.

## 3. MOTOR TEST: root causes and fixes

| # | Root cause | Fix |
|---|---|---|
| 1 | The button was **disabled by an on-ground guess** (alt < 1 m and speed < 1 m/s). On a bench, barometer drift and GPS speed noise often break that, so the button looked dead | "On the ground" now uses the autopilot's own `EXTENDED_SYS_STATE.landed_state` (requested at 1 Hz). Without it, a disarmed aircraft counts as on the ground |
| 2 | The button was **silently disabled** while the link was briefly stale (see § 4) | The button stays pressable. Pressing it checks link, disarmed and on-ground; if one fails, it explains why and sends nothing |
| 3 | The label was clipped | Two-line equal-width buttons |
| 4 | A rejection showed no reason | The result shows ACCEPTED, or FAILED/DENIED with the autopilot's STATUSTEXT received after the request, or TIMEOUT. The button shows "MOTOR TEST…" while waiting |

The command is unchanged: `MAV_CMD_DO_MOTOR_TEST` (209), motor 1, throttle type percent, 12 %,
2 s, 4 motors, in sequence order (A→B→C→D). It goes to the configured vehicle sysid/compid and
the ACK is matched by command ID. It needs an explicit "YES, TEST" in a dialog that says to
remove the propellers. Nothing bypasses ArduPilot's own motor-test checks (arming state, safety
switch, RC calibration). Nothing starts motors automatically.

## 4. Telemetry STALE every 20–30 s: root cause and fix

**Root cause:** `UdpMavlinkLink` reset the MAVLink parser after **every datagram**. Serial-to-UDP
bridges (radios with Wi-Fi, ESP bridges, routers) pack the serial byte stream into datagrams by
size or time, so a frame often starts in one datagram and ends in the next. Every split frame
was thrown away. With heartbeats at 1 Hz, each heartbeat had a fixed chance of being split. When
3 s passed without a whole heartbeat, the link went STALE, and the next whole heartbeat brought
it back a few seconds later. This matches the reported pattern of STALE every 20–30 s for about
5 s.

Reproduced in the simulator (`--bridge-chunk 64`): the old reset-per-datagram behaviour lost
about 35 % of all frames, including heartbeats. The new parser lost none.

**Fix:**
* One persistent parser per source address; partial frames are kept until the rest arrives.
* Garbage and false start bytes resync one byte at a time.
* The heartbeat timeout was **not** changed (3 s).

**Also added:**
* A Wi-Fi low-latency lock and a multicast lock while the app is in front.
* `LinkMonitor` diagnostics in the Event log:
  * heartbeat gaps over 1.8 s, with datagram/frame/CRC/dropped/reassembled counts during the gap;
  * every link state change, with heartbeat and datagram age;
  * recovery time;
  * a 10-s reception summary.
* HB AGE and RX RATE on HOME.

## 5. Modified files

App:
* `mavlink/MavlinkCodec.kt`
* `mavlink/UdpMavlinkLink.kt`
* `mavlink/MavMessages.kt`
* `vehicle/VehicleState.kt`
* `vehicle/LinkMonitor.kt` (new)
* `safety/ManualCommandChecks.kt`
* `GcsCore.kt`
* `MainActivity.kt`
* `camera/CameraProtocol.kt`
* `camera/ViewproA10TProtocol.kt`
* `camera/ViewproCameraClient.kt`
* `camera/CameraCommandQueue.kt`
* `camera/CameraController.kt`
* `ui/MainScreen.kt`
* `ui/screens/FlightScreen.kt`
* `ui/screens/OtherScreens.kt`
* `ui/video/VideoPanel.kt`
* `ui/map/TacticalMap.kt`
* `AndroidManifest.xml` (WAKE_LOCK, CHANGE_WIFI_MULTICAST_STATE)
* `res/values/strings.xml` (app name)

Tests:
* New: `ParserReassemblyTest`, `LinkMonitorTest`, `TrackingGeometryTest`,
  `LinkSoakSimulatorIntegrationTest`.
* Extended: `ViewproA10TProtocolTest`, `UdpLinkIntegrationTest`, `ManualCommandChecksTest`,
  `ViewproSimulatorIntegrationTest`, `NavigationTest`.

Simulator:
* `mavlink2.py` (EXTENDED_SYS_STATE)
* `fc_sim.py` (landed state, `--bridge-chunk`, persistent rx parser)
* `camera_sim.py` (Viewpro tracking, status reply, rate-cancels-tracking, LOST fault; SKYSIM TRACK)
* `__main__.py`
* `tests/test_simulator.py`

Docs:
* `ARCHITECTURE.md`
* `MAVLINK_INTEGRATION.md`
* `VIEWPRO_A10T_INTEGRATION.md`
* `HARDWARE_TEST_MANUAL.md` (1.5a/b soak, 1.21f–h motor test, 2.32–2.39 tracking, Appendix A)
* `TEST_PLAN_AND_REPORT.md`
* this file

## 6. Limitations (not verified here)

* No Android device or emulator is available in this environment. Install, launch, the drawer,
  the PiP and the bottom bar have been compiled and covered by the instrumented `NavigationTest`,
  but **not run on a screen**.
* The real A10T has not been tested. Frame 0x31 point tracking is taken from the operator's code.
  E1 source codes, box commands and the 0x40 status layout come from ArduPilot's driver. Whether
  this A10T firmware answers the status request is unknown. If it does not, tracking shows
  "START SENT — camera reports no status", which is honest but unconfirmed.
* The real flight controller and radio were not tested. The split-datagram cause is proven in
  simulation and matches the symptom. Confirm on the aircraft with HARDWARE_TEST_MANUAL 1.5a. If
  STALE persists, the new `Heartbeat gap` log line tells you whether data stopped arriving
  (radio/Wi-Fi) or arrived corrupted.
