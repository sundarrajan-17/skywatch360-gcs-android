# XAG SKYWATCH GCS — Real-Drone Verification Manual

Version 0.1.0 (app `versionName` 0.1.0) · ArduPilot Copter · Viewpro A10T

This manual is a step-by-step procedure for checking every GCS function against the real
aircraft, flight controller and camera. Work through the phases **in order**. Do not start a
phase until every test in the one before has passed.

| Phase | Where | Propellers | Covers |
|---|---|---|---|
| 0 | Office | — | install, configuration, ArduPilot parameters |
| 1 | Bench | **removed** | link, telemetry, commands, missions, failsafe wiring |
| 2 | Bench | **removed** | camera/gimbal, video, gestures |
| 3 | Field, aircraft on the ground | removed or aircraft secured | target coordinates, map, terrain, follow gates |
| 4 | Field, flight | fitted | mode commands, RTL, mission, link loss in flight |
| 5 | Field, flight | fitted | target follow |

Use the result sheet in §8. Mark each test **P** (pass), **F** (fail) or **N/A** (with a reason).
Export the GCS log after every session (§7).

---

## 1. Safety rules (read before any test)

1. **The RC transmitter is the primary control.** A qualified safety pilot holds it throughout
   phases 4–5, with a flight-mode switch set to **LOITER** (and STABILIZE or ALT_HOLD) and the
   pilot ready to take over at any moment. The GCS adds checks on top; it never replaces the RC
   or ArduPilot's failsafes.
2. **ARM, TAKEOFF and FLY TO exist in the GCS** (HOME), each behind a confirmation. The RC pilot
   still decides when they are used and can override any of them with the mode switch. Landing is
   done by RTL, LAND on the RC, or the pilot.
3. Set ArduPilot failsafes and fence (§3.3) and test them before phase 4.
4. Keep visual line of sight. Fly only in a clear, legal area with permission. Follow tests need
   a willing participant or your own vehicle as the target, and must never track people without
   their consent.
5. **Terrain data does not detect obstacles.** Trees, wires, poles and buildings are invisible to
   the GCS. Choose an open area and set the follow altitude well above every obstacle.
6. Stop the test immediately (FOLLOW STOP, then RC to LOITER) if anything behaves unexpectedly.
   Note the GCS time from the header so you can find the event in the log.
7. The purple **SIMULATION** banner must **not** be visible in phases 1–5.

---

## 2. Roles and equipment

| Role | Responsibility |
|---|---|
| Safety pilot | RC transmitter, take-off/landing, overrides |
| GCS operator | operates the controller running XAG SKYWATCH GCS |
| Test lead / recorder | reads each step aloud, fills in the result sheet, watches the aircraft |
| Target (phase 5) | walks or drives along the agreed route |

Equipment:
- Android RC controller with XAG SKYWATCH GCS installed (debug or signed release APK). Record the
  APK SHA-256 from the `.sha256` file.
- Laptop with **Mission Planner or QGroundControl** as the reference GCS for cross-checking
  values. Connect it over a second telemetry output if possible, or use it in phases 0–1 only.
- Charged flight batteries; a voltmeter or the reference GCS for battery comparison.
- Surveyed ground marker (known lat/lon) for target-accuracy tests, e.g. measured with an RTK
  rover or a phone averaged over several minutes. Record the method.
- Stopwatch and protractor or a marked compass card (gimbal speed and direction).
- A phone showing a running stopwatch (video latency test).

---

## 3. Phase 0 — Installation and configuration

### 3.1 Install

| ID | Step | Expected |
|---|---|---|
| 0.1 | Install the APK (`scripts\install_apk.ps1` or `adb install -r app-debug.apk`) | "Success"; the **XAG SKYWATCH GCS** icon appears |
| 0.2 | Launch the app | App opens in landscape on the **HOME** page; no crash |
| 0.3 | Record controller model, Android version, screen resolution, APK SHA-256 | Written on the result sheet |

### 3.2 GCS configuration (System → Configuration)

1. Press **HARDWARE**, then **SWITCH** in the dialog. The SIMULATION banner disappears.
2. Fill in the HARDWARE settings:

