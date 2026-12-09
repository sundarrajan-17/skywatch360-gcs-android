package com.skywatch360.gcs.mavlink

import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Golden frames were produced by the independent Python codec in simulator/skywatch_sim/mavlink2.py,
 * whose CRC_EXTRA values are recomputed from the message field lists.
 */
class MavlinkCodecTest {
    private fun hex(s: String) = ByteArray(s.length / 2) { s.substring(it * 2, it * 2 + 2).toInt(16).toByte() }

    private val goldenHeartbeat = "fd090000000101000000040000000203890403dbb3"
    private val goldenFov = "fd3400000701640f010040e201004c52401c44f4170520a10700605c401c20041805407207000000803f0000000000000000000000000000724200000842f87a"
    private val goldenGpi = "fd1c0000090101210000e80300000008d0eb48b5205a4ac40000947500006aff14000000786915fd"
    private val goldenCmdLong = "fd20000000ffbe4c00000000803f000080400000000000000000000000000000000000000000b00001010e93"

    private fun parseAll(bytes: ByteArray): List<MavFrame> {
        val out = mutableListOf<MavFrame>()
        MavlinkParser().feed(bytes) { out += it }
        return out
    }

    @Test fun crcCheckValue() {
        assertEquals(0x6F91, MavlinkCrc.compute("123456789".toByteArray()))
    }

    @Test fun encodesHeartbeatIdenticalToReference() {
        val enc = MavlinkEncoder(1, 1)
        val bytes = enc.encode(Heartbeat(4, 2, 3, 0x89, 4, 3))
        assertArrayEquals(hex(goldenHeartbeat), bytes)
    }

    @Test fun encodesTruncatedCommandLongIdenticalToReference() {
        val enc = MavlinkEncoder(255, 190)
        val bytes = enc.encode(CommandLong(1, 1, MavCmd.DO_SET_MODE, 0, 1f, 4f))
        assertArrayEquals(hex(goldenCmdLong), bytes)
        assertEquals(32, bytes[1].toInt()) // trailing zero "confirmation" byte truncated
    }

    @Test fun decodesHeartbeat() {
        val f = parseAll(hex(goldenHeartbeat)).single()
        val hb = MavMessages.decode(f) as Heartbeat
        assertEquals(1, f.sysId); assertEquals(1, f.compId)
        assertEquals(4L, hb.customMode)
        assertEquals(MavAutopilot.ARDUPILOTMEGA, hb.autopilot)
        assertTrue(hb.baseMode and MavModeFlag.SAFETY_ARMED != 0)
    }

    @Test fun decodesCameraFovStatusScaling() {
        val f = parseAll(hex(goldenFov)).single()
        assertEquals(100, f.compId)
        val m = MavMessages.decode(f) as CameraFovStatus
        assertEquals(47.3980000, m.latImage / 1e7, 1e-9)
        assertEquals(8.5460000, m.lonImage / 1e7, 1e-9)
        assertEquals(488.0, m.altImage / 1000.0, 1e-9)
        assertEquals(60.5f, m.hfov, 1e-6f)
        assertEquals(1f, m.q[0], 0f)
    }

    @Test fun decodesNegativeValuesAndTruncatedPayload() {
        val f = parseAll(hex(goldenGpi)).single()
        val m = MavMessages.decode(f) as GlobalPositionInt
        assertEquals(-33.8688, m.lat / 1e7, 1e-9)
        assertEquals(151.2093, m.lon / 1e7, 1e-9)
        assertEquals(-150, m.vx)
        assertEquals(27000, m.hdgCdeg)
    }

    @Test fun roundTripAllOutgoingTypes() {
        val enc = MavlinkEncoder(255, 190)
        val msgs = listOf<MavMessage>(
            SetPositionTargetGlobalInt(0, 473977420, 85455940, 30f, typeMask = PositionTargetMask.POSITION_ONLY, targetSystem = 1, targetComponent = 1, coordinateFrame = MavFrameType.GLOBAL_RELATIVE_ALT_INT),
            MissionItemInt(0f, 0f, 0f, 0f, 473977420, 85455940, 25f, 3, MavCmd.NAV_WAYPOINT, 1, 1, MavFrameType.GLOBAL_RELATIVE_ALT_INT, 0, 1),
            MissionCount(5, 1, 1), MissionRequestInt(2, 1, 1), MissionAck(1, 1, 0), MissionRequestList(1, 1),
            StatusText(6, "hello"), CommandAck(176, MavResult.DENIED),
        )
        for (m in msgs) {
            val f = parseAll(enc.encode(m)).single()
            assertEquals(m, MavMessages.decode(f))
        }
    }

    @Test fun rejectsBadCrcAndResynchronises() {
        val good = hex(goldenHeartbeat)
        val bad = good.copyOf().also { it[it.size - 1] = (it[it.size - 1] + 1).toByte() }
        val parser = MavlinkParser()
        val out = mutableListOf<MavFrame>()
        parser.feed(byteArrayOf(0x00, 0x13) + bad + good) { out += it }
        assertEquals(1, out.size)
        assertEquals(1L, parser.stats.crcErrors)
    }

    @Test fun skipsUnknownMessageIds() {
        // msg id 0x123456 is not in the dialect
        val unknown = byteArrayOf(0xFD.toByte(), 1, 0, 0, 0, 1, 1, 0x56, 0x34, 0x12, 7, 0, 0)
        val parser = MavlinkParser()
        val out = mutableListOf<MavFrame>()
        parser.feed(unknown + hex(goldenHeartbeat)) { out += it }
        assertEquals(1, out.size)
        assertEquals(1L, parser.stats.unknownMessages)
    }

    @Test fun handlesFrameSplitAcrossFeeds() {
        val bytes = hex(goldenFov)
        val parser = MavlinkParser()
        val out = mutableListOf<MavFrame>()
        parser.feed(bytes.copyOfRange(0, 20)) { out += it }
        assertTrue(out.isEmpty())
        parser.feed(bytes.copyOfRange(20, bytes.size)) { out += it }
        assertNotNull(MavMessages.decode(out.single()))
    }

    @Test fun ekfFlagsNavigationUsable() {
        assertTrue(EkfFlags.navigationUsable(0x01 or 0x02 or 0x04 or 0x08 or 0x10 or 0x20))
        assertTrue(!EkfFlags.navigationUsable(0x02 or 0x10 or EkfFlags.CONST_POS_MODE))
        assertTrue(!EkfFlags.navigationUsable(0x02))
    }
}
