package com.skywatch360.gcs.camera

import kotlin.math.roundToInt

/**
 * Viewpro A10T command frames, derived from the 29 sample frames supplied by the operator
 * (XagCam* C# reference code). Every sample is reproduced byte-for-byte by [ViewproA10TProtocolTest].
 *
 * Network wrapper:   EB 90 | N | <N bytes Viewpro frame> | SUM8(Viewpro frame)
 * Viewpro frame:     55 AA DC | LEN | FRAME_ID | payload | XOR(LEN .. payload)
 *                    LEN = byte count from LEN through the checksum (low 6 bits; frame counter bits = 0)
 *
 * Frame 0x30 (A1+C1+E1 combined), 14-byte payload:
 *   A1 (9 bytes): mode | yaw int16 BE | pitch int16 BE | 4 bytes
 *       mode 0x01 = manual rate (yaw +2000 = right, pitch +2000 = up, 0/0 = stop)
 *       mode 0x04 = home, mode 0x0F = no gimbal action (used with C1/E1 commands)
 *   C1 (2 bytes): camera command (zoom, video source/palette, photo, record, digital zoom)
 *   E1 (3 bytes): source | command | param — tracking / AI-OSD command
 * Frame 0x01, payload 05 xx: OSD on/off.
 *
 * Tracking and status feedback are not in the supplied samples. They follow ArduPilot's open
 * source Viewpro driver (libraries/AP_Mount/AP_Mount_Viewpro.cpp), whose E1 layout matches the
 * supplied STOP-TRACK sample byte for byte:
 *   E1 source: 0x01 EO, 0x02 IR;  E1 command: 0x01 stop, 0x03 start
 *   Tracking start/coordinates: combined frame 0x31 (A2 4 bytes = 0, C2 = 0, E2 = cmd | X int16 BE |
 *       Y int16 BE), byte-exact with the operator's C# BuildTrackingCommand reference; cmd 0x0A
 *       point (ArduPilot also defines 0x0B rect top-left, 0x0C rect bottom-right);
 *       x −960…+960, y −540…+540 from the image centre
 *   Frame 0x00 (handshake, payload 00): the gimbal answers with frame 0x40 (T1_F1_B1_D1):
 *       data[22] bits 3–4 tracker status, data[25..26] yaw and data[27..28] pitch (int16 BE,
 *       360/65536 °, pitch negated), data[29] bits 0–2 image sensor − 1, data[32] bits 0–2
 *       recording, data[39..40] EO zoom ×0.1 (IR zoom: data[29] bits 3–6 + 1)
 * These have not been verified against an A10T over the TCP wrapper. Rates between the sample
 * values (±2000, 0) are scaled linearly, as the reference XagCamPitchYawCommand does (x * 2000).
 */
class ViewproA10TProtocol(private val fullScaleRateDps: Double = 30.0) : CameraProtocol {
    override val name = "Viewpro A10T (EB90/55AADC, from supplied frames)"
    override val implemented = true
    override val isSimulation = false
    override val capabilities = CameraCapabilities(
        panTiltRate = true, zoomContinuous = true, videoModeSwitch = true, center = true, statusFeedback = true,
        digitalZoom = true, photo = true, recording = true, tracking = true, osd = true,
    )
    private val rx = ByteArray(512)
    private var rxLen = 0

    override fun encode(cmd: CameraCommand): ByteArray? = when (cmd) {
        is CameraCommand.Rate -> a1c1e1(MODE_RATE, yaw = toCounts(cmd.panDps), pitch = toCounts(cmd.tiltDps))
        CameraCommand.StopMotion -> a1c1e1(MODE_RATE)
        CameraCommand.Center -> a1c1e1(MODE_HOME)
        is CameraCommand.Zoom -> a1c1e1(MODE_NONE, c1 = if (cmd.direction == ZoomDirection.IN) C1_ZOOM_IN else C1_ZOOM_OUT)
        CameraCommand.ZoomStop -> a1c1e1(MODE_NONE, c1 = C1_ZOOM_STOP)
        is CameraCommand.DigitalZoom -> a1c1e1(MODE_NONE, c1 = if (cmd.direction == ZoomDirection.IN) C1_DZOOM_IN else C1_DZOOM_OUT)
        is CameraCommand.SetVideoMode -> videoMode(cmd.mode)
        CameraCommand.TakePhoto -> a1c1e1(MODE_NONE, c1 = C1_PHOTO)
        is CameraCommand.Recording -> a1c1e1(MODE_NONE, c1 = if (cmd.start) C1_REC_START else C1_REC_STOP)
        // The supplied STOP-TRACK sample also carries an A1 "rate 0/0"; kept verbatim for EO.
        is CameraCommand.StopTracking -> a1c1e1(MODE_RATE, e1 = byteArrayOf(cmd.source.code.toByte(), E1_STOP, 0x00))
        is CameraCommand.StartTracking -> a1c1e1(MODE_NONE, e1 = byteArrayOf(cmd.source.code.toByte(), E1_START, 0x00))
        is CameraCommand.TrackAt -> e2(E2_POINT, cmd.point)
        is CameraCommand.TrackBox -> e2(E2_RECT_TOP_LEFT, cmd.topLeft) + e2(E2_RECT_BOTTOM_RIGHT, cmd.bottomRight)
        is CameraCommand.AiOsd -> a1c1e1(MODE_NONE, e1 = byteArrayOf(0x00, 0x05, if (cmd.on) 0x01 else 0x00))
        // Sample naming kept as supplied: "OsdOn" sends 05 00, "OsdOff" sends 05 01.
        is CameraCommand.Osd -> wrap(viewpro(0x01, if (cmd.on) byteArrayOf(0x05, 0x00) else byteArrayOf(0x05, 0x01)))
        CameraCommand.RequestStatus -> wrap(viewpro(FRAME_HANDSHAKE, byteArrayOf(0x00)))
    }

