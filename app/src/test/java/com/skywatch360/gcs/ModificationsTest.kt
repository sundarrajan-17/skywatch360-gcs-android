package com.skywatch360.gcs

import com.skywatch360.gcs.camera.GimbalStatus
import com.skywatch360.gcs.camera.StopTrackState
import com.skywatch360.gcs.camera.TrackRequest
import com.skywatch360.gcs.camera.TrackingStatus
import com.skywatch360.gcs.camera.TrackingUi
import com.skywatch360.gcs.camera.stopTrackOutcome
import com.skywatch360.gcs.mavlink.CopterMode
import com.skywatch360.gcs.mavlink.Heartbeat
import com.skywatch360.gcs.mavlink.MavAutopilot
import com.skywatch360.gcs.mavlink.MavType
import com.skywatch360.gcs.settings.AppSettings
import com.skywatch360.gcs.settings.EndpointProfile
import com.skywatch360.gcs.ui.map.HUD_UNAVAILABLE
import com.skywatch360.gcs.ui.map.hudValues
import com.skywatch360.gcs.vehicle.LinkHealth
import com.skywatch360.gcs.vehicle.VehicleFilter
import com.skywatch360.gcs.vehicle.VehicleSelector
import com.skywatch360.gcs.vehicle.VehicleState
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** Unit tests for the five modifications (vehicle auto-detect, TRACK STOP, camera indicator, HUD, UDP-port profile). */
class ModificationsTest {
    private val copter = Heartbeat(CopterMode.LOITER.number, 2, MavAutopilot.ARDUPILOTMEGA, 0x81, 4)
    private val gcsHb = Heartbeat(0, MavType.GCS, MavAutopilot.INVALID, 0, 4)
    private val camHb = Heartbeat(0, MavType.CAMERA, MavAutopilot.INVALID, 0, 4)

    // ---------------------------------------------------------------- Change 4: SYSID/COMPID detection
    @Test fun selectorDetectsSysidCompidFromFirstVehicleHeartbeat() {
        val sel = VehicleSelector(10_000)
        assertNull(sel.selected)
        assertEquals(VehicleSelector.Event.Selected(VehicleFilter(42, 1)), sel.onHeartbeat(42, 1, copter, 1000))
        assertEquals(VehicleFilter(42, 1), sel.selected)
    }

    @Test fun selectorNeverSelectsFromGcsCameraOrInvalidHeartbeats() {
        val sel = VehicleSelector(10_000)
        assertNull(sel.onHeartbeat(255, 190, gcsHb, 1000))
        assertNull(sel.onHeartbeat(1, 100, camHb, 1000))
        assertNull(sel.onHeartbeat(1, 1, Heartbeat(0, 2, MavAutopilot.INVALID, 0, 4), 1000))
        assertNull(sel.onHeartbeat(1, 154, Heartbeat(0, 26, MavAutopilot.ARDUPILOTMEGA, 0, 4), 1000)) // gimbal
        assertNull(sel.selected)
    }

    @Test fun selectorKeepsLockWhileVehicleAliveAndIgnoresSecondVehicle() {
        val sel = VehicleSelector(10_000)
        sel.onHeartbeat(1, 1, copter, 1000)
        val ev = sel.onHeartbeat(7, 1, copter, 1500)
        assertTrue(ev is VehicleSelector.Event.IgnoredOther)
        assertNull("second vehicle reported once only", sel.onHeartbeat(7, 1, copter, 2500))
        for (t in 2000L..30_000L step 1000) sel.onHeartbeat(1, 1, copter, t)
        sel.onHeartbeat(7, 1, copter, 30_500)
        assertEquals(VehicleFilter(1, 1), sel.selected)
    }

    @Test fun selectorSwitchesOnlyAfterSelectedVehicleTimesOut() {
        val sel = VehicleSelector(10_000)
        sel.onHeartbeat(1, 1, copter, 1000)
        assertTrue(sel.onHeartbeat(2, 1, copter, 10_999) is VehicleSelector.Event.IgnoredOther)
        val ev = sel.onHeartbeat(2, 1, copter, 11_001)
        assertTrue(ev is VehicleSelector.Event.Switched)
        assertEquals(VehicleFilter(2, 1), sel.selected)
        // Same vehicle returning after a gap keeps its selection without an event.
        assertNull(sel.onHeartbeat(2, 1, copter, 60_000))
        sel.reset()
        assertNull(sel.selected)
    }

    @Test fun profileHasOnlyUdpPortAndHardwareAlwaysListens() {
        val hw = AppSettings().copy(profile = EndpointProfile.HARDWARE).withMavUdpPort(14560)
        assertEquals(14560, hw.mavUdpPort)
        val ep = hw.mavlinkEndpoint()
        assertEquals(14560, ep.localPort)
        assertEquals("", ep.remoteHost)
        assertTrue(ep.acceptAnyPeer)
        // A host left over in old preferences is ignored in HARDWARE.
        val legacy = hw.copy(hardware = hw.hardware.copy(mavRemoteHost = "10.1.1.1"))
        assertEquals("", legacy.mavlinkEndpoint().remoteHost)
        val sim = AppSettings().copy(profile = EndpointProfile.SIMULATION).withMavUdpPort(14570)
        assertEquals(14570, sim.mavlinkEndpoint().remotePort)
    }

    // ---------------------------------------------------------------- Change 2: TRACK STOP
    private val stopSent = TrackingUi(request = TrackRequest.STOP_SENT, requestMs = 10_000, stopping = true)

