# Skywatch 360 GCS: changes to the previous working APK (2026-12-09)

The baseline is the APK delivered on 2026-12-08 (SHA-256 `b8145da9…149d`). Only the five requested
changes were made. The MAVLink architecture, the RTSP player, the flight buttons, map positioning,
target coordinates, missions, the camera protocol and the theme are unchanged. No dependencies were
added.

**New debug APK:** `XAG_SKYWATCH_360_GCS-debug.apk`
- SHA-256: `e748fe23772eab09a4bb1c36b525af6e444d0ad1d17ef1790ab80316ab8af070`
- Package: `com.skywatch360.gcs` 0.1.0, minSdk 24, targetSdk 35.

**Release build (unsigned):** `app/build/outputs/apk/release/app-release-unsigned.apk`
- SHA-256: `2f33168762794c62a465024bd27b361bd7905edf8d14d518181ffe385919d720`

## 1. Modified files

| File | Change |
|---|---|
| `ui/screens/FlightScreen.kt` | 1, 5: STATUS » fold and rail restore; HUD in the map panel; "TAP MAP" hint moved to top-centre |
| `ui/map/MapHud.kt` (**new**) | 5: HUD composable and the pure `hudValues()` helper |
| `ui/map/TacticalMap.kt` | 5: "OFFLINE TILES ONLY" moved under the map buttons (it shared the HUD corner) |
| `ui/video/VideoPanel.kt` | 2: overlay reduced to CAM status + TRACK STOP; CONNECTED only after the first frame is rendered; GCS OSD removed (crosshair, marks, text lines, zoom/stop buttons, track chips) |
| `camera/CameraController.kt` | 2: `TrackingUi.stopping`; new `StopTrackState` and `stopTrackOutcome()` (confirmation, timeout, failure, busy) |
| `GcsCore.kt` | 2: `VideoStatus.sinceMs` and `cameraStreamIndicator()`. 4: `VehicleSelector` wiring; detected sysid/compid is used for every command, stream request, setpoint and mission transfer; no commands before detection; reply-address filter; profile endpoint from `mavlinkEndpoint()` |
| `vehicle/VehicleSelector.kt` (**new**) | 4: SYSID/COMPID detection and selection strategy |
| `mavlink/UdpMavlinkLink.kt` | 4: `peerFilter`, so in server mode only the selected vehicle's frames set the reply address |
| `settings/AppSettings.kt` | 4: `vehicleSysId/vehicleCompId` removed from the model and preferences; `mavUdpPort`, `withMavUdpPort()`, `mavlinkEndpoint()` added. Other stored fields kept for compatibility |
| `ui/screens/OtherScreens.kt` | 3: `TrackingScreen` deleted. 4: SYSTEM shows the MAVLink UDP port, the detected SYSID/COMPID (read-only) and the camera/video fields; the live event log is replaced by a Logs panel with EXPORT |
| `ui/MainScreen.kt` | 3: TRACKING removed from `Destination`. The drawer lists up to three failing follow gates under the gate count, because the gate list was on the removed page |
| `MainActivity.kt` | 4: `exportLogs()` with success/failure pop-up |
| `simulator/skywatch_sim/fc_sim.py` | Test tool only: a Windows `ConnectionResetError` no longer stops the simulator's receive thread (see §3.4) |
| Tests | New: `ModificationsTest.kt` (11 unit tests) and `VehicleAutoDetectSimulatorIntegrationTest.kt`. Updated: `androidTest/NavigationTest.kt` |
| Docs | This report; `HARDWARE_TEST_MANUAL.md`, `CONFIGURATION.md`, `MAVLINK_INTEGRATION.md` updated |

Kotlin paths are relative to `app/src/main/java/com/skywatch360/gcs/`.

## 2. The changes

### Change 1: independent MAP and STATUS panels
- The MAP picture-in-picture keeps its ⤡ / ⇄ SWAP / » / « controls.
- STATUS has its own **»** in its header. Pressing it folds the column into a 22 dp "« STATUS" rail at the right edge; tapping the rail reopens it.
- The two states are separate `rememberSaveable` values, so any combination works, including both open.
- When STATUS folds, the video/map area takes its width. The map PiP is sized as a fraction of that area, so its proportions are kept rather than resized arbitrarily.
- The STATUS rail sits outside the video area, so it cannot cover the video's TRACK STOP button or the PiP controls.

### Change 2: simplified video panel
- **Removed:**
  - all GCS-drawn overlays: crosshair, tracking marks, MODE/ZOOM/PAN/TILT/REC lines, authority/command lines, target lines;
  - the Zoom + / − buttons and the STOP button;
  - the TRACK POINT, TRACK BOX, SRC and STOP TRACK chips.
