# Windows Setup, Simulator and Troubleshooting

## Prerequisites (verified on Windows 11 build 26200)

| Item | Version used | Notes |
|---|---|---|
| Windows | 10 / 11 x64 | |
| JDK | 17–21 (21.0.7 used) | Android Studio's bundled JBR works: set `JAVA_HOME=<Android Studio>\jbr` |
| Android SDK | platform `android-35`, build-tools `35.0.0`, platform-tools | via Android Studio SDK Manager or `sdkmanager` |
| Gradle | wrapper 8.9 (in repo) | no global Gradle needed |
| Android Gradle Plugin / Kotlin | 8.7.3 / 2.0.21 | |
| Python | 3.9+ (3.11.9 used), stdlib only | tkinter for the GUI |
| Android Studio | any current stable (optional for CLI builds) | |

Run `scripts\check_environment.ps1` — it lists anything missing and exits non-zero.

If PowerShell blocks scripts: `powershell -ExecutionPolicy Bypass -File scripts\<name>.ps1`.

## Build and test

```bash
powershell -ExecutionPolicy Bypass -File scripts/build_debug_apk.ps1
```
```bash
powershell -ExecutionPolicy Bypass -File scripts/run_unit_tests.ps1
```
```bash
powershell -ExecutionPolicy Bypass -File scripts/run_integration_tests.ps1
```

## Simulator

```bash
powershell -ExecutionPolicy Bypass -File scripts/run_simulator.ps1
```

| Service | Default | Notes |
|---|---|---|
| Flight controller (MAVLink 2) | UDP 14560 | learns the GCS from its heartbeat; `-GcsAddr 127.0.0.1:14550` streams without waiting (server-mode apps) |
| Camera component | sysid 1 / compid 100 inside the FC stream | HEARTBEAT (type CAMERA) + CAMERA_FOV_STATUS |
| Camera/gimbal | TCP 5760 | `-CamProtocol skysim` (default text protocol, live status) or `viewpro` (decodes the real A10T EB90 command frames; sends no replies) |
| Video | HTTP 8090 `/video.mp4` | needs `-VideoFile <mp4>`; failure toggle returns 503 |

GUI: start/stop each service, FC faults (stale, disconnect, invalid frames, no ACK, heartbeat
stop, packet loss), target modes (moving, static, sentinel INT32_MAX, stale, jump, invalid
range), camera faults (malformed, no ACK, refuse, drop clients), video failure, live state, filtered
log, CSV/JSON export.

Headless scenarios: `nominal, stale-target, sentinel-target, target-jump, link-loss,
telemetry-stale, camera-drop, invalid-data, video-loss`, e.g.

```bash
powershell -ExecutionPolicy Bypass -File scripts/run_simulator.ps1 -Headless -Scenario link-loss -Duration 60 -Export sim_events.csv
```

`-ArmedGuided` starts the simulated vehicle armed in GUIDED at 30 m so follow can be exercised.
Bind to `127.0.0.1` (`-Bind 127.0.0.1`) unless a physical controller on the LAN must reach it, and
never expose the simulator to untrusted networks.

## Test configurations

1. **Emulator + simulator** — the default SIMULATION profile targets `10.0.2.2:14560` (host
   loopback as seen from the emulator) and camera `10.0.2.2:5760`. Video `testpattern://` or
   `http://10.0.2.2:8090/video.mp4`.
2. **Controller/phone + simulator** — run the simulator with `-Bind 0.0.0.0`, allow Python
   through Windows Firewall (private network), and set the SIMULATION profile hosts to the PC's LAN IP.
3. **App + ArduPilot SITL** — see below. Use the SIMULATION profile, set camera protocol as needed.
4. **Real FC + Viewpro** — HARDWARE profile with the A10T adapter. Set the camera IP/port first (docs/VIEWPRO_A10T_INTEGRATION.md).

## ArduPilot SITL (WSL2, Ubuntu)

```bash
git clone --recurse-submodules https://github.com/ArduPilot/ardupilot.git && cd ardupilot
Tools/environment_install/install-prereqs-ubuntu.sh -y && . ~/.profile
./waf configure --board sitl && ./waf copter
Tools/autotest/sim_vehicle.py -v ArduCopter --console --map --out=udp:<WINDOWS_HOST_IP>:14550
```

* `<WINDOWS_HOST_IP>` is the Windows side of the WSL vNIC (`ip route | grep default` in WSL) or
  `127.0.0.1` with WSL mirrored networking.
* Use the app's HARDWARE-style **server** mode on the SIMULATION profile: remote host blank,
  local port 14550. For the emulator add `adb emu redir add udp:14550:14550`.
* Don't run the Python FC simulator on the same port. SITL sysid is 1, autopilot compid 1.
* SITL does not emit Viewpro `CAMERA_FOV_STATUS` unless a mount/camera is configured
  (`MNT1_TYPE`, `CAM1_TYPE`); use the Python simulator for target-coordinate tests.

## RTSP test stream (optional)

With [MediaMTX](https://github.com/bluenviron/mediamtx) running and ffmpeg installed:

```bash
ffmpeg -re -f lavfi -i testsrc=size=1280x720:rate=30 -c:v libx264 -tune zerolatency -f rtsp rtsp://127.0.0.1:8554/test
```

Set the video URL to `rtsp://10.0.2.2:8554/test` (emulator) and toggle RTSP-over-TCP as needed.
Emulator playback does not validate the controller's hardware decoder.

## Troubleshooting

| Symptom | Cause / fix |
|---|---|
| Tests fail with `Could not find or load main class Files` | A PATH entry contains a `"` (here: a Visual Studio 2019 MSVC entry). The scripts strip such entries for their own process; to fix permanently edit the PATH in System Properties. Run `gradlew --stop` after changing PATH. |
| `gradlew` cannot download the distribution | `services.gradle.org` unreachable from Java on this PC (timeouts) although other hosts work. Place `gradle-8.9-bin.zip` under `%USERPROFILE%\.gradle\wrapper\dists\gradle-8.9-bin\<hash>\` or allow Java through the firewall/proxy. |
| `SDK location not found` | create `local.properties` with `sdk.dir=C:\\Users\\<you>\\AppData\\Local\\Android\\Sdk` |
| App shows "UDP OK · NO VEHICLE HB" | packets arrive but no heartbeat from the configured sysid/compid — check Vehicle sysid/compid in System |
| "NO LINK" in emulator | simulator not running, or Windows Firewall blocks Python; host must be `10.0.2.2` |
| Camera stays CONNECTING (A10T) | wrong camera IP/port, camera not on the controller's network, or the TCP port is not the one the reference `SendCommand` uses |
| Map tiles blank | no internet or offline-only enabled; OSM tiles require network unless cached |
