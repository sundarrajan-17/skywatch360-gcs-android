package com.skywatch360.gcs.integration

import com.skywatch360.gcs.GcsCore
import com.skywatch360.gcs.logging.EventLog
import com.skywatch360.gcs.settings.SettingsStore
import com.skywatch360.gcs.vehicle.LinkHealth
import kotlinx.coroutines.delay
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeTrue
import org.junit.Test
import java.io.File
import java.util.concurrent.TimeUnit

/**
 * Telemetry continuity against the Python simulator (real UDP, real GcsCore):
 *  - soak with the simulator behaving like a serial-to-UDP bridge (64-byte datagrams, frames split
 *    across datagrams), the condition that produced STALE every 20–40 s before the parser fix;
 *  - telemetry interruption and recovery (simulator stops sending for 10 s).
 * Soak length: environment variable SKYWATCH_SOAK_S (default 90 s).
 */
class LinkSoakSimulatorIntegrationTest {
    private var sim: Process? = null
    private var core: GcsCore? = null
    private val log = EventLog(capacity = 20_000)

    private fun start(fcPort: Int, vararg extra: String) {
        val dir = File("../simulator").takeIf { it.isDirectory } ?: File("simulator")
        assumeTrue("simulator directory not found", dir.isDirectory)
        sim = ProcessBuilder(
            listOf(System.getenv("SKYWATCH_PYTHON") ?: "python", "-m", "skywatch_sim", "--headless", "--quiet", "--no-video",
                "--bind", "127.0.0.1", "--fc-port", "$fcPort", "--cam-port", "${fcPort - 8800}") + extra,
        ).directory(dir).redirectErrorStream(true)
            .redirectOutput(File(System.getProperty("java.io.tmpdir"), "skywatch_soak_it.log")).start()
        Thread.sleep(800)
        assumeTrue("simulator failed to start (python available?)", sim!!.isAlive)
        val prefs = MemoryPrefs().apply {
            edit().putString("profile", "SIMULATION")
                .putString("sim.mavHost", "127.0.0.1").putInt("sim.mavRemote", fcPort).putInt("sim.mavLocal", 0)
                .putString("sim.camHost", "127.0.0.1").putInt("sim.camPort", fcPort - 8800)
                .putString("sim.video", "testpattern://").apply()
        }
        core = GcsCore(SettingsStore(prefs), log, elevationApiKey = "").also { it.start() }
    }

    @After fun tearDown() {
        core?.shutdown()
        sim?.let { it.destroy(); it.waitFor(5, TimeUnit.SECONDS); if (it.isAlive) it.destroyForcibly() }
    }

    private suspend fun awaitHealth(h: LinkHealth, timeoutMs: Long) = withTimeout(timeoutMs) {
        while (core!!.snapshot.value.health != h) delay(50)
    }

    @Test fun bridgeChunkedTelemetryStaysConnected() = runBlocking {
        val soakS = System.getenv("SKYWATCH_SOAK_S")?.toLongOrNull() ?: 90L
        start(14670, "--bridge-chunk", "64")
        awaitHealth(LinkHealth.CONNECTED, 15_000)
        val c = core!!
        val startStats = c.snapshot.value.linkStats
        var transitions = 0
        var last = LinkHealth.CONNECTED
        var maxHbAgeMs = 0L
        val end = System.nanoTime() + soakS * 1_000_000_000
        while (System.nanoTime() < end) {
            val s = c.snapshot.value
            if (s.health != last) { transitions++; last = s.health }
            if (s.vehicle.lastHeartbeatMs > 0) maxHbAgeMs = maxOf(maxHbAgeMs, s.nowMs - s.vehicle.lastHeartbeatMs)
            delay(100)
        }
        val st = c.snapshot.value.linkStats
        val gaps = log.entries.value.count { it.message.startsWith("Heartbeat gap") }
        println(
            "SOAK ${soakS}s bridge 64 B: datagrams ${st.packetsIn - startStats.packetsIn}, frames ${st.parser.framesOk - startStats.parser.framesOk}, " +
                "reassembled ${st.parser.reassembled - startStats.parser.reassembled}, CRC errors ${st.parser.crcErrors - startStats.parser.crcErrors}, " +
                "health transitions $transitions, heartbeat gaps >1.8 s: $gaps, max heartbeat age ${maxHbAgeMs} ms, rates ${c.snapshot.value.linkRates}",
        )
        assertTrue("frames were split across datagrams", st.parser.reassembled - startStats.parser.reassembled > 0)
        assertEquals("link left CONNECTED during soak", 0, transitions)
        assertEquals("heartbeat gaps", 0, gaps)
        assertEquals(0L, st.parser.crcErrors - startStats.parser.crcErrors)
        assertTrue("max heartbeat age $maxHbAgeMs ms", maxHbAgeMs < 2_000)
    }

    @Test fun telemetryInterruptionIsReportedAndRecovers() = runBlocking {
        // Simulator stops all telemetry at t = 10 s and resumes at t = 20 s.
        start(14672, "--scenario", "telemetry-stale")
        awaitHealth(LinkHealth.CONNECTED, 15_000)
        awaitHealth(LinkHealth.STALE, 20_000)
        val staleAt = System.nanoTime()
        awaitHealth(LinkHealth.CONNECTED, 20_000)
        val outageMs = (System.nanoTime() - staleAt) / 1_000_000
        val msgs = log.entries.value.map { it.message }
        println("INTERRUPTION: STALE for $outageMs ms; log: " + msgs.filter { it.startsWith("Link ") || it.startsWith("Heartbeat gap") })
        assertTrue(msgs.toString(), msgs.any { it.startsWith("Link CONNECTED -> STALE") && it.contains("last vehicle heartbeat") })
        assertTrue(msgs.toString(), msgs.any { it.contains("-> CONNECTED: recovered after") })
        assertTrue(msgs.toString(), msgs.any { it.startsWith("Heartbeat gap") })
    }
}