    /**
     * Tracking coordinate command in the combined A2/C2/E2 frame 0x31, exactly as in the operator's
     * working C# reference (BuildTrackingCommand): 4 bytes A2 = 0 (no gimbal command), C2 = 0
     * (no camera command), then E2 = [cmd, X int16 big-endian, Y int16 big-endian]; X ±960, Y ±540.
     */
    private fun e2(cmd: Int, p: TrackPoint): ByteArray =
        wrap(viewpro(FRAME_A2C2E2, byteArrayOf(0, 0, 0, 0, 0, cmd.toByte(), (p.x shr 8).toByte(), p.x.toByte(), (p.y shr 8).toByte(), p.y.toByte())))

    private fun videoMode(m: VideoMode): ByteArray {
        val c1 = when (m) {
            VideoMode.EO -> 0x0381
            VideoMode.IR_WHITE -> 0x0382
            VideoMode.EO_IR_WHITE -> 0x0383
            VideoMode.IR_EO_WHITE -> 0x0384
            VideoMode.IR_BLACK -> 0x03C2
            VideoMode.EO_IR_BLACK -> 0x03C3
            VideoMode.IR_EO_BLACK -> 0x03C4
            VideoMode.IR_PSEUDO -> 0x0482
            VideoMode.EO_IR_PSEUDO -> 0x0483
            VideoMode.IR_EO_PSEUDO -> 0x0484
        }
        // The pseudo-colour samples carry these A1 parameter bytes; reproduced verbatim.
        val a1 = if (m == VideoMode.IR_PSEUDO || m == VideoMode.EO_IR_PSEUDO || m == VideoMode.IR_EO_PSEUDO) PSEUDO_A1 else ByteArray(8)
        return a1c1e1(MODE_NONE, a1Params = a1, c1 = c1)
    }

    fun toCounts(dps: Double): Int = (dps / fullScaleRateDps * FULL_SCALE).roundToInt().coerceIn(-FULL_SCALE, FULL_SCALE)

    private fun a1c1e1(mode: Int, yaw: Int = 0, pitch: Int = 0, a1Params: ByteArray? = null, c1: Int = 0, e1: ByteArray = ByteArray(3)): ByteArray {
        val p = ByteArray(14)
        p[0] = mode.toByte()
        if (a1Params != null) {
            System.arraycopy(a1Params, 0, p, 1, 8)
        } else {
            p[1] = (yaw shr 8).toByte(); p[2] = yaw.toByte()
            p[3] = (pitch shr 8).toByte(); p[4] = pitch.toByte()
        }
        p[9] = (c1 shr 8).toByte(); p[10] = c1.toByte()
        System.arraycopy(e1, 0, p, 11, 3)
        return wrap(viewpro(FRAME_A1C1E1, p))
    }

    override fun decode(bytes: ByteArray, count: Int, nowMs: Long): List<CameraEvent> {
        nowMsForDecode = nowMs
        val out = mutableListOf<CameraEvent>()
        for (i in 0 until count) {
            if (rxLen == rx.size) { out += CameraEvent.Malformed("rx overflow"); rxLen = 0 }
            rx[rxLen++] = bytes[i]
        }
        var pos = 0
        while (true) {
            while (pos < rxLen && !isStart(pos)) pos++
            if (rxLen - pos < 4) break
            if (u(pos) == 0xEB) {
                val n = u(pos + 2)
                if (rxLen - pos < 3 + n + 1) break
                val inner = rx.copyOfRange(pos + 3, pos + 3 + n)
                val ok = (inner.sumOf { it.toInt() and 0xFF } and 0xFF) == u(pos + 3 + n)
                out += if (ok) innerEvent(inner) else CameraEvent.Malformed("EB90 checksum")
                pos += if (ok) 4 + n else 1
            } else {
                val len = u(pos + 3) and 0x3F
                if (len < 3) { pos++; continue }
                if (rxLen - pos < 3 + len) break
                val inner = rx.copyOfRange(pos, pos + 3 + len)
                val ev = innerEvent(inner)
                out += ev
                pos += if (ev is CameraEvent.Malformed) 1 else 3 + len
            }
        }
        System.arraycopy(rx, pos, rx, 0, rxLen - pos)
        rxLen -= pos
        return out
    }

