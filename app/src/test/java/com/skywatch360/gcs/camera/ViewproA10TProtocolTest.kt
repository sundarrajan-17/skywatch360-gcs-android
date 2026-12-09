package com.skywatch360.gcs.camera

import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/** Golden frames: copied verbatim from the operator-supplied XagCam* reference commands. */
class ViewproA10TProtocolTest {
    private val p = ViewproA10TProtocol(fullScaleRateDps = 30.0)
    private fun hex(s: String) = s.split(' ').filter { it.isNotBlank() }.map { it.toInt(16).toByte() }.toByteArray()
    private fun assertFrame(expected: String, cmd: CameraCommand) =
        assertArrayEquals("$cmd", hex(expected), p.encode(cmd))

    @Test fun gimbalRateUpDownLeftRightAndStop() {
        assertFrame("EB 90 14 55 AA DC 11 30 01 00 00 07 D0 00 00 00 00 00 00 00 00 00 F7 EB", CameraCommand.Rate(0.0, 30.0))
        assertFrame("EB 90 14 55 AA DC 11 30 01 00 00 F8 30 00 00 00 00 00 00 00 00 00 E8 2D", CameraCommand.Rate(0.0, -30.0))
        assertFrame("EB 90 14 55 AA DC 11 30 01 F8 30 00 00 00 00 00 00 00 00 00 00 00 E8 2D", CameraCommand.Rate(-30.0, 0.0))
        assertFrame("EB 90 14 55 AA DC 11 30 01 07 D0 00 00 00 00 00 00 00 00 00 00 00 F7 EB", CameraCommand.Rate(30.0, 0.0))
        assertFrame("EB 90 14 55 AA DC 11 30 01 00 00 00 00 00 00 00 00 00 00 00 00 00 20 3D", CameraCommand.StopMotion)
    }

    @Test fun zoomPhotoRecordDigitalZoom() {
        assertFrame("EB 90 14 55 AA DC 11 30 0F 00 00 00 00 00 00 00 00 02 78 00 00 00 54 F9", CameraCommand.Zoom(ZoomDirection.IN))
        assertFrame("EB 90 14 55 AA DC 11 30 0F 00 00 00 00 00 00 00 00 02 38 00 00 00 14 79", CameraCommand.Zoom(ZoomDirection.OUT))
        assertFrame("EB 90 14 55 AA DC 11 30 0F 00 00 00 00 00 00 00 00 00 40 00 00 00 6E D9", CameraCommand.ZoomStop)
        assertFrame("EB 90 14 55 AA DC 11 30 0F 00 00 00 00 00 00 00 00 04 D0 00 00 00 FA F9", CameraCommand.TakePhoto)
        assertFrame("EB 90 14 55 AA DC 11 30 0F 00 00 00 00 00 00 00 00 05 10 00 00 00 3B 7B", CameraCommand.Recording(true))
        assertFrame("EB 90 14 55 AA DC 11 30 0F 00 00 00 00 00 00 00 00 05 50 00 00 00 7B FB", CameraCommand.Recording(false))
        assertFrame("EB 90 14 55 AA DC 11 30 0F 00 00 00 00 00 00 00 00 06 D0 00 00 00 F8 F9", CameraCommand.DigitalZoom(ZoomDirection.IN))
        assertFrame("EB 90 14 55 AA DC 11 30 0F 00 00 00 00 00 00 00 00 07 10 00 00 00 39 7B", CameraCommand.DigitalZoom(ZoomDirection.OUT))
    }