| Field | Value |
|---|---|
| MAVLink UDP port | the UDP port the telemetry link sends to (usually **14550**). This is the **only** MAVLink setting: the GCS listens on it and replies to the vehicle that sends heartbeats to it |
| Vehicle SYSID / COMPID | **not entered**: detected from the first valid vehicle HEARTBEAT and shown read-only under the port ("Vehicle detected from heartbeat: SYSID … · COMPID …") |
| Camera host / TCP port | the A10T IP and port used by your reference `SendCommand` code |
| Camera protocol switch | OFF (= Viewpro A10T) |
| Video URL | the A10T RTSP URL, e.g. `rtsp://<camera-ip>:554/<stream>` |
| RTSP over TCP | ON to start (more robust); test OFF later |

3. Set safety/follow values for the first flights (conservative):

| Field | First-flight value |
|---|---|
| Separation m | 30 |
| Follow alt m | 30 (above every obstacle in the area) |
| Max speed m/s | 3 |
| Fence radius m | 150 (smaller than the FC fence) |
| Max alt m | 60 |
| Min battery % | 40 |
| Require valid terrain | ON if a Google Elevation API key is built in; otherwise the gate always fails. Turning it OFF is a deliberate risk acceptance: record it on the sheet. |

4. Press **APPLY SETTINGS**.

| ID | Step | Expected |
|---|---|---|
| 0.4 | Close and reopen the app | All entered values are kept; profile is HARDWARE |
| 0.5 | Close any other GCS app on the controller that uses UDP 14550 | Only XAG SKYWATCH GCS is bound to the port |

### 3.3 ArduPilot parameters to check (with the reference GCS)

| Parameter | Check / suggested value | Why |
|---|---|---|
| `SYSID_THISMAV` | any value; record it and check SYSTEM shows the same detected SYSID | vehicle auto-detection |
| `SERIALn_PROTOCOL` (telemetry port) | 2 (MAVLink 2) | the GCS speaks MAVLink 2 |
| `ARMING_CHECK` | 1 (all) | ArduPilot remains the authority |
| `FS_THR_ENABLE` | enabled (RTL or LAND) | RC loss |
| `FS_GCS_ENABLE` | decide: 0 = off, 1 = RTL, … Record the value | defines the expected result of test 4.8 |
| `BATT_FS_LOW_ACT`, `BATT_LOW_VOLT` / `BATT_LOW_MAH` | set | low battery |
| `FENCE_ENABLE`=1, `FENCE_TYPE`, `FENCE_RADIUS`, `FENCE_ALT_MAX`, `FENCE_ACTION` | set, larger than the GCS fence | onboard fence |
| `RTL_ALT` | above all obstacles (cm) | RTL test |
| `WPNAV_SPEED` | ≤ 500 cm/s for first tests | AUTO and GUIDED speed |
| `FLTMODE1–6` | RC switch includes LOITER | pilot override |
| `MNT1_TYPE`, `CAM1_TYPE` | as required by your camera integration | needed if ArduPilot itself sends CAMERA_FOV_STATUS |

---

## 4. Phase 1 — Bench: link, telemetry, commands (propellers removed)

Power the aircraft on the bench with **propellers removed**, GPS antenna with sky view (or
outside), reference GCS connected.

### 4.1 Link and heartbeat

| ID | Step | Expected |
|---|---|---|
| 1.1 | Power FC and telemetry; watch the header | **MAVLINK UDP** goes `RECEIVING`; **VEHICLE** goes `CONNECTED` within ~2 s |
| 1.2 | SYSTEM (detected vehicle line); HOME → STATUS column | SYSTEM shows `Vehicle detected from heartbeat: SYSID <SYSID_THISMAV> · COMPID 1`; exported log has `Vehicle detected from heartbeat: sysid … compid …`; STATUS **HB AGE** stays below ~1.5 s and **RX RATE** is steady (record the value) |
| 1.3 | Power-cycle only the telemetry radio | VEHICLE → `TELEMETRY STALE` within 3 s; back to `CONNECTED` after reconnect. exported log (MAVLINK): `Link CONNECTED -> STALE: last vehicle heartbeat … ago, last datagram … ago …`, then `… -> CONNECTED: recovered after … ms` |
| 1.4 | Change the FC's `SYSID_THISMAV` (e.g. to 9), reboot the FC | After the old ID has been silent for 10 s the GCS detects SYSID 9 by itself (log `… silent for … ms; now using sysid 9/1`). Restore the parameter afterwards. If a second MAVLink vehicle is on the network, the log shows `Ignoring heartbeat from another vehicle …` and the GCS stays on the first one |
| 1.5 | exported log (SYSTEM → EXPORT) after connect | `ACK Stream …: ACCEPTED` lines (or `UNSUPPORTED` for messages the firmware lacks). Record any that are not accepted |
| 1.5a | **Telemetry continuity soak.** Leave the GCS connected, untouched, on HOME for **30 min** (screen on) | VEHICLE stays `CONNECTED` the whole time; HB AGE never above ~2 s. exported log (SYSTEM → EXPORT): **no** `Heartbeat gap` or `Link CONNECTED -> STALE` lines. Record RX RATE and the last 10-s `Rx … pkt/s …` DEBUG line (reassembled count shows whether your radio splits frames across datagrams) |
| 1.5b | If 1.5a shows STALE | Export the log (SYSTEM → EXPORT) and look at the `Heartbeat gap` line: `0 datagrams` during the gap = nothing reached the tablet (radio/Wi-Fi/range); datagrams arriving but `0 frames` = data corrupted (CRC errors / dropped bytes); frames but no heartbeat = the FC or router stopped sending heartbeats |

