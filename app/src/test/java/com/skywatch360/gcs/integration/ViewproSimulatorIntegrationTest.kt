package com.skywatch360.gcs.integration

import com.skywatch360.gcs.camera.CameraCommand
import com.skywatch360.gcs.camera.CameraController
import com.skywatch360.gcs.camera.CameraLinkState
import com.skywatch360.gcs.camera.TcpCameraClient
import com.skywatch360.gcs.camera.VideoMode
import com.skywatch360.gcs.camera.TrackRequest
import com.skywatch360.gcs.camera.TrackSourceChoice
import com.skywatch360.gcs.camera.TrackingStatus
import com.skywatch360.gcs.camera.ViewproA10TProtocol
import com.skywatch360.gcs.logging.EventLog
import com.skywatch360.gcs.settings.GestureConfig
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeTrue
import org.junit.Before
import org.junit.Test
import java.io.File
import java.util.concurrent.TimeUnit

/**
 * Real TCP path: CameraController (gestures + queue) -> TcpCameraClient -> ViewproA10TProtocol ->
 * Python simulator in viewpro mode, which logs every decoded frame.
 */
class ViewproSimulatorIntegrationTest {
    private val camPort = 5861
    private var sim: Process? = null
    private val simLog = File(System.getProperty("java.io.tmpdir"), "skywatch_viewpro_it.log")
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)

    @Before fun startSim() {
        val dir = File("../simulator").takeIf { it.isDirectory } ?: File("simulator")
        assumeTrue(dir.isDirectory)
        simLog.delete()
        sim = ProcessBuilder(
            System.getenv("SKYWATCH_PYTHON") ?: "python", "-u", "-m", "skywatch_sim", "--headless", "--no-video",
            "--bind", "127.0.0.1", "--fc-port", "14661", "--cam-port", "$camPort", "--cam-protocol", "viewpro",
        ).directory(dir).redirectErrorStream(true).redirectOutput(simLog).start()
        Thread.sleep(800)
        assumeTrue("simulator failed to start", sim!!.isAlive)
    }

    @After fun stop() {
        scope.cancel()
        sim?.let { it.destroy(); it.waitFor(5, TimeUnit.SECONDS) }
    }

    private fun logText() = if (simLog.exists()) simLog.readText() else ""

    private suspend fun awaitLog(fragment: String) = withTimeout(5000) {
        while (fragment !in logText()) delay(50)
    }

    @Test fun gesturesAndButtonsReachSimulatedCameraAsViewproFrames() = runBlocking {
        val log = EventLog()
        val client = TcpCameraClient(ViewproA10TProtocol(), scope, log, { System.nanoTime() / 1_000_000 })
        val ctl = CameraController(scope, log, { System.nanoTime() / 1_000_000 }, GestureConfig(panSensitivity = 0.1, deadbandPx = 10f, maxRateDps = 30.0))
        ctl.attach(client)
        client.connect("127.0.0.1", camPort)
        withTimeout(5000) { while (client.state.value != CameraLinkState.CONNECTED) delay(20) }

        // Drag 310 px right: (310 - 10) * 0.1 = 30 deg/s = full scale 2000 counts
        ctl.pointerDown(0f, 0f)
        ctl.pointerMove(1, 310f, 0f)
        awaitLog("VP RATE yaw=2000 pitch=0")
        ctl.pointerUp(310f, 0f)
        awaitLog("VP RATE yaw=0 pitch=0")

        ctl.wheel(-1f)
        awaitLog("VP C1=0x0278")
        awaitLog("VP C1=0x0040") // wheel pulse ends -> zoom stop

        ctl.submitManual(CameraCommand.SetVideoMode(VideoMode.IR_BLACK))
        awaitLog("VP C1=0x03C2")
        ctl.submitManual(CameraCommand.Recording(true))
        awaitLog("VP C1=0x0510")
        ctl.submitManual(CameraCommand.Osd(false))
        awaitLog("VP OSD OFF")
        ctl.submitManual(CameraCommand.Center)
        awaitLog("VP HOME")
        assertTrue("no bad frames", "bad_" !in logText())
    }

    /**
     * Tracking chain end to end: start (operator reference frame 0x31), camera-reported status via
     * the 0x40 reply, a non-operator stop (focus loss) must NOT cancel tracking, STOP works, an
     * explicit IR source sends E1 start on IR first.
     */
    @Test fun trackingStartStatusStopOverViewproFrames() = runBlocking {
        val log = EventLog()
        val client = TcpCameraClient(ViewproA10TProtocol(), scope, log, { System.nanoTime() / 1_000_000 })
        val ctl = CameraController(scope, log, { System.nanoTime() / 1_000_000 }, GestureConfig())
        ctl.attach(client)
        client.connect("127.0.0.1", camPort)
        withTimeout(5000) { while (client.state.value != CameraLinkState.CONNECTED) delay(20) }
        withTimeout(5000) { while (!client.status.value.reported) delay(20) }
        assertEquals(TrackingStatus.STOPPED, client.status.value.tracking)

        assertTrue(ctl.startTrackingAt(0.5f, 0.5f))
        awaitLog("VP TRACK POINT x=0 y=0")
        withTimeout(5000) { while (client.status.value.tracking != TrackingStatus.TRACKING) delay(20) }
        assertFalse("AUTO source sends only the reference frame", "VP TRACK START" in logText())

        ctl.stopAll("window focus lost") // not an operator stop: gimbal was idle, nothing must be sent
        delay(1000)
        assertEquals(TrackingStatus.TRACKING, client.status.value.tracking)
        assertFalse("cancelled by rate" in logText())

        ctl.stopTracking()
        awaitLog("VP TRACK STOP EO")
        withTimeout(5000) { while (client.status.value.tracking != TrackingStatus.STOPPED) delay(20) }

        ctl.setTrackSource(TrackSourceChoice.IR)
        assertTrue(ctl.startTrackingAt(0.25f, 0.75f))
        awaitLog("VP TRACK START IR")
        awaitLog("VP TRACK POINT x=-480 y=270")
        withTimeout(5000) { while (client.status.value.tracking != TrackingStatus.TRACKING) delay(20) }
        ctl.stopTracking()
        awaitLog("VP TRACK STOP IR")
        withTimeout(5000) { while (client.status.value.tracking != TrackingStatus.STOPPED) delay(20) }
        assertEquals(TrackRequest.STOP_SENT, ctl.ui.value.tracking.request)
        assertTrue("no bad frames", "bad_" !in logText())
    }

    @Test fun trackingRefusedWhenCameraDisconnected() {
        val log = EventLog()
        val client = TcpCameraClient(ViewproA10TProtocol(), scope, log, { System.nanoTime() / 1_000_000 })
        val ctl = CameraController(scope, log, { System.nanoTime() / 1_000_000 }, GestureConfig())
        ctl.attach(client)
        assertFalse(ctl.startTrackingAt(0.5f, 0.5f))
        assertEquals(TrackRequest.SEND_FAILED, ctl.ui.value.tracking.request)
        assertTrue(ctl.ui.value.tracking.hint.contains("not connected"))
    }
}
