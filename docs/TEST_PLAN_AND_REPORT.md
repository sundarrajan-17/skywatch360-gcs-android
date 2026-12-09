# Test Plan and Test Report

Run date: 2026-10-29 (updated after the A10T adapter was added). Host: Windows 11 (10.0.26200), JDK 21.0.7, Gradle 8.9, AGP 8.7.3, Python 3.11.9.
Status legend: **PASS** = executed with evidence; **NOT RUN** = not executed (reason given);
**N/A** = blocked by a missing external dependency.

## Executed suites

Run 2026-12-08 (360 GCS release: UI redesign, tracking, motor test, stale-telemetry fix).
Host: Windows 11, JDK 21, Gradle 8.9, AGP 8.7.3, Python 3.11.

| Suite | Command | Result |
|---|---|---|
| Kotlin JVM unit tests (all, without the opt-in simulator suites) | `gradlew :app:testDebugUnitTest` | **111/111 PASS** |
| A10T golden frames (29 supplied samples + operator `BuildTrackingCommand` point frames, box, E1 start/stop EO/IR, status request, 0x40 decode) | `ViewproA10TProtocolTest` | **PASS** (part of the 111) |
| Parser reassembly: frame split at every byte, bridge-chunked stream (17/64/100/128/251 B), false start bytes | `ParserReassemblyTest` | **3/3 PASS** |
| Heartbeat split across two real UDP datagrams | `UdpLinkIntegrationTest.frameSplitAcrossDatagramsIsReassembled` | **PASS** |
| Link diagnostics (gap, transitions, recovery time, rates) | `LinkMonitorTest` | **2/2 PASS** |
| Motor-test checks on a noisy bench, landed state | `ManualCommandChecksTest.motorTestOnBenchWithSensorNoise` | **PASS** |
| Letter-box touch mapping; idle stop does not cancel tracking | `TrackingGeometryTest` | **3/3 PASS** |
| GcsCore ↔ simulator end-to-end (follow, camera, terrain) | `gradlew :app:testDebugUnitTest -PwithSimIT --tests "*SimulatorIntegrationTest*"` | **2/2 PASS** |
| MOTOR TEST (ACK) → ARM → TAKEOFF → FLY TO → mission upload ↔ simulator | same (`FlightCommandsSimulatorIntegrationTest`) | **1/1 PASS** |
| Camera tracking end-to-end over TCP/Viewpro frames: start (AUTO = reference frame only), camera-reported TRACKING, focus-loss stop does **not** cancel, STOP → STOPPED, explicit IR source → E1 start IR, refusal when disconnected | same (`ViewproSimulatorIntegrationTest`, 3 tests) | **3/3 PASS** |
| **Soak, 300 s**, simulator as serial-to-UDP bridge (64-byte datagrams) | same, `SKYWATCH_SOAK_S=300` (`LinkSoakSimulatorIntegrationTest`) | **PASS**: 5382 datagrams, 9238 frames, **3608 reassembled**, 0 CRC errors, **0 health transitions, 0 heartbeat gaps > 1.8 s, max heartbeat age 1018 ms**, 18.2 pkt/s, 30.7 frames/s, 0.98 HB/s |
| Telemetry interruption (simulator silent 10 s) and recovery | same (`telemetryInterruptionIsReportedAndRecovers`) | **PASS**: `CONNECTED -> STALE` logged with heartbeat age 3011 ms; `Heartbeat gap 10968 ms`; `recovered after 8068 ms` |
| Python simulator tests (incl. EXTENDED_SYS_STATE, bridge chunking reproduction, Viewpro tracking/status, SKYSIM TRACK) | `python -m unittest discover -s tests` | **35/35 PASS** |
| Root-cause reproduction (old behaviour) | `test_bridge_chunking_splits_frames_and_persistent_parser_recovers_all` | 64-byte bridge datagrams: persistent parser 186/186 frames; **reset-per-datagram (old) 115–120/186 (≈35 % lost, incl. heartbeats)** |
| MAVLink CRC_EXTRA recomputation (now 25 messages, EXTENDED_SYS_STATE = 130) | import of `skywatch_sim.mavlink2` | **PASS** |
| Debug APK build | `gradlew :app:assembleDebug` | **PASS** — `app-debug.apk`, SHA-256 in `.sha256` |
| Release APK build (unsigned: no keystore) | `gradlew :app:assembleRelease` | **PASS** — `app-release-unsigned.apk` |
| APK manifest | `aapt dump badging` | label `XAG SKYWATCH 360 GCS`, minSdk 24, targetSdk 35, permissions incl. WAKE_LOCK, CHANGE_WIFI_MULTICAST_STATE |
| Instrumented UI test (`NavigationTest`: drawer opens all six pages and closes, current page label, 9 bottom buttons, PiP swap/collapse/restore) | `gradlew connectedDebugAndroidTest` | compiled; **NOT RUN** — no device, no emulator image (`adb devices` empty) |
| Install and launch on the controller | `scripts\install_apk.ps1` | **NOT RUN** — no device |