    @Test fun trackStopConfirmedOnlyByFreshCameraStatus() {
        val stale = GimbalStatus(reported = true, updatedMs = 9_000, tracking = TrackingStatus.STOPPED)
        assertEquals(StopTrackState.PENDING, stopTrackOutcome(stopSent, stale, true, 10_500).first)
        val fresh = GimbalStatus(reported = true, updatedMs = 10_200, tracking = TrackingStatus.STOPPED)
        assertEquals(StopTrackState.CONFIRMED, stopTrackOutcome(stopSent, fresh, true, 10_300).first)
    }

    @Test fun trackStopTimeoutNotConfirmedOrNoFeedback() {
        val still = GimbalStatus(reported = true, updatedMs = 12_000, tracking = TrackingStatus.TRACKING)
        assertEquals(StopTrackState.PENDING, stopTrackOutcome(stopSent, still, true, 12_000).first)
        assertEquals(StopTrackState.NOT_CONFIRMED, stopTrackOutcome(stopSent, still, true, 13_500).first)
        assertEquals(StopTrackState.NO_FEEDBACK, stopTrackOutcome(stopSent, GimbalStatus(), true, 13_500).first)
    }

    @Test fun trackStopFailureAndBusyGuard() {
        val failed = stopSent.copy(request = TrackRequest.SEND_FAILED)
        assertEquals(StopTrackState.FAILED, stopTrackOutcome(failed, GimbalStatus(), true, 10_100).first)
        val queuedDown = stopSent.copy(request = TrackRequest.QUEUED)
        assertEquals(StopTrackState.FAILED, stopTrackOutcome(queuedDown, GimbalStatus(), false, 10_100).first)
        assertEquals(StopTrackState.FAILED, stopTrackOutcome(stopSent, GimbalStatus(), false, 10_500).first)
        assertTrue(stopTrackOutcome(stopSent.copy(request = TrackRequest.QUEUED), GimbalStatus(), true, 10_100).first.busy)
        assertTrue(stopTrackOutcome(stopSent, GimbalStatus(), true, 10_100).first.busy)
        assertEquals(StopTrackState.IDLE, stopTrackOutcome(TrackingUi(), GimbalStatus(), true, 0).first)
    }

    // ---------------------------------------------------------------- Change 2: camera indicator
    @Test fun camConnectedOnlyWhenStreamDelivers() {
        assertFalse(cameraStreamIndicator(VideoStatus(VideoState.CONNECTING, sinceMs = 0), 100).second)
        assertFalse(cameraStreamIndicator(VideoStatus(VideoState.IDLE), 100).second)
        assertFalse(cameraStreamIndicator(VideoStatus(VideoState.ERROR), 100).second)
        assertTrue(cameraStreamIndicator(VideoStatus(VideoState.PLAYING), 100).second)
        assertEquals("CAM CONNECTED", cameraStreamIndicator(VideoStatus(VideoState.PLAYING), 100).first)
        assertTrue(cameraStreamIndicator(VideoStatus(VideoState.BUFFERING, sinceMs = 1000), 2000).second)
        assertFalse(cameraStreamIndicator(VideoStatus(VideoState.BUFFERING, sinceMs = 1000), 4500).second)
        assertEquals("CAM DISCONNECTED", cameraStreamIndicator(VideoStatus(VideoState.BUFFERING, sinceMs = 1000), 4500).first)
        assertFalse(cameraStreamIndicator(VideoStatus(VideoState.TEST_PATTERN, simulated = true), 100).second)
    }

    // ---------------------------------------------------------------- Change 5: HUD
    private val flying = VehicleState(
        sysId = 1, compId = 1, heartbeatCount = 5, customMode = CopterMode.GUIDED.number,
        rollDeg = 4.6, pitchDeg = -2.2, headingDeg = 359.6, altRelM = 25.04, groundSpeedMs = 6.25, climbMs = 0.5, gpsFix = 3, satellites = 14,
    )

    @Test fun hudShowsLiveTelemetry() {
        val h = hudValues(GcsSnapshot(health = LinkHealth.CONNECTED, vehicle = flying))
        assertTrue(h.available)
        assertEquals("GUIDED", h.mode)
        assertEquals("5°", h.roll)
        assertEquals("-2°", h.pitch)
        assertEquals("000°", h.heading)
        assertEquals("25.0 m", h.altRel)
        assertEquals("6.3 m/s", h.groundSpeed)
        assertEquals("+0.5 m/s", h.climb)
        assertEquals("3D · 14 sats", h.gps)
    }

    @Test fun hudShowsUnavailableInsteadOfStaleValues() {
        for (health in listOf(LinkHealth.NO_LINK, LinkHealth.STALE, LinkHealth.PACKETS_NO_HEARTBEAT)) {
            val h = hudValues(GcsSnapshot(health = health, vehicle = flying))
            assertFalse(h.available)
            listOf(h.mode, h.roll, h.pitch, h.heading, h.altRel, h.groundSpeed, h.climb, h.gps).forEach { assertEquals(HUD_UNAVAILABLE, it) }
            assertNull(h.rollDeg)
        }
        // Connected but a message not yet received: that value only is unavailable.
        val h = hudValues(GcsSnapshot(health = LinkHealth.CONNECTED, vehicle = flying.copy(rollDeg = null, gpsFix = null)))
        assertEquals(HUD_UNAVAILABLE, h.roll)
        assertEquals(HUD_UNAVAILABLE, h.gps)
        assertEquals("25.0 m", h.altRel)
    }
}
