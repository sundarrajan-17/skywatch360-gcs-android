# XAG SKYWATCH 360 GCS — Software Architecture

## Overview

Single Android application module (`app`), Kotlin + Jetpack Compose, MVVM. Packages map to the
required modules; communication services have no UI dependencies and are unit-testable on the JVM.

```
UI (Compose)  ui/…            MainScreen · Home(Flight)/Map/Tracking/Payload/Mission/System · VideoPanel · TacticalMap
   │  collects GcsSnapshot (4 Hz StateFlow)       ▲ actions
ViewModel     MainActivity.kt MainViewModel (AndroidViewModel)
   │
Core          GcsCore.kt      routing, loops (heartbeat 1 Hz, tick 4 Hz, terrain 0.5 Hz), actions
   ├── mavlink/   MavlinkCodec (CRC, parser, encoder) · MavMessages · UdpMavlinkLink · CommandManager
   ├── vehicle/   VehicleState + VehicleStateReducer (pure) · LinkHealth · LinkMonitor (link diagnostics)
   ├── tracking/  TargetTracker (CAMERA_FOV_STATUS → validated TargetState)
   ├── guidance/  FollowPointCalculator · FollowStateMachine
   ├── safety/    SafetyEvaluator (follow gates, preflight)
   ├── terrain/   ElevationProvider (Google / simulated / none) · TerrainAssessor · ObstacleMonitor
   ├── camera/    ViewproCameraClient (TcpCameraClient) · CameraProtocol (SimCam / ViewproA10TProtocol)
   │              CameraCommandQueue · AuthorityArbiter · GestureInterpreter · CameraController
   ├── missions/  MissionProtocol (download/upload) · MissionValidator
   ├── logging/   EventLog (bounded ring) · RotatingFileLogSink (5 × 2 MB)
   └── settings/  AppSettings · EndpointConfig (SIMULATION / HARDWARE) · SettingsStore
```

Package `simulator` from the brief is the separate Python tool in `simulator/` (it must run on
Windows without the app). `mapping` and `video` live in `ui/map` and `ui/video` because they are
view components; their data comes from `GcsSnapshot`.

## Threading

| Work | Where |
|---|---|
| UDP receive loop | one coroutine on `Dispatchers.IO`; `start()` cancels and closes the previous one first (`activeReceivers()` is tested to stay at 1). One persistent MAVLink parser per source address, so frames split across datagrams are reassembled |
| UDP/TCP send | `withContext(Dispatchers.IO)`; never on the main thread |
| Camera TCP read + reconnect | `Dispatchers.IO`, exponential backoff 1–8 s |
| Camera command pump | 50 Hz coroutine draining `CameraCommandQueue` |
| Camera status poll | 5 Hz handshake request while connected (protocols with status feedback); status marked "not reported" after 2 s without a reply |
| Snapshot/safety tick | 4 Hz on `Dispatchers.Default` |
| Log file writes | single daemon thread executor |

## Data flow for target follow

1. `CAMERA_FOV_STATUS` from the configured vehicle system (any component) → `TargetTracker`
   (sentinel/range/jump checks, age) → `TargetState`.
2. `FollowPointCalculator` derives a follow point at the configured separation (never the target itself).
3. `SafetyEvaluator.followGates()` evaluates heartbeat, EKF, GPS, position, GUIDED, armed, battery,
   target freshness, camera, follow point, geofence, altitude, speed and terrain.
4. `FollowStateMachine` maps gates to `CAMERA_DISCONNECTED … FOLLOW_READY`. Only the operator's
   confirmed `enableFollow()` reaches `FOLLOW_ACTIVE`, and only if every critical gate passes.
5. While active, `GcsCore` sends `SET_POSITION_TARGET_GLOBAL_INT` (position-only mask, relative-alt
   frame) at ≤ 2 Hz with a dead band. Any critical gate failure latches `FOLLOW_SUSPENDED` and,
   if the link is up, requests LOITER. Latched states never return to ACTIVE by themselves.

## Simulation vs hardware separation

* Two independent `EndpointConfig` sets; the active profile is explicit and switching requires a
  confirmation dialog and stops any follow.
* SIMULATION shows a purple banner on every screen; the simulator camera protocol is refused in
  the HARDWARE profile; terrain in simulation without an API key is labelled "SIMULATED flat terrain".
* Test video is labelled "SIMULATED TEST PATTERN"/"SIMULATED VIDEO".

## Key design decisions

* **No fabricated values**: all telemetry fields are nullable and shown as "—" until received;
  values go "(STALE)" when the vehicle link is stale.
* **Commands are requests**: `CommandManager` reports REQUESTED → ACCEPTED/DENIED/…/TIMEOUT from
  `COMMAND_ACK`; messages without an ACK in MAVLink are recorded as `SENT_NO_ACK`.
* **Camera protocol isolation**: `CameraProtocol` adapters. The A10T adapter encodes the supplied
  samples and the operator's tracking reference byte-for-byte (golden-tested); tracking source
  codes, box commands and the 0x40 status reply follow ArduPilot's Viewpro driver. Status values
  are shown only when the camera reports them; otherwise "requested"/"not reported". An adapter
  with `implemented=false` makes the client refuse to connect.
* **Camera tracking**: `CameraController` owns the tracking request state (QUEUED → START SENT /
  STOP SENT / SEND FAILED); the tracking state shown to the operator is the camera's report
  (`GimbalStatus.tracking`), never assumed from the request. Automatic gimbal stops (focus loss,
  screen change, pause) are only sent if the GCS was moving the gimbal, because a rate command
  cancels the camera's tracker.

## Home page layout

```
┌ ☰ XAG SKYWATCH 360 GCS / page │ VEHICLE · MAVLINK UDP · MODE · BATTERY · GPS · ALT · GND SPD · CAMERA · TRACKING · FOLLOW · TIME ┐
│ VIDEO (fills the area; gestures; TRACK POINT/BOX · SRC · STOP TRACK)            │ STATUS             │
│                                                       ┌ ⤡  MAP   ⇄ SWAP  » ┐  │ link, mode, armed, │
│                                                       │ floating map (PiP)  │  │ lat/lon, alt, hdg, │
│                                                       │ tap = fly to here   │  │ speed, climb, GPS, │
│                                                       └─────────────────────┘  │ tgt dist, HB age … │
│ ARM · MOTOR TEST · TAKEOFF · GUIDED · FOLLOW · FOLLOW STOP · (ACK) · LOITER · MISSION · RTL                │
```

Navigation is a modal drawer opened from ☰ (closes after a choice). The video player and the map
keep the same composition call site whether full-size or picture-in-picture, so SWAP / resize /
collapse never recreate ExoPlayer or the map view.

Target details and follow gates are on TRACKING; camera functions (palettes, photo, record,
OSD) are on PAYLOAD.
* **Gesture logic is platform-free** (`GestureInterpreter`) so thresholds, clamping and stop
  behaviour are unit-tested; Compose only forwards pointer events.