- The camera's own OSD inside the RTSP picture is untouched.
- **Kept:** the live feed, and the invisible drag/wheel camera gestures (they were not on the removal list).

**Camera indicator (top-left), based on the stream itself:**
- **CAM CONNECTED** only when ExoPlayer is READY *and* has rendered a frame (`onRenderedFirstFrame`). Opening a connection, or READY without a picture, shows **CAM DISCONNECTED**.
- A re-buffer shorter than 3 s keeps CONNECTED. A longer stall, an error or a stream end shows DISCONNECTED.
- The existing 3 s reconnect loop brings it back to CONNECTED automatically when pictures return.
- In SIMULATION the generated test pattern shows **CAM SIMULATED (test pattern)**, never CONNECTED.

**TRACK STOP (top-right):**
- Sends the existing `StopTracking` command (the same Viewpro frame 0x30 E1 STOP as before); no new protocol.
- While the stop is queued or awaiting confirmation (up to 3 s), the button reads **STOPPING…** and is disabled, so it cannot be sent repeatedly.
- **Result rules** (`stopTrackOutcome`):
  - **TRACKING STOPPED (camera confirmed):** only if a camera status received *after* the stop was sent reports STOPPED.
  - **TRACK STOP NOT CONFIRMED · camera reports TRACKING/…:** a fresh status still shows tracking after 3 s.
  - **TRACK STOP sent · camera gave no confirmation:** the command was sent but no status came back. The A10T protocol has no ACK for this command, so status is the only confirmation.
  - **TRACK STOP FAILED · …:** the command was not sent, the camera control link was down, or the link was lost before confirmation.

### Change 3: TRACKING menu removed
- The drawer now lists HOME, MAP, PAYLOAD, MISSION and SYSTEM.
- The tracking backend is unchanged: the target tracker, follow gates, camera tracking commands, PAYLOAD TRACK CENTRE / STOP TRACK and Diagnostics, plus TRACK STOP on HOME.
- The drawer's gate summary now also names up to three failing gates.

### Change 4: SYSTEM menu
- **Logs:**
  - The live event log is gone. Events and commands are still collected (`EventLog` + rotating log files).
  - **EXPORT** shows "Log export: N file(s) (x kB) passed to the share dialog" or "Log export failed: <reason>". "No log file has been written yet" is one such reason.
- **Profile:**
  - MAVLink has one setting, **MAVLink UDP port**.
  - HARDWARE: the GCS always listens on that port (server mode) and replies to the detected vehicle. Any remote host left in old preferences is ignored.
  - SIMULATION: the port is the simulator's port, at the fixed emulator host 10.0.2.2.
  - Camera host/port, video URL and RTSP-over-TCP stay as a separate CAMERA / VIDEO section. They are not MAVLink.
- **SYSID/COMPID detection (`VehicleSelector`):**
  - **Which heartbeat counts:**
    - Only a HEARTBEAT selects a vehicle.
    - It must have `autopilot ≠ INVALID` and a vehicle MAV_TYPE: GCS, onboard controller, gimbal, ADS-B, camera and other peripheral types are excluded.
    - Its *source* sysid/compid become the target. No other packet type can select a vehicle.
  - **Selection strategy:**
    - The first valid vehicle is kept while it sends heartbeats.
    - Heartbeats from another vehicle are logged once ("Ignoring heartbeat from another vehicle sysid …") and ignored.
    - The GCS changes to another vehicle only after the selected one has been silent for 10 s. The follow mode is then stopped and the state reset.
    - The same vehicle returning keeps its selection.
    - On a profile or settings change, the selection is reset.
  - **Timeouts:** the 3 s heartbeat timeout still marks the link STALE, so commands are refused as before.
  - **Before detection:** `transmit` refuses every message except the GCS heartbeat, so nothing is sent to sysid 0.
  - **Reply address:** in server mode it is learned only from the selected vehicle's frames (`peerFilter`). A second MAVLink system therefore cannot redirect commands.
  - **No duplicate listeners:** one UDP socket and receive loop. The selector runs inside the existing `onFrame`.
  - **Display:** SYSTEM shows "Vehicle detected from heartbeat: SYSID x · COMPID y · <link state>".

### Change 5: HUD in the HOME map panel
- **Location and content:** top-left of the map panel, in both PiP and full-map layouts. It shows:
  - a small artificial horizon (roll/pitch from ATTITUDE);
  - mode, roll/pitch, heading, relative altitude, ground speed, climb rate, GPS fix and satellites.
- **Data source:** the existing snapshot (4 Hz), with no new listener or message request.
- **When the link is not CONNECTED** (no link, STALE, no heartbeat):
  - every value shows "—" with "TELEMETRY UNAVAILABLE";
  - the horizon turns grey;
  - no last-known values are shown.
