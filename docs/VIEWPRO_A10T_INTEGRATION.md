# Viewpro A10T TCP Protocol Integration

## Status: command frames from the supplied samples; tracking and status added

Sources:
* the operator-supplied `XagCam*Command` C# reference (29 byte arrays), reproduced byte-for-byte;
* the operator's C# `BuildTrackingCommand` (tracking start at an image point), reproduced
  byte-for-byte (`ViewproA10TProtocolTest.trackPointMatchesOperatorReference`);
* ArduPilot's open-source Viewpro driver (`libraries/AP_Mount/AP_Mount_Viewpro.cpp`) for the
  E1 start/stop source codes, the box (rectangle) commands and the status reply (frame 0x40).
  Its E1 layout matches the supplied STOP-TRACK sample byte for byte.

Everything from the ArduPilot source has been checked only against the simulator, not against
a real A10T. Verify on the camera (HARDWARE_TEST_MANUAL § 2 tracking rows).

## Frame structure (derived, consistent across all 29 samples)

```
EB 90 | N | <N-byte Viewpro frame> | SUM8(Viewpro frame)          network wrapper
55 AA DC | LEN | ID | payload | XOR(LEN..payload)                  Viewpro frame
           LEN = bytes from LEN through checksum (0x11 = 17); upper 2 bits (frame counter) = 0
```

This matches the Viewpro serial framing used by ArduPilot's AP_Mount_Viewpro driver (header
`55 AA DC`, 6-bit length, XOR checksum, frame 0x30 = A1+C1+E1).

### Frame 0x30 — A1 + C1 + E1 (14-byte payload)

| Bytes | Field | Values seen in samples |
|---|---|---|
| 0 | A1 mode | `01` rate / stop, `04` home, `0F` no gimbal action |
| 1–2 | yaw, int16 BE | `+2000` right, `-2000` left, `0` |
| 3–4 | pitch, int16 BE | `+2000` up, `-2000` down, `0` |
| 5–8 | A1 reserved | `00…`; pseudo-colour samples carry `1F FE 0E 38` in bytes 1–4 (sent verbatim) |
| 9–10 | C1 camera command | see table |
| 11–13 | E1 | `01 01 00` stop tracking; `00 05 01` / `00 05 00` AI-OSD on / off |

| C1 | Function | | C1 | Function |
|---|---|---|---|---|
| `0278` | zoom in | | `0381` | EO |
| `0238` | zoom out | | `0382` / `03C2` / `0482` | IR white / black / pseudo |
| `0040` | zoom stop | | `0383` / `03C3` / `0483` | EO+IR PiP white / black / pseudo |
| `04D0` | take photo | | `0384` / `03C4` / `0484` | IR+EO PiP white / black / pseudo |
| `0510` / `0550` | record start / stop | | `06D0` / `0710` | digital zoom + / − |

### Frame 0x01 — OSD

Payload `05 00` = "OsdOn", `05 01` = "OsdOff", **as named in the supplied code** (verify on the
camera; the naming may be inverted).

## Command mapping

| GCS command | Frame |
|---|---|
| `Rate(pan, tilt)` (gestures) | mode 01, yaw/pitch = rate ÷ 30 °/s × 2000, clamped ±2000 (linear, as in `XagCamPitchYawCommand`: x × 2000) |
| `StopMotion` (release, cancel, focus loss, pause, STOP) | mode 01, yaw = pitch = 0 (= `XagCamMoveStopCommand`) |
| `Center` | mode 04 (= `XagCamHomeCommand`) |
| Zoom in/out/stop, digital zoom, photo, record, 10 video modes | mode 0F + C1 |
| Stop tracking (EO/IR) | frame 0x30, mode 01, E1 = `src 01 00` (src 01 EO, 02 IR) — EO equals the supplied sample |
| Start tracking at a point | frame 0x31 = A2 `00 00 00 00` · C2 `00` · E2 `0A X Y` (X, Y int16 big-endian, X ±960, Y ±540 from the image centre) — the operator's `BuildTrackingCommand` |
| Start tracking a box | frame 0x31 with E2 `0B` (top-left) then frame 0x31 with E2 `0C` (bottom-right) |
| Explicit source EO/IR | before the coordinate frame: frame 0x30, E1 = `src 03 00` (start). With source AUTO only the coordinate frame is sent and the camera tracks on the image it shows |
| AI OSD | E1 `00 05 01/00` |
| OSD | frame 0x01 |
| Status request | frame 0x00 payload `00` (handshake) every 200 ms while connected |
| Status reply | frame 0x40: data[22] bits 3–4 tracker (0 stopped, 1 searching, 2 tracking, 3 lost), data[25..26] yaw and data[27..28] pitch (int16 BE × 360/65536, pitch negated), data[29] bits 0–2 image sensor − 1, data[32] bits 0–2 recording (1 = on), data[39..40] EO zoom × 0.1 |

