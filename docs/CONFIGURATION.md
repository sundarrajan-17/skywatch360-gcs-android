# Configuration Reference

Edited in **System → Configuration** and stored in app SharedPreferences (`skywatch_settings`).
Each profile has its own endpoint set; switching profile requires confirmation and stops follow.

## Endpoints

| Setting | SIMULATION default | HARDWARE default | Notes |
|---|---|---|---|
| **MAVLink UDP port** (the only MAVLink setting in the UI) | 14560 (simulator port) | 14550 (GCS listens) | HARDWARE always listens on this port and replies to the detected vehicle. SIMULATION sends to the simulator at `10.0.2.2` (internal, not editable) |
| Vehicle SYSID / COMPID | detected | detected | from the first valid vehicle HEARTBEAT (not GCS/camera/gimbal/…, autopilot ≠ INVALID). Others are ignored while it is alive; switch only after 10 s of silence. Shown read-only in SYSTEM |
| Camera host / TCP port | `10.0.2.2` / 5760 | `192.168.2.119` / 2000 | hardware values are **placeholders** |
| Camera protocol | SKYSIM-CAM/1 | Viewpro A10T (EB90 frames from supplied samples) | simulation protocol refused in HARDWARE; A10T may also be used in SIMULATION with `-CamProtocol viewpro` |
| A10T full-scale rate | — | ±2000 counts = 30 °/s (code default) | physical speed unverified |
| Video URL | `testpattern://` | `rtsp://192.168.2.119:554/stream0` (placeholder) | `rtsp://`, `http(s)://`, `testpattern://` |
| RTSP over TCP | on | on | off = RTP over UDP |
| GCS sysid / compid | 255 / 190 | 255 / 190 | not editable in UI |

Video buffering (code defaults): min 300 ms, max 1500 ms, RTSP timeout 8 s, retry every 3 s.

## Safety thresholds

| Setting | Default | Effect |
|---|---|---|
| Heartbeat timeout | 3000 ms | vehicle link → STALE |
| Min GPS fix / satellites | 3D / 8 | follow gate |
| Min battery | 30 % | follow gate |
| GCS geofence radius | 500 m around home | follow point must be inside (supplements, does not replace, FC fence) |
| Altitude limits (relative) | 10–120 m | follow altitude must be inside |
| Require valid terrain | on | terrain gate critical |
| Min terrain clearance | 20 m | WARNING below |
| Terrain max age | 120 s | STALE above |
| Target max age | 2000 ms | target → STALE |
| Target jump | > 25 m at > 60 m/s needs confirmation by a 2nd report | |

## Follow

| Setting | Default |
|---|---|
| Separation | 30 m |
| Altitude | 30 m relative to home |
| Max speed (DO_CHANGE_SPEED) | 5 m/s (gate: 0.5–15) |
| Direction | behind along line of sight (or fixed bearing, default 180°) |
| Setpoint rate / dead band | ≤ 2 Hz, 2 m, keep-alive 2 s |
| On suspension | request LOITER (if link is up) |

## Gestures

| Setting | Default |
|---|---|
| Pan / tilt sensitivity | 0.15 °/s per px beyond dead band |
| Max rate | 30 °/s |
| Dead band / tap slop | 12 px / 18 px |
| Invert tilt / invert wheel | off / off — verify against A10T convention |
| Wheel pulse | 300 ms |
| Two-finger zoom threshold | 40 px |
| Tap selects target | off |
| Manual authority hold-off | 3 s |

## Maps and terrain

* Tile layers: OSM Mapnik, OpenTopoMap, USGS Topo, USGS Sat (osmdroid). Respect each provider's
  tile usage policy; heavy use needs your own tile server. "Offline tiles only" uses cached tiles or
  archives placed in the app's `osmdroid` directory.
* Terrain provider: Google Maps Elevation API when a key is configured, else (SIMULATION only) a
  labelled flat simulated terrain, else UNAVAILABLE. Key, never committed:

```
# local.properties
skywatch.elevationApiKey=YOUR_KEY
```

or env var `SKYWATCH_ELEVATION_API_KEY`. Elevation API use is billed and subject to Google's terms,
including restrictions on caching and use without a Google map; review them before deployment.