    @Test fun videoSourcesAndPalettes() {
        val expected = mapOf(
            VideoMode.EO to "EB 90 14 55 AA DC 11 30 0F 00 00 00 00 00 00 00 00 03 81 00 00 00 AC 5B",
            VideoMode.EO_IR_WHITE to "EB 90 14 55 AA DC 11 30 0F 00 00 00 00 00 00 00 00 03 83 00 00 00 AE 5F",
            VideoMode.IR_EO_WHITE to "EB 90 14 55 AA DC 11 30 0F 00 00 00 00 00 00 00 00 03 84 00 00 00 A9 5B",
            VideoMode.IR_WHITE to "EB 90 14 55 AA DC 11 30 0F 00 00 00 00 00 00 00 00 03 82 00 00 00 AF 5F",
            VideoMode.EO_IR_BLACK to "EB 90 14 55 AA DC 11 30 0F 00 00 00 00 00 00 00 00 03 C3 00 00 00 EE DF",
            VideoMode.IR_EO_BLACK to "EB 90 14 55 AA DC 11 30 0F 00 00 00 00 00 00 00 00 03 C4 00 00 00 E9 DB",
            VideoMode.IR_BLACK to "EB 90 14 55 AA DC 11 30 0F 00 00 00 00 00 00 00 00 03 C2 00 00 00 EF DF",
            VideoMode.EO_IR_PSEUDO to "EB 90 14 55 AA DC 11 30 0F 1F FE 0E 38 00 00 00 00 04 83 00 00 00 7E 93",
            VideoMode.IR_EO_PSEUDO to "EB 90 14 55 AA DC 11 30 0F 1F FE 0E 38 00 00 00 00 04 84 00 00 00 79 8F",
            VideoMode.IR_PSEUDO to "EB 90 14 55 AA DC 11 30 0F 1F FE 0E 38 00 00 00 00 04 82 00 00 00 7F 93",
        )
        assertEquals(VideoMode.entries.toSet(), expected.keys)
        expected.forEach { (m, f) -> assertFrame(f, CameraCommand.SetVideoMode(m)) }
    }

    @Test fun homeTrackingOsd() {
        assertFrame("EB 90 14 55 AA DC 11 30 04 00 00 00 00 00 00 00 00 00 00 00 00 00 25 45", CameraCommand.Center)
        assertFrame("EB 90 14 55 AA DC 11 30 01 00 00 00 00 00 00 00 00 00 00 01 01 00 20 3F", CameraCommand.StopTracking())
        assertFrame("EB 90 08 55 AA DC 05 01 05 00 01 E7", CameraCommand.Osd(true))
        assertFrame("EB 90 08 55 AA DC 05 01 05 01 00 E7", CameraCommand.Osd(false))
        assertFrame("EB 90 14 55 AA DC 11 30 0F 00 00 00 00 00 00 00 00 00 00 00 05 01 2A 5B", CameraCommand.AiOsd(true))
        assertFrame("EB 90 14 55 AA DC 11 30 0F 00 00 00 00 00 00 00 00 00 00 00 05 00 2B 5B", CameraCommand.AiOsd(false))
    }

    @Test fun proportionalRatesMatchReferenceScaling() {
        // XagCamPitchYawCommand: yaw = x * 2000, pitch = y * 2000
        assertEquals(1000, p.toCounts(15.0))
        assertEquals(-500, p.toCounts(-7.5))
        assertEquals(2000, p.toCounts(500.0)) // clamped
        val f = p.encode(CameraCommand.Rate(15.0, -7.5))!!
        assertEquals(0x03, f[9].toInt() and 0xFF); assertEquals(0xE8, f[10].toInt() and 0xFF) // +1000
        assertEquals(0xFE, f[11].toInt() and 0xFF); assertEquals(0x0C, f[12].toInt() and 0xFF) // -500
    }

    @Test fun everyEncodedFrameDecodesAsValid() {
        val cmds = listOf(CameraCommand.Rate(3.0, -4.0), CameraCommand.StopMotion, CameraCommand.Osd(true), CameraCommand.SetVideoMode(VideoMode.IR_PSEUDO))
        val stream = cmds.map { p.encode(it)!! }.reduce { a, b -> a + b }
        // feed in awkward chunks, with leading junk
        val data = byteArrayOf(0x00, 0x13) + stream
        val evs = mutableListOf<CameraEvent>()
        data.toList().chunked(5).forEach { c -> evs += p.decode(c.toByteArray(), c.size, 0) }
        val frames = evs.filterIsInstance<CameraEvent.Frame>()
        assertEquals(listOf(0x30, 0x30, 0x01, 0x30), frames.map { it.frameId })
        assertTrue(evs.none { it is CameraEvent.Malformed })
    }