- A single value the autopilot has not sent yet also shows "—".
- **Keeping the map visible:**
  - the box is translucent and small (4 lines in the PiP);
  - tapping it folds it to one line;
  - the "OFFLINE TILES ONLY" note moved under the map buttons, and the "TAP MAP = FLY TO HERE" hint moved to top-centre.
- Map markers, the target and the fly-to are unchanged.

## 3. Root causes and implementation notes

1. **"CAM CONNECTED" without a picture (Change 2).**
   - Cause: the old indicator showed the camera *control* TCP link, which can be up while RTSP is down. The player also reported PLAYING on READY, before any frame.
   - Fix: the indicator is now derived from the video player state, with PLAYING only after the first rendered frame and a 3 s stall limit.
2. **"STOP TRACK SENT" read as stopped (Change 2).**
   - Cause: the old summary showed what the GCS sent, and the button could be pressed repeatedly.
   - Fix: the outcome now comes only from post-command camera status, with a busy state and a timeout.
3. **SYSID/COMPID mistakes (Change 4).**
   - Cause: the IDs were operator-entered (default 1/1). A wrong value gave "UDP OK · NO VEHICLE HB" and commands went to the wrong ID. In server mode the reply address followed *any* sender.
   - Fix: detection from the heartbeat, and a reply address tied to the detected vehicle.
4. **Found during testing (simulator only, not the GCS).**
   - On Windows, the Python simulator streamed to the GCS port before the GCS had opened it. Windows then reports "port unreachable" on the next `recvfrom` as `ConnectionResetError`, and the simulator's receive thread exited.
   - Effect: the simulator stopped hearing commands (every command timed out in the new two-vehicle test).
   - Fix: the simulator now ignores that error. It never affected the GCS or a real autopilot.

## 4. Test results (2026-12-09; all on the PC with the simulator; no device or emulator)

| Suite | Result |
|---|---|
| JVM unit tests (`testDebugUnitTest`) | **122/122 pass**, including the 11 new `ModificationsTest` tests: selector picks sysid/compid from the heartbeat; never from GCS/camera/gimbal/INVALID; keeps its lock while alive; switches only after 10 s; profile has only the UDP port and HARDWARE always listens; TRACK STOP confirmed only by fresh status; timeout gives NOT_CONFIRMED / NO_FEEDBACK; failure and busy cases; CAM CONNECTED only while frames arrive; HUD shows live values; HUD shows "—" (not stale values) when not CONNECTED |
| Simulator integration (`-PwithSimIT`, all) | **9/9 pass**: the 8 existing tests (follow lifecycle, mission upload/download, flight commands incl. ARM/MOTOR TEST/TAKEOFF/GUIDED/LOITER/RTL/fly-to, Viewpro tracking ×3, link soak ×2 with `SKYWATCH_SOAK_S=60`), now running on auto-detected IDs, plus the new **two-vehicle auto-detect test**: GCS in HARDWARE server mode with only the UDP port set; simulated vehicle sysid 42 detected (42/1); simulated vehicle 7 ignored and logged; DO_SET_MODE LOITER ACCEPTED by 42; after 42 is killed the GCS moves to 7 and its command is ACCEPTED |
| Python simulator tests | **35/35 pass** |
| Builds | `assembleDebug`, `assembleRelease` and `compileDebugAndroidTestKotlin` succeed. `aapt` badging is correct |
| Instrumented UI test (`NavigationTest`) | **Updated and compiled, not run** (no device or emulator image here). It checks: the drawer has no TRACKING; STATUS folds and restores while the map PiP stays; the PiP still swaps, collapses and restores; CAM indicator, TRACK STOP and HUD are shown; SYSTEM shows the UDP port, the detected-vehicle line and EXPORT; all bottom buttons are present |

**Existing features:** ARM, MOTOR TEST, TAKEOFF, GUIDED, FOLLOW / FOLLOW STOP, LOITER, MISSION, RTL, fly-to, PAYLOAD and MAP code paths are unchanged, apart from now addressing the detected vehicle. They are covered by the integration suite above. No flight-button, map or mission logic was edited.

## 5. Not verified without hardware

- Any run on an Android device: layout, touch, the STATUS rail, HUD legibility and PiP sizes on the real screen.
- RTSP from the A10T: when "CAM CONNECTED" appears and the ~3 s drop to DISCONNECTED on cable pull.
- TRACK STOP confirmation from the real A10T: whether its status frame 0x40 reports STOPPED after E1 STOP. Without status feedback the GCS will correctly show "no confirmation", never "stopped".
- Detection with the real flight controller and radio: `SYSID_THISMAV`, the radio's own heartbeats, and two vehicles on one network.
- HUD values against the real aircraft (attitude sign conventions were checked only against the simulator's ATTITUDE).
- Log export through a real Android share target.