### 4.2 Telemetry values (compare with the reference GCS)

| ID | Value (HOME → STATUS column / header) | Expected agreement |
|---|---|---|
| 1.6 | Mode, ARMED/DISARMED | identical |
| 1.7 | Position lat/lon | within 0.00001° |
| 1.8 | Alt rel / MSL | within 0.5 m |
| 1.9 | Heading (rotate the aircraft by hand to N/E/S/W) | within 5°; map aircraft icon points the same way (**check the icon rotation sign**) |
| 1.10 | GPS fix, satellites, HDOP | identical |
| 1.11 | Battery %, V, A | identical; voltage within 0.1 V of a voltmeter |
| 1.12 | Home | `set` once ArduPilot has a home position; home marker and fence circle drawn on the map |
| 1.13 | Unplug GPS (or cover it) | Header and STATUS column GPS turn red; TRACKING → Follow gates shows the GPS gate failing. Restore |
| 1.14 | STATUSTEXT | ArduPilot messages (e.g. pre-arm failures) appear in the STATUS column and the exported log |
| 1.15 | Telemetry while unplugging the telemetry radio | values remain visible but marked `(STALE)` in the header; nothing shows as live |

### 4.3 Commands (disarmed, propellers removed)

Each command opens a confirmation dialog. The pop-up at the bottom of the screen and the
exported log (SYSTEM → EXPORT) (`REQUEST …` then `ACK …: <outcome>` or `TIMEOUT …`) must
show the vehicle's reply (`ACCEPTED`, `DENIED`, `FAILED`, `TIMEOUT` …), never success on press alone.

| ID | Step | Expected |
|---|---|---|
| 1.16 | HOME → **LOITER** → confirm | Outcome shown; if `ACCEPTED`, mode in header and reference GCS = LOITER |
| 1.17 | **GUIDED** → confirm | As above for GUIDED (needs a good position estimate) |
| 1.18 | **RTL** → confirm | Outcome matches the reference GCS (ArduPilot may refuse some modes while disarmed; the GCS must report exactly what the FC answered) |
| 1.19 | Press a mode button twice quickly | Buttons are disabled while a mode command waits for its ACK; only one command is sent |
| 1.20 | Turn off the telemetry radio, press LOITER | Buttons disabled (link not CONNECTED); no command sent |
| 1.21 | exported log (SYSTEM → EXPORT) | Every request has a `REQUEST` line and an `ACK`/`TIMEOUT` line with the outcome and attempt number |
| 1.21a | HOME → **ARM** → dialog "Arm the motors?" → **NO** | Nothing sent; still DISARMED |
| 1.21b | **ARM** → **YES, ARM** (propellers removed) | `ARMED (accepted by vehicle)`; header MODE shows `· ARMED`; button changes to **DISARM**. If pre-arm checks fail: `ARM refused: ARM FAILED` and the ArduPilot reason in the STATUS column |
| 1.21c | **DISARM** → **YES, DISARM** | `DISARMED (accepted by vehicle)` |
| 1.21d | Disarmed: tap the HOME map | Fly-to dialog opens; after FLY HERE: `FLY TO refused: Aircraft must be airborne` |
| 1.21e | Disarmed: **TAKEOFF** button | Disabled (arm first) |
| 1.21f | **PROPELLERS REMOVED.** Disarmed, on the ground: **MOTOR TEST** → dialog "Run motor test?" (lists the safety conditions) → **NO** | Nothing sent, no motor spins |
| 1.21g | **MOTOR TEST** → **YES, TEST** | Button shows `MOTOR TEST…` while waiting. Then either `MOTOR TEST ACCEPTED by autopilot — motors A→D spin in sequence` and motors **A → B → C → D** spin one after another at 12 % throttle, ~2 s each (A = front-right on a quad X, then clockwise), **or** `MOTOR TEST not run: FAILED — <autopilot message>` (e.g. safety switch, "Check rc calibration") / `TIMEOUT`. Record the exact text. Check each motor spins in the right place and direction; fix wiring / `SERVOn_FUNCTION` before flying if not |
| 1.21h | Armed, or link lost: press **MOTOR TEST** | No dialog, nothing sent; pop-up `MOTOR TEST not available: <reason>. Needs: link CONNECTED, aircraft DISARMED and on the ground.` |

