package com.skywatch360.gcs.integration

import com.skywatch360.gcs.GcsCore
import com.skywatch360.gcs.GcsSnapshot
import com.skywatch360.gcs.core.Geo
import com.skywatch360.gcs.logging.EventLog
import com.skywatch360.gcs.mavlink.CopterMode
import com.skywatch360.gcs.mavlink.MavCmd
import com.skywatch360.gcs.settings.SettingsStore
import com.skywatch360.gcs.vehicle.LinkHealth
import kotlinx.coroutines.delay
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeTrue
import org.junit.Before
import org.junit.Test
import java.io.File
import java.util.concurrent.TimeUnit

/** MOTOR TEST → ARM → TAKEOFF → FLY TO → map-planned mission upload, against the Python simulator (starts disarmed on the ground). */
class FlightCommandsSimulatorIntegrationTest {
    private val fcPort = 14662
    private var sim: Process? = null
    private lateinit var core: GcsCore

    @Before fun setUp() {
        val dir = File("../simulator").takeIf { it.isDirectory } ?: File("simulator")
        assumeTrue(dir.isDirectory)
        sim = ProcessBuilder(
            System.getenv("SKYWATCH_PYTHON") ?: "python", "-m", "skywatch_sim", "--headless", "--quiet", "--no-video",
            "--bind", "127.0.0.1", "--fc-port", "$fcPort", "--cam-port", "5862",
        ).directory(dir).redirectErrorStream(true).redirectOutput(File(System.getProperty("java.io.tmpdir"), "skywatch_flightcmd_it.log")).start()
        Thread.sleep(800)
        assumeTrue("simulator failed to start", sim!!.isAlive)
        val prefs = MemoryPrefs().apply {
            edit().putString("profile", "SIMULATION").putString("sim.mavHost", "127.0.0.1").putInt("sim.mavRemote", fcPort)
                .putInt("sim.mavLocal", 0).putString("sim.camHost", "127.0.0.1").putInt("sim.camPort", 5862).apply()
        }
        core = GcsCore(SettingsStore(prefs), EventLog(), elevationApiKey = "")
        core.start()
    }

    @After fun tearDown() {
        core.shutdown()
        sim?.let { it.destroy(); it.waitFor(5, TimeUnit.SECONDS) }
    }

    private suspend fun await(what: String, timeoutMs: Long = 15_000, cond: (GcsSnapshot) -> Boolean): GcsSnapshot = try {
        withTimeout(timeoutMs) {
            var s = core.snapshot.value
            while (!cond(s)) { delay(100); s = core.snapshot.value }
            s
        }
    } catch (e: Exception) {
        val s = core.snapshot.value
        throw AssertionError("Timed out waiting for $what: health=${s.health} mode=${s.vehicle.mode} armed=${s.vehicle.armed} alt=${s.vehicle.altRelM}", e)
    }

    @Test fun armTakeoffFlyToAndUploadPlannedMission() = runBlocking {
        val s0 = await("on-ground vehicle with home") { it.health == LinkHealth.CONNECTED && it.vehicle.home != null && it.vehicle.altRelM != null }
        val home = s0.vehicle.home!!
        val target = Geo.destination(home, 0.0, 80.0)

        assertNotNull("fly-to refused on the ground", core.flyTo(target, 30.0))
        assertNotNull("takeoff refused while disarmed", core.takeoff(20.0))

        assertNull("motor test accepted while disarmed", core.motorTest(1, 4, 12.0, 1.0))
        assertTrue(core.commands.history.value.any { it.command == MavCmd.DO_MOTOR_TEST })

        assertNull(core.arm(true))
        await("armed") { it.vehicle.armed }
        assertNotNull("motor test refused while armed", core.motorTest(1, 1, 5.0, 1.0))
        assertNotNull("disarm allowed only on ground — still on ground so allowed", core.arm(true)) // already armed

        assertNull(core.takeoff(20.0))
        val climbing = await("climb above 10 m", 20_000) { (it.vehicle.altRelM ?: 0.0) > 10.0 }
        assertEquals(CopterMode.GUIDED, climbing.vehicle.mode)
        assertNotNull("disarm refused in the air", core.arm(false))

        assertNull(core.flyTo(target, 30.0))
        await("flies toward fly-to point", 25_000) { s -> s.vehicle.position?.let { Geo.distanceM(it, target) < 40.0 } == true }
        assertTrue(core.snapshot.value.flyTo != null)
        assertTrue(core.commands.history.value.any { it.command == MavCmd.NAV_TAKEOFF })

        listOf(0.0 to 60.0, 90.0 to 90.0, 200.0 to 70.0).forEach { (b, d) -> core.addPlannedWaypoint(Geo.destination(home, b, d)) }
        core.removeLastPlannedWaypoint()
        core.addPlannedWaypoint(Geo.destination(home, 180.0, 50.0))
        await("planned mission built") { it.plannedMission.size == 6 }
        assertNull(core.uploadPlannedMission())
        core.downloadMission()
        val items = core.missions.status.value.items
        assertEquals(6, items.size) // home, takeoff, 3 WP, RTL
        assertEquals(MavCmd.NAV_TAKEOFF, items[1].command)
        assertEquals(20.0, items[1].alt, 1e-3)
        assertTrue(items.subList(2, 5).all { kotlin.math.abs(it.alt - 30.0) < 1e-3 })
        assertEquals(MavCmd.NAV_RETURN_TO_LAUNCH, items.last().command)
    }
}
