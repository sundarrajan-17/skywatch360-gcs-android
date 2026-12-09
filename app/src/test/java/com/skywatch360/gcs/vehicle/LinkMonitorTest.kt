package com.skywatch360.gcs.vehicle

import com.skywatch360.gcs.logging.EventLog
import com.skywatch360.gcs.logging.LogLevel
import com.skywatch360.gcs.mavlink.LinkStats
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class LinkMonitorTest {
    @Test fun logsHeartbeatGapTransitionsAndRecoveryTime() {
        val log = EventLog()
        val m = LinkMonitor(log, windowMs = 10_000, gapWarnMs = 1_800)
        val v = VehicleState(heartbeatCount = 1, lastHeartbeatMs = 1_000)
        m.onVehicleHeartbeat(1_000, LinkStats(packetsIn = 10))
        m.onTick(1_000, LinkHealth.CONNECTED, v, LinkStats(packetsIn = 10, lastRxMs = 1_000))
        m.onTick(4_000, LinkHealth.STALE, v, LinkStats(packetsIn = 12, lastRxMs = 3_900))
        m.onVehicleHeartbeat(5_500, LinkStats(packetsIn = 20))
        m.onTick(5_500, LinkHealth.CONNECTED, v.copy(lastHeartbeatMs = 5_500), LinkStats(packetsIn = 20, lastRxMs = 5_500))
        val msgs = log.entries.value.map { it.message }
        assertTrue(msgs.toString(), msgs.any { it.startsWith("Heartbeat gap 4500 ms") && it.contains("10 datagrams") })
        assertTrue(msgs.toString(), msgs.any { it.startsWith("Link CONNECTED -> STALE") && it.contains("3000 ms ago") && it.contains("last datagram 100 ms ago") })
        assertTrue(msgs.toString(), msgs.any { it.contains("recovered after 1500 ms") })
        assertEquals(LogLevel.WARN, log.entries.value.first { it.message.startsWith("Heartbeat gap") }.level)
    }

    @Test fun computesReceiveRatesPerWindow() {
        val m = LinkMonitor(EventLog(), windowMs = 10_000)
        val v = VehicleState()
        m.onTick(1, LinkHealth.CONNECTED, v, LinkStats())
        repeat(10) { m.onVehicleHeartbeat(1 + it * 1000L, LinkStats()) }
        m.onTick(10_001, LinkHealth.CONNECTED, v, LinkStats(packetsIn = 500))
        assertEquals(50.0, m.rates.packetsPerS, 1e-9)
        assertEquals(1.0, m.rates.heartbeatsPerS, 1e-9)
    }
}
