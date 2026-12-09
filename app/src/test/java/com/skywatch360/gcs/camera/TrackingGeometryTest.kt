package com.skywatch360.gcs.camera

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class TrackingGeometryTest {
    @Test fun letterboxedSurfaceMapsToImageCoordinates() {
        // 2000×1000 surface showing a 16:9 picture → 1777.8 px wide image centred, bars left/right.
        val vp = VideoViewport(2000f, 1000f, 16f / 9f)
        val (cx, cy) = VideoGeometry.normalize(1000f, 500f, vp)!!
        assertEquals(0.5f, cx, 1e-4f); assertEquals(0.5f, cy, 1e-4f)
        assertNull(VideoGeometry.normalize(50f, 500f, vp)) // on the left bar
        assertEquals(0f, VideoGeometry.normalize(50f, 500f, vp, clamp = true)!!.first, 1e-4f)
        assertEquals(TrackPoint(0, 0), TrackPoint.fromNormalized(cx, cy))
    }

    @Test fun idleStopDoesNotCancelCameraTracking() {
        // A gimbal rate command cancels the Viewpro tracker, so a non-operator stop (focus loss,
        // screen change) must not send one when the gimbal was not being moved.
        val q = CameraCommandQueue(minIntervalMs = 0)
        q.stopMotion(force = false)
        assertNull(q.poll(0))
        q.stopMotion(force = true)
        assertEquals(CameraCommand.StopMotion, q.poll(1))
        assertEquals(CameraCommand.ZoomStop, q.poll(2))
    }

    @Test fun stopAfterMovementIsStillSent() {
        val q = CameraCommandQueue(minIntervalMs = 0)
        q.offer(CameraCommand.Rate(5.0, 0.0))
        assertEquals(CameraCommand.Rate(5.0, 0.0), q.poll(0))
        q.stopMotion(force = false)
        assertEquals(CameraCommand.StopMotion, q.poll(1))
    }
}
