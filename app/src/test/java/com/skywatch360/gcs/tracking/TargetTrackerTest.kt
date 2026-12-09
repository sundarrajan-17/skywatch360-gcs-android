package com.skywatch360.gcs.tracking

import com.skywatch360.gcs.mavlink.CameraFovStatus
import com.skywatch360.gcs.settings.TargetConfig
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class TargetTrackerTest {
    private fun fov(lat: Int, lon: Int, alt: Int = 488_000) =
        CameraFovStatus(0, 473977420, 85455940, 500_000, lat, lon, alt, floatArrayOf(1f, 0f, 0f, 0f), 60f, 34f)

    private val cfg = TargetConfig(maxAgeMs = 2000, maxJumpSpeedMps = 60.0, jumpConfirmDistanceM = 25.0)

    @Test fun validCoordinatesDecoded() {
        val t = TargetTracker(cfg)
        val s = t.onCameraFov(fov(473980000, 85460000), 1, 100, 1000)
        assertEquals(TargetValidity.VALID, s.validity)
        assertEquals(47.398, s.lastValid!!.position.lat, 1e-9)
        assertEquals(8.546, s.lastValid!!.position.lon, 1e-9)
        assertEquals(488.0, s.lastValid!!.altMslM!!, 1e-9)
        assertEquals(TargetSourceType.CAMERA_FOV_STATUS, s.lastValid!!.source)
    }

    @Test fun int32MaxSentinelRejectedAndLastValidKept() {
        val t = TargetTracker(cfg)
        t.onCameraFov(fov(473980000, 85460000), 1, 100, 1000)
        val s = t.onCameraFov(fov(Int.MAX_VALUE, Int.MAX_VALUE), 1, 100, 1100)
        assertEquals(TargetValidity.NO_GROUND_INTERSECTION, s.validity)
        assertFalse(s.isUsable)
        assertEquals(47.398, s.lastValid!!.position.lat, 1e-9)
    }

    @Test fun outOfRangeAndNullIslandRejected() {
        val t = TargetTracker(cfg)
        assertEquals(TargetValidity.INVALID_RANGE, t.onCameraFov(fov(950_000_000, 0), 1, 100, 0).validity)
        assertEquals(TargetValidity.INVALID_RANGE, t.onCameraFov(fov(0, 0), 1, 100, 0).validity)
        assertNull(t.state.lastValid)
    }

    @Test fun staleAfterMaxAge() {
        val t = TargetTracker(cfg)
        t.onCameraFov(fov(473980000, 85460000), 1, 100, 1000)
        assertEquals(TargetValidity.VALID, t.tick(2900).validity)
        assertEquals(TargetValidity.STALE, t.tick(3100).validity)
    }

    @Test fun jumpHeldUntilConfirmed() {
        val t = TargetTracker(cfg)
        t.onCameraFov(fov(473980000, 85460000), 1, 100, 1000)
        // ~1.1 km in 0.2 s
        val j = t.onCameraFov(fov(474080000, 85460000), 1, 100, 1200)
        assertEquals(TargetValidity.JUMP_PENDING, j.validity)
        assertEquals(47.398, j.lastValid!!.position.lat, 1e-9)
        val c = t.onCameraFov(fov(474080100, 85460000), 1, 100, 1400)
        assertEquals(TargetValidity.VALID, c.validity)
        assertEquals(47.40801, c.lastValid!!.position.lat, 1e-6)
    }

    @Test fun historyBounded() {
        val t = TargetTracker(cfg, historySize = 5)
        repeat(10) { t.onCameraFov(fov(473980000 + it * 10, 85460000), 1, 100, 1000L + it * 100) }
        assertEquals(5, t.state.history.size)
        assertTrue(t.state.updates == 10L)
    }
}