JUnit XML: `app/build/test-results/testDebugUnitTest/`; HTML: `app/build/reports/tests/testDebugUnitTest/index.html`.

## Acceptance criteria

### A. Application and UI
| Criterion | Status | Evidence |
|---|---|---|
| App starts without crashing | NOT RUN | needs a device or emulator (`NavigationTest`) |
| Six destinations open | NOT RUN | `NavigationTest.allDestinationsOpen` written |
| Layout adapts | NOT RUN | weights/scroll used; check on the controller |
| Indicators update from repositories | PASS (core) | the end-to-end test reads `GcsSnapshot` health/mode/target/camera fed by live sim traffic |
| No simulated values shown as live | PASS (design + core) | nullable telemetry; SIM banner; "SIMULATED" terrain, video and camera protocol labels |
| Video loss does not crash | NOT RUN | ExoPlayer error → placeholder + retry; check on a device |

### B. MAVLink
| Criterion | Status | Evidence |
|---|---|---|
| Valid heartbeat detection | PASS | `VehicleStateReducerTest.acceptsConfiguredVehicleHeartbeat`, end-to-end test |
| Vehicle/component filtering | PASS | `ignoresOtherSystemsGcsAndCameraHeartbeats` |
| Telemetry decoding + units | PASS | `decodesTelemetryUnits`, `unknownSentinelsStayNull`, golden-frame tests |
| Invalid/malformed packets | PASS | `rejectsBadCrcAndResynchronises`, `skipsUnknownMessageIds`; sim `invalid` fault |
| UDP disconnect/reconnect | PASS | end-to-end: simulator killed and restarted; `restartKeepsSingleReceiver` |
| Foreign peer rejection | PASS | `dropsDatagramsFromForeignPeer` |
| Stale telemetry | PASS | `healthDistinguishesPacketsFromHeartbeatAndStale` |
| ACK / timeout / duplicates | PASS | `CommandManagerTest` (6 tests) |
| CAMERA_FOV_STATUS decoding | PASS | `decodesCameraFovStatusScaling`, `TargetTrackerTest` |
| Against real ArduCopter / SITL | NOT RUN | no hardware; SITL not installed |

### C. Camera control
| Criterion | Status | Evidence |
|---|---|---|
| Left/right drag → pan | PASS | `dragRightPansRightDragUpTiltsUp`; end-to-end: simulated gimbal pans |
| Up/down drag → tilt (+ invert option) | PASS | same, `invertTiltFlipsVerticalDirection` |
| Wheel / touch zoom | PASS | `wheelUpZoomsInAndPulseEnds`, `twoFingerVerticalDragZoomsAndStopsPan`, `invertWheel` |
| Tap/drag thresholds | PASS | `smallQuickPressIsATap…`, `releaseAfterDragStops…IsNotATap`, `movementBeyondSlop…` |
| Release stops | PASS | `releaseAfterDragStopsAndIsNotATap`; end-to-end: pan stays fixed after stop |
| Cancel/focus loss stops | PASS (logic) | `cancelAlwaysStopsMotionAndZoom`; Compose lifecycle/focus wiring not run on a device |
| Excessive command prevention | PASS | `largeJumpIsClampedToMaxRate`, `CameraCommandQueueTest` |
| TCP loss shown | PASS (sim) | `CameraSimTests.test_disconnect…`; the client reports DISCONNECTED and reconnects |
| Unsupported commands rejected | PASS | `noStatusRequestFrameAvailable`, `encodesExtendedCommands`; `TcpCameraClient.send` checks capabilities |
| Manual vs auto conflict | PASS | `AuthorityArbiterTest` |
| A10T frames match supplied samples | PASS | `ViewproA10TProtocolTest` (rate, stop, zoom, photo, record, D-zoom, 10 video modes, home, stop-track, OSD, AI-OSD) |
| Drag/wheel/buttons → A10T frames over TCP | PASS (sim) | `ViewproSimulatorIntegrationTest`: drag → `yaw=2000`, release → stop, wheel → `0278` then `0040`, IR black `03C2`, record `0510`, OSD, home; no bad frames |
| Corrupt camera data rejected | PASS | `corruptedChecksumsAreRejected`; sim `test_corrupt_frame_rejected` |
| Real A10T camera | NOT RUN | no hardware; replies/status undocumented |