### 4.4 Missions

| ID | Step | Expected |
|---|---|---|
| 1.22 | Plan a short mission (take-off, 3–4 waypoints inside both fences, RTL) in Mission Planner → **Save WP File** (`.waypoints`), copy it to the controller (USB, Downloads folder) | — |
| 1.22a | MISSION → **IMPORT FILE** → pick the file | Pop-up `Loaded N items …`; items listed; Source shows `<file> (NOT on vehicle yet)` |
| 1.22b | Import a deliberately bad file (e.g. a `.txt`) | `Import failed: Not a waypoint file …`; previous mission unchanged |
| 1.23 | MISSION screen → **DOWNLOAD** | `Downloaded N items from vehicle`; waypoints match the reference GCS; route drawn on the map |
| 1.24 | Check validation | No ERROR for a valid mission; a waypoint above "Max alt" or outside the fence gives an ERROR and **UPLOAD** is disabled |
| 1.25 | Re-import the file from 1.22 → **UPLOAD** → confirm | `Upload accepted by vehicle`; Source `on vehicle (upload accepted)`; reference GCS shows the same mission after re-reading; **DOWNLOAD** in SKYWATCH returns identical items |
| 1.26 | Turn off the link during a download | Ends with `FAILED` and a reason; no partial mission shown as complete |
| 1.27a | SYSTEM → Mission planning: set Take-off alt 20, Waypoint alt 30, RTL ON → **APPLY SETTINGS** | Values kept after restart |
| 1.27b | MAP → "Add waypoints by tapping the map" ON → tap 3 points inside the fence circle | Numbered lime markers 1–3 and a route from home; planner lists each WP with leg distance and route length |
| 1.27c | **UNDO LAST**, then tap a new point; **CLEAR** → **NO** | Last point removed/replaced; CLEAR with NO keeps the plan |
| 1.27d | Tap a point outside the fence circle | Red ERROR "outside fence"; **UPLOAD MISSION** disabled. **UNDO LAST** |
| 1.27e | **UPLOAD MISSION** → confirm | `Planned mission uploaded and accepted by vehicle`; reference GCS shows: home, TAKEOFF 20 m, the waypoints at 30 m, RTL; MISSION → DOWNLOAD shows the same |

### 4.5 GCS failsafe wiring

| ID | Step | Expected |
|---|---|---|
| 1.27 | With `FS_GCS_ENABLE` ≠ 0: arm on the bench **with propellers removed** (if your safety rules permit), then close the SKYWATCH app | ArduPilot reports the GCS failsafe after its timeout (STATUSTEXT in the reference GCS). This shows the app's 1 Hz heartbeat is what the FC monitors. Disarm. |

---

## 5. Phase 2 — Bench: camera, gimbal, video (propellers removed)

### 5.1 Connection and video

| ID | Step | Expected |
|---|---|---|
| 2.1 | Power the camera; HOME → video overlay | `CAM CONNECTED` (green). PAYLOAD → Diagnostics shows the endpoint and protocol `Viewpro A10T (EB90/55AADC …)` |
| 2.2 | Video | Live picture appears on HOME; no `VIDEO` error on the overlay (PAYLOAD → Diagnostics Video = `PLAYING`) |
| 2.3 | Latency: point the camera at a phone stopwatch; photograph the controller screen and the phone together | Record latency (stopwatch difference). Repeat with RTSP-over-TCP OFF |
| 2.4 | Unplug the camera Ethernet for 10 s, reconnect | Overlay shows `VIDEO LOST` and `CAM DISCONNECTED`; app keeps running; both recover by themselves; exported log shows loss and recovery |
| 2.5 | PAYLOAD → Diagnostics → "Frames from camera" | Record the count. A non-zero value means the camera sends replies. Capture them for future status decoding |

### 5.2 Gimbal gestures (on the HOME video)

Mark 0° on the bench in front of the gimbal.

