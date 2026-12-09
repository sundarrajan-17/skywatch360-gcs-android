# Known Limitations and Hardware-Validation Checklist

## Known limitations

1. **Viewpro A10T: commands only.** The command frames are built from the 29 supplied samples.
   Camera replies (angles, zoom level, confirmed mode or recording) are not decoded, so these are
   shown as "requested". Not available: focus, absolute angle control, status request. The rate
   scale (2000 = full stick, mapped to 30 °/s), the TCP IP/port and the OSD on/off naming are unverified.
2. **No real flight-controller, SITL or camera test** was executed. All results are simulator-based.
3. **No emulator or device run** of the APK in this environment (no emulator image installed); the
   instrumented `NavigationTest` is written but not executed.
4. **Terrain ≠ obstacle detection.** Elevation data cannot see trees, wires, towers, buildings or
   vehicles. `ObstacleMonitor` reports "No obstacle sensor integrated".
5. **No visual tracker.** Target = CAMERA_FOV_STATUS image-centre ground point; accuracy depends on
   attitude, altitude, calibration and terrain; no confidence value is available from that source.
6. GCS-side geofence is a circle around home only; polygon fences/FC fence download not implemented.
7. No foreground service: if Android kills the backgrounded app the GCS heartbeat stops
   (ArduPilot's GCS failsafe, if enabled, will act). Keep the app in the foreground in flight.
8. MAVLink signing not verified; mission editing UI is not provided (download/validate/re-upload only).
9. Map aircraft-icon rotation sign (osmdroid) and wheel-direction mapping on the controller must be checked.
10. Android Studio was not installed on this PC (installer reported success without UAC
    elevation completing); builds used the command-line SDK.

## Hardware-validation checklist

Perform on the bench with propellers removed before any flight.

**Link**
- [ ] Vehicle sysid/compid; heartbeat → CONNECTED; unplug link → STALE within 3 s
- [ ] Telemetry units: altitude, battery V/%, GPS sats/fix, heading match Mission Planner/QGC
- [ ] Message rates after SET_MESSAGE_INTERVAL (check COMMAND_ACK results in System → Commands)
- [ ] No second GCS app is bound to UDP 14550 on the controller

**Commands**
- [ ] GUIDED / LOITER / RTL / AUTO each ACCEPTED and reflected in the HEARTBEAT mode
- [ ] Denied command shows DENIED (e.g. GUIDED without position)
- [ ] DO_CHANGE_SPEED accepted by the firmware version in use
- [ ] Mission download/upload against FC; validation errors block upload

**Camera / gimbal (A10T)**
- [ ] TCP IP/port the reference `SendCommand` uses; GCS is the TCP client; reconnect after camera power cycle
- [ ] Each Payload-screen button does what its sample name says (EO, 9 IR/PiP palettes, photo, record, D-zoom, OSD, AI-OSD, stop track, home)
- [ ] Real pan/tilt speed at ±2000 counts and at ±1000 (linearity); set `fullScaleRateDps`
- [ ] Camera keeps moving between 500 ms rate resends, stops on the explicit stop frame
- [ ] Capture camera reply frames (Payload → Diagnostics "Frames from camera") for future status decoding
- [ ] Drag right pans right; drag up tilts in the expected direction (`invert tilt`)
- [ ] Release stops motion every time; app backgrounding stops motion; cable pull → camera behaviour documented
- [ ] Zoom wheel/buttons/two-finger; limits respected; reported zoom matches camera
- [ ] EO/IR switch

**Target**
- [ ] CAMERA_FOV_STATUS source component and rate; INT32_MAX when looking at sky
- [ ] Reported coordinate vs surveyed ground marker at several altitudes/angles (record error)

**Video**
- [ ] RTSP URL, TCP vs UDP transport, latency (stopwatch-on-screen method), loss/recovery

**Follow (SITL first, then tethered/low-risk field test)**
- [ ] Each gate blocks activation (pull GPS, low battery parameter, wrong mode, stale target)
- [ ] Follow point offset and side correct on map; aircraft holds separation
- [ ] Link loss → SUSPENDED, LOITER requested; recovery does **not** resume follow
- [ ] STOP FOLLOW and RC mode-switch override take effect immediately
- [ ] ArduPilot failsafes (RC, GCS, battery, fence, EKF) configured and tested independently

**Deployment**
- [ ] Release APK signed; SHA-256 recorded; controller Android version/ABI/RAM recorded
- [ ] Simulator not reachable from flight network; HARDWARE profile selected; no SIM banner
