package com.skywatch360.gcs.integration

import com.skywatch360.gcs.GcsCore
import com.skywatch360.gcs.GcsSnapshot
import com.skywatch360.gcs.logging.EventLog
import com.skywatch360.gcs.mavlink.CommandOutcome
import com.skywatch360.gcs.mavlink.CopterMode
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
 * Change 4 end-to-end: GCS in HARDWARE-style server mode (only the UDP port configured) with two
 * simulated autopilots on localhost streaming to it. SYSID/COMPID come from the heartbeat; the
 * second vehicle is ignored while the first is alive; commands reach the detected vehicle; after
 * the first goes silent the GCS moves to the remaining one. All vehicles here are SIMULATED.
 */
class VehicleAutoDetectSimulatorIntegrationTest {
    private val gcsPort = 14760
    private val sims = mutableListOf<Process>()
    private lateinit var core: GcsCore
    private val log = EventLog()

    private fun startSim(sysid: Int, fcPort: Int, camPort: Int): Process {
        val dir = File("../simulator").takeIf { it.isDirectory } ?: File("simulator")
        assumeTrue("simulator directory not found", dir.isDirectory)
        val p = ProcessBuilder(
            System.getenv("SKYWATCH_PYTHON") ?: "python", "-m", "skywatch_sim", "--headless", "--quiet", "--no-video",
            "--bind", "127.0.0.1", "--fc-port", "$fcPort", "--cam-port", "$camPort", "--sysid", "$sysid",
            "--gcs-addr", "127.0.0.1:$gcsPort",
        ).directory(dir).redirectErrorStream(true).redirectOutput(File(System.getProperty("java.io.tmpdir"), "skywatch_sim_auto_$sysid.log")).start()
        Thread.sleep(800)
        assumeTrue("simulator failed to start (python available?)", p.isAlive)
        sims += p
        return p
    }

    private fun kill(p: Process) {
        p.destroy(); p.waitFor(5, TimeUnit.SECONDS); if (p.isAlive) p.destroyForcibly()
    }

    @After fun tearDown() {
        if (::core.isInitialized) core.shutdown()
        sims.forEach(::kill)
    }

    private suspend fun await(what: String, timeoutMs: Long = 15_000, cond: (GcsSnapshot) -> Boolean): GcsSnapshot =
        try {
            withTimeout(timeoutMs) {
                while (!cond(core.snapshot.value)) delay(100)
                core.snapshot.value
            }
        } catch (e: Exception) {
            val s = core.snapshot.value
            throw AssertionError("Timed out waiting for $what. health=${s.health} sys=${s.vehicle.sysId}/${s.vehicle.compId}", e)
        }

    private fun dump() = log.entries.value.takeLast(40).joinToString("\n") { "${it.category} ${it.message}" } +
        "\nlink=" + core.snapshot.value.linkStats

    @Test fun detectsSysidFromHeartbeatIgnoresSecondVehicleAndSwitchesAfterTimeout() = runBlocking {
        val first = startSim(42, 14761, 5961)
        val prefs = MemoryPrefs().apply {
            edit().putString("profile", "HARDWARE").putInt("hw.mavLocal", gcsPort)
                .putString("hw.camHost", "127.0.0.1").putInt("hw.camPort", 5961)
                .putString("hw.video", "").apply()
        }
        core = GcsCore(SettingsStore(prefs), log, elevationApiKey = "")
        core.start()

        val s1 = await("vehicle 42 detected") { it.health == LinkHealth.CONNECTED }
        assertEquals(42, s1.vehicle.sysId)
        assertEquals(1, s1.vehicle.compId)

        startSim(7, 14762, 5962)
        delay(4000)
        val s2 = core.snapshot.value
        assertEquals("second vehicle must not be adopted", 42, s2.vehicle.sysId)
        assertEquals(LinkHealth.CONNECTED, s2.health)
        assertTrue(log.entries.value.any { it.message.contains("Ignoring heartbeat from another vehicle sysid 7") })

        // A command reaches the detected vehicle (its own COMMAND_ACK comes back).
        val r = core.setMode(CopterMode.LOITER, "LOITER")
        assertEquals(dump(), CommandOutcome.ACCEPTED, r.outcome)
        await("vehicle 42 in LOITER") { it.vehicle.mode == CopterMode.LOITER && it.vehicle.sysId == 42 }

        // Vehicle 42 disappears: after the selection timeout the GCS uses vehicle 7.
        kill(first)
        val s3 = await("switched to vehicle 7", 25_000) { it.health == LinkHealth.CONNECTED && it.vehicle.sysId == 7 }
        assertEquals(1, s3.vehicle.compId)
        assertEquals(CommandOutcome.ACCEPTED, core.setMode(CopterMode.LOITER, "LOITER").outcome)
    }
}
