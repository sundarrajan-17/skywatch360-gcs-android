package com.skywatch360.gcs.integration

import android.content.SharedPreferences
import com.skywatch360.gcs.GcsCore
import com.skywatch360.gcs.GcsSnapshot
import com.skywatch360.gcs.camera.CameraCommand
import com.skywatch360.gcs.camera.CameraLinkState
import com.skywatch360.gcs.core.Geo
import com.skywatch360.gcs.guidance.FollowState
import com.skywatch360.gcs.logging.EventLog
import com.skywatch360.gcs.mavlink.CopterMode
import com.skywatch360.gcs.missions.WaypointFile
import com.skywatch360.gcs.settings.SettingsStore
import com.skywatch360.gcs.terrain.TerrainStatus
import com.skywatch360.gcs.vehicle.LinkHealth
import kotlinx.coroutines.delay
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeTrue
import org.junit.Before
import org.junit.Test
import java.io.File
import java.util.concurrent.TimeUnit

/**
 * End-to-end: the real GcsCore (UDP MAVLink + TCP camera + follow + safety) against the Python
 * Windows simulator. Run with: gradlew :app:testDebugUnitTest -PwithSimIT --tests "*SimulatorIntegrationTest*"
 */
class SimulatorIntegrationTest {
    private val fcPort = 14660
    private val camPort = 5860
    private var sim: Process? = null
    private lateinit var core: GcsCore
    private val log = EventLog()

    private fun startSim() {
        val dir = File("../simulator").takeIf { it.isDirectory } ?: File("simulator")
        assumeTrue("simulator directory not found", dir.isDirectory)
        sim = ProcessBuilder(
            System.getenv("SKYWATCH_PYTHON") ?: "python", "-m", "skywatch_sim", "--headless", "--quiet", "--no-video",
            "--armed-guided", "--bind", "127.0.0.1", "--fc-port", "$fcPort", "--cam-port", "$camPort",
        ).directory(dir).redirectErrorStream(true).redirectOutput(File(System.getProperty("java.io.tmpdir"), "skywatch_sim_it.log")).start()
        Thread.sleep(800)
        assumeTrue("simulator failed to start (python available?)", sim!!.isAlive)
    }

    private fun stopSim() {
        sim?.let { it.destroy(); it.waitFor(5, TimeUnit.SECONDS); if (it.isAlive) it.destroyForcibly() }
        sim = null
    }

    @Before fun setUp() {
        startSim()
        val prefs = MemoryPrefs().apply {
            edit().putString("profile", "SIMULATION")
                .putString("sim.mavHost", "127.0.0.1").putInt("sim.mavRemote", fcPort).putInt("sim.mavLocal", 0)
                .putString("sim.camHost", "127.0.0.1").putInt("sim.camPort", camPort)
                .putString("sim.video", "testpattern://").apply()
        }
        core = GcsCore(SettingsStore(prefs), log, elevationApiKey = "")
        core.start()
    }

    @After fun tearDown() {
        core.shutdown()
        stopSim()
    }

    private suspend fun await(what: String, timeoutMs: Long = 15_000, cond: (GcsSnapshot) -> Boolean): GcsSnapshot =
        try {
            withTimeout(timeoutMs) {
                while (true) {
                    val s = core.snapshot.value
                    if (cond(s)) return@withTimeout s
                    delay(100)
                }
                @Suppress("UNREACHABLE_CODE") core.snapshot.value
            }
        } catch (e: Exception) {
            val s = core.snapshot.value
            throw AssertionError("Timed out waiting for $what. health=${s.health} follow=${s.followState} target=${s.target.validity} " +
                "cam=${s.cameraLink} terrain=${s.terrain.status} failing=${s.gates.filter { !it.passed }.map { it.id + ":" + it.detail }}", e)
        }

    @Test fun importedWaypointFileUploadsAndReadsBack() = runBlocking {
        await("vehicle heartbeat") { it.health == LinkHealth.CONNECTED }
        val file = File("../docs/sample_mission.waypoints").takeIf { it.exists() } ?: File("docs/sample_mission.waypoints")
        val items = WaypointFile.parse(file.readText())
        core.missions.load(items, file.name)
        assertTrue("upload accepted", core.uploadMission())
        core.downloadMission()
        val back = core.missions.status.value.items
        assertEquals(items.size, back.size)
        items.zip(back).forEach { (a, b) ->
            assertEquals(a.command, b.command)
            assertEquals(a.lat, b.lat, 1e-6)
            assertEquals(a.lon, b.lon, 1e-6)
            assertEquals(a.alt, b.alt, 1e-3)
        }
    }