### Coordinate mapping
A touch on the video is converted to picture coordinates first (letter-box bars removed, using
the decoded video aspect ratio), then `X = (x/width − 0.5) × 1920`, `Y = (y/height − 0.5) × 1080`,
i.e. the same as the reference `xNorm × (width / 2)` with `xNorm` from −1 to +1 and a
1920 × 1080 reference frame. If your reference used another `width`/`height`, change
`TrackPoint.HALF_W/HALF_H`.

### What cancels tracking
On Viewpro gimbals an angular-rate command takes the gimbal away from the tracker. Before this
release the GCS sent a "rate 0" stop whenever the app lost focus, changed screen or paused,
which silently cancelled tracking. Now those automatic stops are sent only if the gimbal was
actually being moved (or zoomed) by the GCS; the operator's STOP / STOP ALL still always sends.

`XagCamPointDownCommand` in the sample sends the HOME frame twice, so it is identical to HOME.
It is not exposed as a separate "point down" function.

## Assumptions to verify on the real A10T

1. **Rate units.** ±2000 is treated as full stick, mapped to 30 °/s in the GCS. The physical speed
   is unknown. Tune `ViewproA10TProtocol(fullScaleRateDps)` or the gesture sensitivity.
2. **Rate latching.** The GCS resends the current rate every 500 ms while dragging and always
   sends an explicit stop. Confirm the camera does not need a faster keep-alive.
3. **TCP endpoint.** The default `192.168.2.119:2000` is a placeholder. Set the IP/port your
   `SendCommand` uses in System → Configuration (HARDWARE profile).
4. **Sign conventions.** Right = +yaw and up = +pitch, as the samples are named. Check on the gimbal.
5. **OSD on/off naming** (see above).
6. **Replies.** The client parses incoming EB 90 or bare 55 AA DC frames, verifies both checksums
   and decodes frame 0x40. If the camera never answers the handshake, every value stays
   "not reported" and tracking shows "start SENT — camera reports no status" (never "TRACKING").
7. **Tracking frames.** Frame 0x31 for point/box and E1 start/stop source codes: confirm the
   camera starts, reports and stops tracking (HARDWARE_TEST_MANUAL 2.30–2.36).

## Testing without the camera

```bash
powershell -ExecutionPolicy Bypass -File scripts/run_simulator.ps1 -CamProtocol viewpro
```

In `viewpro` mode the simulator decodes the EB 90 frames, applies rate, zoom, mode, record,
OSD and tracking (start, point/box, stop, rate-cancels-tracking) to its simulated gimbal, answers
the handshake with a 0x40 status frame, and logs each frame (e.g. `VP RATE yaw=2000 pitch=0`,
`VP C1=0x03C2`, `VP TRACK POINT x=0 y=0`). `ViewproSimulatorIntegrationTest` drives the real controller, gesture logic and
TCP client against it.

## Gesture → command mapping (protocol-independent)

| Input | Command |
|---|---|
| Drag (one pointer) beyond 18 px slop | `Rate` ∝ displacement beyond 12 px dead band × sensitivity, clamped ±30 °/s |
| Release | `StopMotion` (bypasses the rate limit) |
| Pointer cancel, focus loss, app pause, leaving the screen, STOP button | `StopMotion` + `ZoomStop` |
| Wheel up / down | `Zoom(IN/OUT)` pulse, `ZoomStop` 300 ms after the last notch |
| Two-finger vertical drag (> 40 px) | `Zoom(IN)` (fingers up) / `Zoom(OUT)`; release → `ZoomStop` |
| `+` / `−` buttons (press and hold) | `Zoom` / `ZoomStop` |

Manual input takes authority and blocks automatic-tracker commands for 3 s (`AuthorityArbiter`).
