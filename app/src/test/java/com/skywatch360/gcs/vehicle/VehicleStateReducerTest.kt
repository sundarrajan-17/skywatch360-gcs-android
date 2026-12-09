package com.skywatch360.gcs.vehicle

import com.skywatch360.gcs.mavlink.CopterMode
import com.skywatch360.gcs.mavlink.GlobalPositionInt
import com.skywatch360.gcs.mavlink.Heartbeat
import com.skywatch360.gcs.mavlink.MavAutopilot
import com.skywatch360.gcs.mavlink.MavFrame
import com.skywatch360.gcs.mavlink.MavMessage
import com.skywatch360.gcs.mavlink.MavType
import com.skywatch360.gcs.mavlink.SysStatus
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class VehicleStateReducerTest {
    private val filter = VehicleFilter(1, 1)
    private fun frame(sys: Int, comp: Int, m: MavMessage) = MavFrame(2, 0, sys, comp, m.msgId, m.toPayload(), false)
    private val copterHb = Heartbeat(CopterMode.GUIDED.number, 2, MavAutopilot.ARDUPILOTMEGA, 0x81 or 0x08, 4)

    private fun apply(s: VehicleState, sys: Int, comp: Int, m: MavMessage, now: Long = 1000) =
        VehicleStateReducer.reduce(s, frame(sys, comp, m), m, filter, now)

    @Test fun acceptsConfiguredVehicleHeartbeat() {
        val s = apply(VehicleState(), 1, 1, copterHb)
        assertTrue(s.heartbeatSeen)
        assertTrue(s.armed)
        assertEquals(CopterMode.GUIDED, s.mode)
    }

    @Test fun ignoresOtherSystemsGcsAndCameraHeartbeats() {
        var s = apply(VehicleState(), 2, 1, copterHb)
        s = apply(s, 1, 190, Heartbeat(0, MavType.GCS, MavAutopilot.INVALID, 0, 4))
        s = apply(s, 1, 100, Heartbeat(0, MavType.CAMERA, MavAutopilot.INVALID, 0, 4))
        s = apply(s, 1, 1, Heartbeat(0, MavType.GCS, MavAutopilot.INVALID, 0, 4))
        assertFalse(s.heartbeatSeen)
    }

    @Test fun decodesTelemetryUnits() {
        var s = apply(VehicleState(), 1, 1, GlobalPositionInt(0, 473977420, 85455940, 512_340, 30_100, 0, 0, 0, 9000))
        s = apply(s, 1, 1, SysStatus(0, 0, 0, 0, 15_870, 1234, 0, 0, 76))
        assertEquals(47.397742, s.position!!.lat, 1e-9)
        assertEquals(512.34, s.altMslM!!, 1e-9)
        assertEquals(30.1, s.altRelM!!, 1e-9)
        assertEquals(90.0, s.headingDeg!!, 1e-9)
        assertEquals(15.87, s.batteryVoltageV!!, 1e-9)
        assertEquals(12.34, s.batteryCurrentA!!, 1e-9)
        assertEquals(76, s.batteryPercent)
    }

    @Test fun unknownSentinelsStayNull() {
        val s = apply(VehicleState(), 1, 1, SysStatus(0, 0, 0, 0, 0xFFFF, -1, 0, 0, -1))
        assertNull(s.batteryVoltageV); assertNull(s.batteryCurrentA); assertNull(s.batteryPercent)
        val p = apply(VehicleState(), 1, 1, GlobalPositionInt(0, 0, 0, 0, 0, 0, 0, 0, 0xFFFF))
        assertNull(p.position)
        assertNull(p.headingDeg)
    }

    @Test fun healthDistinguishesPacketsFromHeartbeatAndStale() {
        val none = VehicleState()
        assertEquals(LinkHealth.NO_LINK, VehicleStateReducer.health(none, 0, 10_000, 3000))
        assertEquals(LinkHealth.PACKETS_NO_HEARTBEAT, VehicleStateReducer.health(none, 9_900, 10_000, 3000))
        val hb = apply(none, 1, 1, copterHb, now = 9_000)
        assertEquals(LinkHealth.CONNECTED, VehicleStateReducer.health(hb, 9_900, 10_000, 3000))
        assertEquals(LinkHealth.STALE, VehicleStateReducer.health(hb, 13_000, 13_000, 3000))
        assertEquals(LinkHealth.STALE, VehicleStateReducer.health(hb, 9_000, 20_000, 3000))
    }
}