    private fun innerEvent(f: ByteArray): CameraEvent {
        if (f.size < 6 || (f[0].toInt() and 0xFF) != 0x55 || (f[1].toInt() and 0xFF) != 0xAA || (f[2].toInt() and 0xFF) != 0xDC) {
            return CameraEvent.Malformed("bad Viewpro header")
        }
        val len = f[3].toInt() and 0x3F
        if (f.size != 3 + len) return CameraEvent.Malformed("Viewpro length")
        var x = 0
        for (i in 3 until f.size - 1) x = x xor (f[i].toInt() and 0xFF)
        if (x != (f[f.size - 1].toInt() and 0xFF)) return CameraEvent.Malformed("Viewpro XOR")
        val id = f[4].toInt() and 0xFF
        if (id == FRAME_STATUS && f.size >= 5 + STATUS_MIN_DATA + 1) return CameraEvent.Status(parseStatus(f, nowMsForDecode))
        return CameraEvent.Frame(id, f.size)
    }

    /** Frame 0x40 (T1_F1_B1_D1); [f] starts at 0x55, data starts at f[5]. */
    private fun parseStatus(f: ByteArray, nowMs: Long): GimbalStatus {
        fun d(i: Int) = f[5 + i].toInt() and 0xFF
        fun s16(i: Int) = ((d(i) shl 8) or d(i + 1)).toShort().toInt()
        val sensor = (d(29) and 0x07) + 1
        val ir = sensor == 2 || sensor == 4
        return GimbalStatus(
            panDeg = s16(25) * 360.0 / 65536.0,
            tiltDeg = -s16(27) * 360.0 / 65536.0,
            zoomLevel = if (ir) ((d(29) shr 3) and 0x0F) + 1.0 else ((d(39) shl 8) or d(40)) * 0.1,
            reported = true,
            updatedMs = nowMs,
            imageSensor = sensor,
            tracking = TrackingStatus.entries[(d(22) and 0x18) shr 3],
            recording = (d(32) and 0x07) == 1,
        )
    }

    private var nowMsForDecode = 0L

    private fun isStart(i: Int) =
        (u(i) == 0xEB && i + 1 < rxLen && u(i + 1) == 0x90) ||
            (u(i) == 0x55 && i + 2 < rxLen && u(i + 1) == 0xAA && u(i + 2) == 0xDC)

    private fun u(i: Int) = rx[i].toInt() and 0xFF

    override fun reset() {
        rxLen = 0
    }

    companion object {
        const val FRAME_A1C1E1 = 0x30
        const val FRAME_HANDSHAKE = 0x00
        const val FRAME_A2C2E2 = 0x31
        const val FRAME_STATUS = 0x40
        const val STATUS_MIN_DATA = 41
        const val E1_STOP: Byte = 0x01
        const val E1_START: Byte = 0x03
        const val E2_POINT = 0x0A
        const val E2_RECT_TOP_LEFT = 0x0B
        const val E2_RECT_BOTTOM_RIGHT = 0x0C
        const val MODE_RATE = 0x01
        const val MODE_HOME = 0x04
        const val MODE_NONE = 0x0F
        const val FULL_SCALE = 2000
        const val C1_ZOOM_IN = 0x0278
        const val C1_ZOOM_OUT = 0x0238
        const val C1_ZOOM_STOP = 0x0040
        const val C1_PHOTO = 0x04D0
        const val C1_REC_START = 0x0510
        const val C1_REC_STOP = 0x0550
        const val C1_DZOOM_IN = 0x06D0
        const val C1_DZOOM_OUT = 0x0710
        private val PSEUDO_A1 = byteArrayOf(0x1F, 0xFE.toByte(), 0x0E, 0x38, 0, 0, 0, 0)

        /** 55 AA DC | LEN | id | payload | XOR(LEN..payload). */
        fun viewpro(frameId: Int, payload: ByteArray): ByteArray {
            val len = payload.size + 3
            val f = ByteArray(3 + len)
            f[0] = 0x55; f[1] = 0xAA.toByte(); f[2] = 0xDC.toByte()
            f[3] = len.toByte(); f[4] = frameId.toByte()
            System.arraycopy(payload, 0, f, 5, payload.size)
            var x = 0
            for (i in 3 until f.size - 1) x = x xor (f[i].toInt() and 0xFF)
            f[f.size - 1] = x.toByte()
            return f
        }

        /** EB 90 | N | frame | SUM8(frame). */
        fun wrap(frame: ByteArray): ByteArray {
            val out = ByteArray(frame.size + 4)
            out[0] = 0xEB.toByte(); out[1] = 0x90.toByte(); out[2] = frame.size.toByte()
            System.arraycopy(frame, 0, out, 3, frame.size)
            out[out.size - 1] = (frame.sumOf { it.toInt() and 0xFF } and 0xFF).toByte()
            return out
        }
    }
}