    @Test fun corruptedChecksumsAreRejected() {
        val bad = p.encode(CameraCommand.StopMotion)!!.also { it[it.size - 1] = (it[it.size - 1] + 1).toByte() }
        assertTrue(p.decode(bad, bad.size, 0).first() is CameraEvent.Malformed)
        p.reset()
        val badInner = ViewproA10TProtocol.viewpro(0x30, ByteArray(14)).also { it[it.size - 1] = 0x7F }
        assertTrue(p.decode(badInner, badInner.size, 0).any { it is CameraEvent.Malformed })
    }

    /** Operator's C# BuildTrackingCommand: 55 AA DC 0D 31 | 00 00 00 00 | 00 | 0A | X BE | Y BE | XOR, wrapped EB 90 N … SUM. */
    @Test fun trackPointMatchesOperatorReference() {
        assertFrame("EB 90 10 55 AA DC 0D 31 00 00 00 00 00 0A 00 00 00 00 36 59", CameraCommand.TrackAt(TrackPoint(0, 0)))
        assertFrame("EB 90 10 55 AA DC 0D 31 00 00 00 00 00 0A FE 20 01 0E E7 37", CameraCommand.TrackAt(TrackPoint(-480, 270)))
        // Image centre and corners map to 0,0 and ±960/±540.
        assertEquals(TrackPoint(0, 0), TrackPoint.fromNormalized(0.5f, 0.5f))
        assertEquals(TrackPoint(-960, -540), TrackPoint.fromNormalized(0f, 0f))
        assertEquals(TrackPoint(960, 540), TrackPoint.fromNormalized(1f, 1f))
    }

    @Test fun trackBoxUsesSameFrameWithRectCommands() {
        val f = p.encode(CameraCommand.TrackBox(TrackPoint(-960, -540), TrackPoint(960, 540)))!!
        assertArrayEquals(
            hex("EB 90 10 55 AA DC 0D 31 00 00 00 00 00 0B FC 40 FD E4 92 D3") + hex("EB 90 10 55 AA DC 0D 31 00 00 00 00 00 0C 03 C0 02 1C ED F3"), f,
        )
    }

    @Test fun startAndStopTrackingPerSource() {
        // E1 = [source, cmd, param] in frame 0x30; STOP on EO equals the supplied sample.
        val irStop = p.encode(CameraCommand.StopTracking(TrackSource.IR))!!
        assertEquals(0x02, irStop[19].toInt() and 0xFF); assertEquals(0x01, irStop[20].toInt() and 0xFF)
        val eoStart = p.encode(CameraCommand.StartTracking(TrackSource.EO))!!
        assertEquals(0x01, eoStart[19].toInt() and 0xFF); assertEquals(0x03, eoStart[20].toInt() and 0xFF)
        assertTrue(p.capabilities.supports(CameraCommand.TrackAt(TrackPoint(0, 0))))
    }

    @Test fun statusRequestAndDecode() {
        assertFrame("EB 90 07 55 AA DC 04 00 00 04 E3", CameraCommand.RequestStatus)
        val d = ByteArray(45)
        d[22] = (2 shl 3).toByte()                     // tracker: TRACKING
        d[25] = 0x10; d[26] = 0x00                      // yaw 0x1000 → 22.5°
        d[27] = 0xF8.toByte(); d[28] = 0x00             // pitch raw −2048 → +11.25° (negated)
        d[29] = 0x01                                    // sensor 2 = IR
        d[32] = 0x01                                    // recording
        val frame = ViewproA10TProtocol.wrap(ViewproA10TProtocol.viewpro(0x40, d))
        val st = p.decode(frame, frame.size, 1234).filterIsInstance<CameraEvent.Status>().single().status
        assertEquals(TrackingStatus.TRACKING, st.tracking)
        assertEquals(22.5, st.panDeg!!, 1e-6)
        assertEquals(11.25, st.tiltDeg!!, 1e-6)
        assertEquals("IR", st.sensorLabel)
        assertEquals(true, st.recording)
        assertEquals(1234L, st.updatedMs)
        assertTrue(st.reported)
    }
}