| ID | Step | Expected |
|---|---|---|
| 2.6 | Press and drag **right** on the video | Gimbal pans **right**; release → stops immediately |
| 2.7 | Drag **left** | Pans left; release → stops |
| 2.8 | Drag **up** | Gimbal tilts **up**. If it tilts down, enable System → "Invert tilt drag", APPLY, repeat |
| 2.9 | Drag **down** | Tilts down; release → stops |
| 2.10 | Drag far (to the edge) and hold 3 s, measure the angle covered | Record °/s at full deflection. The GCS assumes 30 °/s (2000 counts); a different value must be reported for correction in code |
| 2.11 | Small drag (< ~12 px) | No movement (dead band) |
| 2.12 | Quick tap on the video | No movement |
| 2.13 | While dragging: press the Android Home button / pull down the notification shade | Gimbal stops |
| 2.14 | While dragging: switch to another app screen (e.g. MAP) | Gimbal stops |
| 2.15 | While the gimbal moves, press **STOP** on the video | Stops immediately |
| 2.16 | Hold **+**, then release | Optical zoom in while held, stops on release |
| 2.17 | Hold **−** | Zoom out; stops on release |
| 2.18 | Two fingers moving up / down (touch) | Zoom in / out; stops when the fingers lift |
| 2.19 | Mouse wheel (if a mouse is connected) | Wheel up zooms in, wheel down zooms out; stops ~0.3 s after the last notch. If reversed, enable "Invert mouse wheel zoom" |
| 2.20 | Drag and pull the camera cable mid-drag | Record what the camera does (it may keep moving: the GCS cannot send stop without a link). Reconnect: the gimbal must not start moving by itself |

### 5.3 Camera functions (PAYLOAD → Camera functions)

The GCS asks the A10T for status 5×/s. If the camera answers, PAYLOAD → Diagnostics shows
`Status feedback: receiving` and the values are the camera's own; otherwise it shows
`not reported` and the GCS shows only the *requested* state. Record which one you see (2.32).
Verify each result on the video picture or on the camera's storage.

| ID | Button | Expected on the camera |
|---|---|---|
| 2.21 | EO | daylight image |
| 2.22 | IR WHITE-HOT / IR BLACK-HOT / IR PSEUDO | thermal image with the named palette |
| 2.23 | EO+IR WHITE / BLACK / PSEUDO | EO main image with IR picture-in-picture |
| 2.24 | IR+EO WHITE / BLACK / PSEUDO | IR main image with EO picture-in-picture |
| 2.25 | PHOTO | photo saved on the camera's SD card |
| 2.26 | REC START → wait 10 s → REC STOP | ~10 s video file saved; overlay shows `● REC (requested)` while recording |
| 2.27 | D-ZOOM + / D-ZOOM − | digital zoom steps in / out |
| 2.28 | HOME | gimbal returns to its home (forward) position |
| 2.29 | OSD ON / OSD OFF | camera OSD appears / disappears. **Check: the supplied code may have these inverted** — record the actual behaviour |
| 2.30 | AI OSD ON / OFF | AI overlay appears / disappears |
| 2.31 | STOP TRACK | any active camera tracking stops |

### 5.4 Camera tracking (HOME video and PAYLOAD)

| ID | Step | Expected |
|---|---|---|
| 2.32 | PAYLOAD → Diagnostics | `Status feedback: receiving` (camera answers the status request) or `not reported`. Record it; with `not reported` the tracking state cannot be confirmed by the GCS |
| 2.33 | (v0.1.0-mod: TRACK POINT/BOX/SRC chips were removed from HOME. Start tracking with PAYLOAD → TRACK CENTRE, or by tapping the video if SYSTEM → "Tap on video starts camera tracking" is on) Start tracking on a high-contrast object | Overlay: point reticle; tracking line `START SENT` then `TRACKING (EO)` (or IR) from the camera's report. The gimbal follows the object when it moves or you move the aircraft by hand |
| 2.34 | HOME video → **TRACK STOP** | Button shows `STOPPING…` (cannot be pressed again) then `TRACKING STOPPED (camera confirmed)` only if the camera's status reports STOPPED. Record if you see `TRACK STOP sent · camera gave no confirmation` (no status feedback) or `TRACK STOP NOT CONFIRMED · camera reports TRACKING` |
| 2.35 | (removed: TRACK BOX is no longer on the HOME video) | — |
| 2.36 | Select IR (PAYLOAD → IR WHITE-HOT), PAYLOAD → SRC, track a warm object | Tracking on the thermal image (PAYLOAD → Diagnostics shows the sensor) |
| 2.37 | While tracking: open the menu, change screen, come back to HOME | Tracking continues (screen changes no longer send a gimbal stop). Dragging on the video **does** cancel tracking (the camera takes manual control) — expected |
| 2.38 | While tracking: cover the lens / pan far away | PAYLOAD → Diagnostics shows `LOST` if the camera reports it; exported log `Camera tracking: LOST` |
| 2.39 | Unplug the camera network cable while tracking | Video corner shows `CAM DISCONNECTED` within ~3 s of the picture stopping, and `CAM CONNECTED` again only once pictures are back. TRACK STOP then shows `TRACK STOP FAILED · camera control link …` |