### D. Target and follow
| Criterion | Status | Evidence |
|---|---|---|
| Valid target appears | PASS (core) | `validCoordinatesDecoded`; map marker not checked on a device |
| Invalid rejected | PASS | `int32MaxSentinelRejected…`, `outOfRangeAndNullIslandRejected` |
| Stale flagged | PASS | `staleAfterMaxAge` |
| Target loss inhibits follow | PASS | `targetLossSuspendsActiveFollow`, `eachConditionBlocksFollow` |
| Separation respected | PASS | `keepsConfiguredSeparationOnAircraftSide`, `fixedBearing` |
| Invalid nav state blocks | PASS | `eachConditionBlocksFollow` (ekf, gps, mode, armed), `missingEkfAndSysStatusFailsNavigation` |
| Suspends on failure | PASS | state-machine tests; end-to-end link loss → SUSPENDED |
| No auto-restart after reconnect | PASS | `suspendsOnGateFailureAndNeverAutoResumes`; end-to-end: still SUSPENDED 3 s after link recovery |
| Stop follow / override | PASS | `stopLatchesAndFaultBlocksEnable`; end-to-end stop → STOPPED |
| Vehicle actually flies to follow point | PASS (sim) | end-to-end: distance to follow point shrinks by > 10 m |

### E. Terrain and safety
| Criterion | Status | Evidence |
|---|---|---|
| Missing terrain reported | PASS | `unavailableWithoutProvider`, `missingSampleIsUnavailable` |
| Stale terrain reported | PASS | `staleSample` |
| Not described as obstacle detection | PASS | `limitationNeverClaimsObstacleDetection`; UI text on map and safety panel |
| Geofence/altitude gates | PASS | `geofenceRejectsFollowPointOutsideRadius`, `eachConditionBlocksFollow` (alt), `MissionValidatorTest` |
| Critical warnings logged | PASS | end-to-end asserts the logged `FOLLOW_ACTIVE -> FOLLOW_SUSPENDED` entry (CRITICAL level) |
| Google Elevation live call | NOT RUN | no API key; response parser tested |

### F. Windows integration
| Criterion | Status | Evidence |
|---|---|---|
| Simulator start/stop | PASS | every Python test starts and stops services; `run_integration_tests.ps1` |
| MAVLink traffic logged | PASS | `test_commands_are_logged` |
| TCP camera commands recorded | PASS | `test_commands_recorded` |
| Disconnect/reconnect scenarios | PASS | FC `stale/disconnect`, camera drop, end-to-end restart |
| Automated pass/fail | PASS | JUnit XML + unittest exit codes |
| Script exit codes | PASS | see G |
| Simulator GUI | NOT RUN | tkinter import verified; GUI not exercised interactively |

### G. Build and delivery
| Criterion | Status | Evidence |
|---|---|---|
| Debug APK | PASS | 13,946,910 bytes, debug-signed (apksigner verify), minSdk 24 / target 35 |
| Release APK | PASS (unsigned) | 9,937,507 bytes; no keystore provided |
| Unit tests | PASS | 98 + 4 end-to-end + 30 simulator |
| Installation | NOT RUN | no device or emulator; `install_apk.ps1` without a device exits non-zero with a clear message |
| SHA-256 | PASS | below and in `*.apk.sha256` |

```
35d8b26d2bb7b46d64334950bf128f02e8ac6385f46c974af5f797ef5f553bc1  app-debug.apk
d99201cfdacbeae7793b55657ff033758cba7e145067890af7f29f94a91a6dd9  app-release-unsigned.apk
```
(Any rebuild changes these values; the `.sha256` files next to the APKs always match the current build.)

## Defects found and fixed during testing
* Python `Message.seq` (frame sequence) shadowed the payload `seq` field: the simulator answered
  MISSION_REQUEST_INT with the wrong item. Renamed the field to `frame_seq`.
* Test helpers read OS-buffered datagrams sent before a fault was injected; added a time-bounded drain.
* Map taps inside the geofence circle were consumed by the osmdroid fence polygon (default click
  handler), so "Fly to here" and map planning did nothing inside the fence. The fence and route lines
  now pass taps through. Not covered by an automated test (needs a device); manual test 4.14a.
* On this PC, the test JVM could not start because a PATH entry contains quote characters. The
  scripts now sanitise PATH for their own process.

## Not covered / to do on hardware
See [LIMITATIONS_AND_HW_CHECKLIST.md](LIMITATIONS_AND_HW_CHECKLIST.md).