    @Test fun followLifecycleAgainstSimulator() = runBlocking {
        val s0 = await("vehicle heartbeat") { it.health == LinkHealth.CONNECTED && it.vehicle.mode == CopterMode.GUIDED && it.vehicle.armed }
        assertTrue(s0.vehicle.position!!.isValid)

        await("camera TCP + valid target") { it.cameraLink == CameraLinkState.CONNECTED && it.target.isUsable }
        val ready = await("FOLLOW_READY", 20_000) { it.followState == FollowState.FOLLOW_READY && it.terrain.status == TerrainStatus.VALID }
        assertTrue("follow point is not the target", Geo.distanceM(ready.followPoint!!.position, ready.target.lastValid!!.position) > 20)

        // Camera gestures path: rate command moves the simulated gimbal, stop halts it.
        val pan0 = await("gimbal status") { it.gimbal.reported }.gimbal.panDeg!!
        core.camera.submitManual(CameraCommand.Rate(20.0, 0.0))
        val moved = await("gimbal pans") { (it.gimbal.panDeg ?: pan0) > pan0 + 5 }
        core.camera.stopAll("test")
        delay(600)
        val stopped = core.snapshot.value.gimbal.panDeg!!
        delay(600)
        assertEquals(stopped, core.snapshot.value.gimbal.panDeg!!, 0.05)
        assertTrue(moved.gimbal.panDeg!! > pan0)

        // Enable follow: speed limit must be ACKed, then setpoints drive the vehicle.
        assertNull(core.enableFollow())
        val active = await("FOLLOW_ACTIVE") { it.followState == FollowState.FOLLOW_ACTIVE }
        val d0 = Geo.distanceM(active.vehicle.position!!, active.followPoint!!.position)
        await("vehicle approaches follow point", 20_000) {
            it.followPoint != null && it.vehicle.position != null && Geo.distanceM(it.vehicle.position, it.followPoint.position) < d0 - 10
        }

        // Link loss -> suspended.
        stopSim()
        await("FOLLOW_SUSPENDED after link loss", 10_000) { it.followState == FollowState.FOLLOW_SUSPENDED }

        // Link recovers -> must stay suspended (no automatic resume).
        startSim()
        await("link recovered", 20_000) { it.health == LinkHealth.CONNECTED && it.target.isUsable }
        delay(3000)
        assertEquals(FollowState.FOLLOW_SUSPENDED, core.snapshot.value.followState)

        core.stopFollow("test complete")
        await("FOLLOW_STOPPED") { it.followState == FollowState.FOLLOW_STOPPED }
        assertTrue(log.entries.value.any { it.message.contains("FOLLOW_ACTIVE -> FOLLOW_SUSPENDED") })
    }
}

/** Minimal in-memory SharedPreferences for JVM tests. */
class MemoryPrefs : SharedPreferences {
    private val map = HashMap<String, Any?>()
    override fun getAll(): MutableMap<String, *> = HashMap(map)
    override fun getString(key: String, defValue: String?) = map[key] as? String ?: defValue
    @Suppress("UNCHECKED_CAST")
    override fun getStringSet(key: String, defValues: MutableSet<String>?) = map[key] as? MutableSet<String> ?: defValues
    override fun getInt(key: String, defValue: Int) = map[key] as? Int ?: defValue
    override fun getLong(key: String, defValue: Long) = map[key] as? Long ?: defValue
    override fun getFloat(key: String, defValue: Float) = map[key] as? Float ?: defValue
    override fun getBoolean(key: String, defValue: Boolean) = map[key] as? Boolean ?: defValue
    override fun contains(key: String) = map.containsKey(key)
    override fun registerOnSharedPreferenceChangeListener(l: SharedPreferences.OnSharedPreferenceChangeListener?) = Unit
    override fun unregisterOnSharedPreferenceChangeListener(l: SharedPreferences.OnSharedPreferenceChangeListener?) = Unit
    override fun edit(): SharedPreferences.Editor = object : SharedPreferences.Editor {
        private val pending = HashMap<String, Any?>()
        private var clear = false
        override fun putString(k: String, v: String?) = apply { pending[k] = v }
        override fun putStringSet(k: String, v: MutableSet<String>?) = apply { pending[k] = v }
        override fun putInt(k: String, v: Int) = apply { pending[k] = v }
        override fun putLong(k: String, v: Long) = apply { pending[k] = v }
        override fun putFloat(k: String, v: Float) = apply { pending[k] = v }
        override fun putBoolean(k: String, v: Boolean) = apply { pending[k] = v }
        override fun remove(k: String) = apply { pending[k] = null }
        override fun clear() = apply { clear = true }
        override fun commit(): Boolean { apply(); return true }
        override fun apply() {
            if (clear) map.clear()
            pending.forEach { (k, v) -> if (v == null) map.remove(k) else map[k] = v }
        }
    }
}