---

## 6. Phases 3–5 — Field

### 6.1 Phase 3 — Target coordinates, map, gates (aircraft on the ground)

| ID | Step | Expected |
|---|---|---|
| 3.1 | Point the camera at open ground; MAP screen / exported log (TRACKING page removed) | Validity `VALID`; source `CAMERA_FOV_STATUS (…)`; source sys/comp recorded; data age < 2000 ms; history updating |
| 3.2 | Point the camera at the sky | Validity `NO GROUND INTERSECTION`; the last valid target stays on the map, greyed |
| 3.3 | Turn the camera off for 5 s | Validity `STALE` after 2 s; HOME STATUS TGT DIST greyed out |
| 3.4 | Record the update rate (count history rows per 10 s) | ≥ 1 Hz. Record the value |
| 3.5 | Map | Red target marker, sight line from aircraft to target, distance shown; follow-point marker 30 m from the target on the aircraft side |
| 3.6 | Map layer button; recenter; +/− | Layers switch; map recenters on the aircraft; zoom works |
| 3.7 | TRACKING → Follow gates with aircraft disarmed in LOITER | `Flight mode GUIDED` and `Armed` fail; all others reviewed and recorded. HOME **FOLLOW** is disabled |
| 3.8 | Terrain gate | With an API key: `VALID` and the source named. Without one: `UNAVAILABLE` (gate fails unless "Require valid terrain" is OFF) |

**Target accuracy (in flight, after phase 4 passes):** hover at 30 m and 60 m, aim the camera
centre at the surveyed marker, wait 10 s, read the target lat/lon on TRACKING, and compute the
error. Repeat at 2–3 camera angles. Record the error in metres (§8). Use the worst case to choose
a safe follow separation.

### 6.2 Phase 4 — Flight: commands and failsafes

The safety pilot takes off in LOITER to 20–30 m and holds position.

| ID | Step | Expected |
|---|---|---|
| 4.1 | Header and STATUS column while hovering | Mode LOITER · ARMED, altitude and speed plausible, battery dropping slowly |
| 4.2 | HOME → **GUIDED** → confirm | `ACCEPTED`; aircraft holds position |
| 4.3 | **LOITER** → confirm | `ACCEPTED`; mode LOITER |
| 4.4 | Pilot moves the RC mode switch | GCS mode follows the RC change within 1 s |
| 4.5 | **RTL** → confirm | `ACCEPTED`; aircraft climbs to `RTL_ALT` and returns. Pilot switches back to LOITER part-way: GCS shows LOITER |
| 4.6 | Load a small mission (phase 1) → **MISSION** → confirm | `ACCEPTED`; mode AUTO; MISSION screen current item advances; route on the map |
| 4.7 | During AUTO press **LOITER** | `ACCEPTED`; aircraft stops |
| 4.8 | GCS link loss: switch the telemetry radio off for 15 s while in LOITER | GCS shows STALE within 3 s; aircraft behaviour matches `FS_GCS_ENABLE` (record it). Link back: GCS reconnects by itself |
| 4.9 | Low battery (optional, by raising `BATT_LOW_VOLT` temporarily) | ArduPilot battery failsafe acts; STATUS column battery turns red below "Min battery %" |

**GCS take-off and fly-to** (after 4.1–4.9 pass; land first; safety pilot ready on the RC):

