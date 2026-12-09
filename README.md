# XAG SKYWATCH GCS — Ground Control Station

Android GCS (Kotlin, Jetpack Compose) for ArduPilot Copter over MAVLink 2/UDP, with a Viewpro
camera command channel over TCP, live video with on-screen pan/tilt/zoom gestures, target
coordinates from `CAMERA_FOV_STATUS`, a safety-gated target-follow workflow, a map, terrain
assessment, missions and preflight checks — plus a Windows simulator and test tooling.

> **Status:** the debug and release APKs build, and the JVM and simulator tests pass. The Viewpro
> A10T command frames are implemented from the 29 supplied sample frames and reproduced
> byte-for-byte. Camera status replies are not decoded, because none were supplied. Nothing has
> been tested yet on a real flight controller, on SITL, on the real camera or on an Android
> device or emulator. See [docs/LIMITATIONS_AND_HW_CHECKLIST.md](docs/LIMITATIONS_AND_HW_CHECKLIST.md).

## Quick start (Windows)

```bash
powershell -ExecutionPolicy Bypass -File scripts/check_environment.ps1
```
```bash
powershell -ExecutionPolicy Bypass -File scripts/build_debug_apk.ps1
```
```bash
powershell -ExecutionPolicy Bypass -File scripts/run_unit_tests.ps1
```
```bash
powershell -ExecutionPolicy Bypass -File scripts/run_integration_tests.ps1
```
```bash
powershell -ExecutionPolicy Bypass -File scripts/run_simulator.ps1 -ArmedGuided
```
```bash
powershell -ExecutionPolicy Bypass -File scripts/install_apk.ps1 -Launch
```
```bash
powershell -ExecutionPolicy Bypass -File scripts/build_release_apk.ps1
```

Equivalent raw commands: `gradlew.bat :app:assembleDebug`, `gradlew.bat :app:testDebugUnitTest`,
`gradlew.bat :app:testDebugUnitTest -PwithSimIT --tests "*SimulatorIntegrationTest*"`,
`cd simulator && python -m unittest discover -s tests`, `cd simulator && python -m skywatch_sim`.

APKs: `app/build/outputs/apk/debug/app-debug.apk`, `app/build/outputs/apk/release/app-release.apk`
(or `app-release-unsigned.apk` if no keystore is configured). Each has a `.sha256` file next to it.

## Using the app with the simulator

1. Start the simulator (`run_simulator.ps1 -ArmedGuided`). The emulator reaches it at `10.0.2.2`.
2. Launch the app. The SIMULATION profile is the default, and a purple banner marks every screen.
3. **HOME** screen: video (a test pattern) on the left, tactical map in the middle, a live status
   column on the right, and the GUIDED / FOLLOW / STOP FOLLOW / LOITER / MISSION / RTL bar below.
   Drag on the video to pan/tilt, use the wheel or two fingers to zoom, hold **+/−**, or press
   **STOP**. Target details and follow gates are on **TRACKING**; palettes, photo and record are on
   **PAYLOAD**. Add `-CamProtocol viewpro` to the simulator command to exercise the real A10T frames.
4. When the target is valid and every gate on **TRACKING → Follow gates** is green, **FOLLOW TARGET**
   becomes active. After you confirm, the aircraft is sent to the follow point, not to the target itself.
5. In the simulator GUI, trigger faults (link loss, stale or sentinel target, …). Follow suspends
   and stays suspended until you acknowledge and re-enable it.

## Layout

| Path | Contents |
|---|---|
| `app/src/main/java/com/skywatch360/gcs/` | `mavlink`, `vehicle`, `camera`, `tracking`, `guidance`, `safety`, `terrain`, `missions`, `logging`, `settings`, `ui/…`, `GcsCore.kt` |
| `app/src/test/` | 84 JVM unit tests (incl. UDP loopback and A10T golden frames), plus 2 simulator end-to-end tests |
| `app/src/androidTest/` | Compose navigation test (needs a device or emulator) |
| `simulator/` | Python 3 simulator for the FC, target, camera and video (stdlib only), with 29 tests |
| `scripts/` | Windows PowerShell build, test, install and simulator scripts |
| `docs/` | architecture, MAVLink, A10T, Windows setup, APK install, configuration, test report, limitations |

## Documentation

* [Architecture](docs/ARCHITECTURE.md)
* [MAVLink integration](docs/MAVLINK_INTEGRATION.md)
* [Viewpro A10T integration (frame format, assumptions to verify)](docs/VIEWPRO_A10T_INTEGRATION.md)
* [Windows setup, simulator, SITL, troubleshooting](docs/WINDOWS_SETUP.md)
* [APK installation and signing](docs/APK_INSTALL.md)
* [Configuration reference](docs/CONFIGURATION.md)
* [Test plan and report](docs/TEST_PLAN_AND_REPORT.md)
* [**Real-drone verification manual**](docs/HARDWARE_TEST_MANUAL.md) — bench, camera and flight test procedure with a result sheet
* [Limitations and hardware checklist](docs/LIMITATIONS_AND_HW_CHECKLIST.md)

## Safety

This GCS adds checks on top of ArduPilot's onboard failsafes, fence and arming checks. It never
replaces them. Terrain elevation data does not detect obstacles. Follow never restarts by itself
after a link loss or a safety interruption.