| ID | Step | Expected |
|---|---|---|
| 4.10 | On the ground: **ARM** → **YES, ARM** | `ARMED`; then immediately (within ArduPilot's `DISARM_DELAY`, default 10 s): |
| 4.11 | **TAKEOFF** → enter 10 m → **TAKE OFF** | Mode switches to GUIDED (if needed), `TAKEOFF to 10 m accepted`; aircraft climbs vertically and holds at ~10 m (STATUS column Alt rel) |
| 4.12 | **TAKEOFF** dialog with 1 m or above "Max alt" | TAKE OFF button disabled, red range hint |
| 4.13 | **DISARM** while airborne | Button disabled |
| 4.14 | Tap a point on the HOME map ~30 m away → enter 15 m → **FLY HERE** | Dialog shows distance from aircraft/home; pop-up `FLY TO sent`; orange **F** marker on the map; aircraft flies straight there, climbs to 15 m and holds |
| 4.14a | Tap points **inside** the orange fence circle (near the centre, near the edge, on the planned route line) | The fly-to dialog opens every time (taps inside the fence used to be swallowed by the fence overlay; fixed) |
| 4.15 | Tap a point outside the GCS fence circle | `FLY TO refused: Point is … outside the … m fence`; nothing sent |
| 4.16 | During a fly-to, RC mode switch to LOITER | Aircraft stops immediately (RC override works) |
| 4.17 | Upload a map-planned mission (1.27e) → **MISSION** → confirm | AUTO; aircraft flies the planned waypoints at the configured altitude and returns (RTL) if enabled |

### 6.3 Phase 5 — Flight: target follow

Start with a **stationary** target (a person standing at the marker, or a parked car), then a
target walking slowly, then faster. Separation ≥ 30 m, altitude ≥ 30 m, max speed 3 m/s.

| ID | Step | Expected |
|---|---|---|
| 5.1 | Hover in LOITER, aim the camera at the target; TRACKING → Follow gates | All gates green except mode GUIDED |
| 5.2 | **GUIDED** → confirm | Mode GUIDED; HOME STATUS column Follow = `FOLLOW READY`; **FOLLOW** enabled |
| 5.3 | Check the follow point on the map before enabling | Follow point 30 m from the target, on the aircraft's side, inside the fence circle |
| 5.4 | **FOLLOW** → read the dialog → **ENABLE FOLLOW** | Pop-up `Follow ACTIVE`; exported log shows `-> FOLLOW_ACTIVE` and `ACK Follow speed limit: ACCEPTED`; aircraft flies to the follow point at ≤ 3 m/s and holds there |
| 5.5 | Speed check | Ground speed in the STATUS column ≤ the configured max speed |
| 5.6 | Target walks 50 m | Aircraft follows, keeping ~30 m separation (record the min/max distance shown on the map) |
| 5.7 | **FOLLOW STOP** | Follow `STOPPED`; LOITER requested and `ACCEPTED`; aircraft stops |
| 5.8 | Re-enable (FOLLOW → ENABLE), then point the camera at the sky | Target `NO GROUND INTERSECTION` → Follow `SUSPENDED` (red), LOITER requested; aircraft stops |
| 5.9 | Point the camera back at the target and wait 10 s | Follow **stays SUSPENDED**: no automatic restart |
| 5.10 | Press **ACK** → confirm | Follow returns to READY (not ACTIVE) |
| 5.11 | Re-enable follow, then switch the telemetry radio off for 5 s | GCS: STALE → Follow `SUSPENDED`. Aircraft: continues to the last setpoint and holds, or performs the GCS failsafe per `FS_GCS_ENABLE`. Pilot ready to take over |
| 5.12 | Restore the link | GCS reconnects; Follow **stays SUSPENDED** |
| 5.13 | Re-enable follow; pilot moves the RC mode switch to LOITER | Aircraft obeys the RC immediately; GCS: mode gate fails → Follow `SUSPENDED` |
| 5.14 | Re-enable follow; let the target walk toward the fence edge | When the follow point leaves the GCS fence, follow SUSPENDS before the aircraft reaches the FC fence |
| 5.15 | Land (pilot), disarm | Follow cannot be enabled (Armed gate) |

---

## 7. After every session

1. SYSTEM → Logs → **EXPORT** (a pop-up confirms how many files were handed to the share dialog, or why export failed), share the log files (they rotate at 5 × 2 MB; export before
   long sessions overwrite them).
2. Download the ArduPilot dataflash log (`.bin`) for the same flight.
3. Note the GCS times of anomalies. exported log times are UTC; the header shows local time.
4. For every **F**: record the steps, expected vs observed result, time, log excerpt, and
   screenshots/video.

---

## 8. Result sheet

```
Date: ____________  Site: ____________________  Weather/wind: _______________
Aircraft / FC firmware: ____________________   Camera FW: ________________
Controller / Android: ______________________   APK SHA-256: ______________
Safety pilot: _______________  GCS operator: _______________  Recorder: _______________
FS_GCS_ENABLE = ___   FENCE_RADIUS = ___   RTL_ALT = ___   "Require valid terrain" = ON / OFF
```

| ID | P / F / N/A | Measured value / notes |
|---|---|---|
| 0.1 – 0.5 | | |
| 1.1 – 1.5 (link) | | |
| 1.6 – 1.15 (telemetry) | | |
| 1.16 – 1.21e (commands, arm/disarm) | | |
| 1.22 – 1.27e (missions: import + map planning) | | |
| 1.27 (GCS failsafe) | | |
| 2.1 – 2.5 (camera link, video) | | latency TCP: ___ ms, UDP: ___ ms |
| 2.6 – 2.20 (gestures) | | full-scale rate: ___ °/s; tilt invert needed Y/N; wheel invert Y/N |
| 2.21 – 2.31 (camera functions) | | OSD naming correct Y/N |
| 3.1 – 3.8 (target, map, gates) | | update rate: ___ Hz; source sys/comp: ___ |
| Target accuracy | | 30 m: ___ m; 60 m: ___ m |
| 4.1 – 4.9 (flight commands) | | link-loss behaviour: ___ |
| 4.10 – 4.17 (GCS take-off, fly-to, planned mission) | | take-off alt reached: ___ m; fly-to position error: ___ m |
| 5.1 – 5.15 (follow) | | separation min/max: ___ / ___ m |

Sign-off: all phases passed ☐ · open defects listed ☐ · approved for operational trial ☐
Name / signature: ______________________

---

## Appendix A — Where things are in the app

| Screen | Contents |
|---|---|
| Header | ☰ menu (HOME, MAP, TRACKING, PAYLOAD, MISSION, SYSTEM — closes after a choice; current page under the title), VEHICLE link, MAVLINK UDP, MODE, BATTERY, GPS, ALT REL / MSL, GND SPD, CAMERA, TRACKING, FOLLOW, GCS TIME, settings |
| HOME | video fills the page (only overlays: CAM CONNECTED / DISCONNECTED and TRACK STOP; drag = pan/tilt, wheel/two fingers = zoom), floating map bottom-right (**tap = fly to here**; ⤡ drag to resize, ⇄ SWAP with the video, » collapse / « restore; HUD top-left: mode, roll/pitch, heading, alt rel, ground speed, climb, GPS — tap to fold), STATUS column (» folds it to a rail, tap the rail to reopen; (link, mode, armed, lat, lon, alt rel/MSL, heading, ground speed, climb, GPS, sats, target distance, battery, HB age, RX rate, last command); bottom bar ARM/DISARM · MOTOR TEST · TAKEOFF · GUIDED · FOLLOW · FOLLOW STOP · (ACK) · LOITER · MISSION · RTL |
| MAP | full map with target distance; **Mission planner**: tap to add waypoints, UNDO LAST, CLEAR, UPLOAD MISSION |
| PAYLOAD | gesture pad, zoom, **camera tracking** (status, SRC AUTO/EO/IR, TRACK CENTRE, STOP TRACK), **camera functions** (palettes, photo, record, D-zoom, OSD, AI OSD, stop track, home), camera diagnostics (status feedback, sensor, tracking) |
| SYSTEM | Configuration in two columns (left: profile + connection; right: mission planning heights, safety/follow, gestures/map) · APPLY SETTINGS; Logs: EXPORT only (events and commands are still recorded; no live log on screen). MAVLink: only the UDP port; detected SYSID/COMPID shown read-only |
| MISSION | IMPORT FILE (.waypoints), DOWNLOAD, UPLOAD, item list, validation, upload steps |

## Appendix B — Follow states

| State | Meaning | Operator action |
|---|---|---|
| CAMERA DISCONNECTED | no camera TCP link or camera heartbeat | check the camera |
| WAITING FOR COORDINATES | no valid target | aim the camera at the ground/target |
| TARGET AVAILABLE · NOT READY | a gate fails | see TRACKING → Follow gates |
| FOLLOW READY | all gates pass | FOLLOW may be enabled |
| FOLLOW ACTIVE | setpoints being sent | monitor; FOLLOW STOP at any time |
| FOLLOW SUSPENDED | a gate failed while active; LOITER requested | find the cause; ACK or re-enable |
| FOLLOW STOPPED | operator stopped follow | ACK or re-enable |
| FAULT | e.g. speed limit refused | read the reason in the exported log; ACK |
