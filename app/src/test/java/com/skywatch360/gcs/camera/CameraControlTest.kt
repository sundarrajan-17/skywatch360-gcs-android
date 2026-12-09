package com.skywatch360.gcs.camera

import com.skywatch360.gcs.settings.GestureConfig
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class GestureInterpreterTest {
    private val cfg = GestureConfig(panSensitivity = 0.1, tiltSensitivity = 0.1, maxRateDps = 30.0, deadbandPx = 10f, tapSlopPx = 18f, tapSelectsTarget = true)

    @Test fun dragRightPansRightDragUpTiltsUp() {
        val g = GestureInterpreter(cfg)
        g.onDown(100f, 100f, 0)
        val right = g.onMove(1, 210f, 100f, 50).single() as GestureIntent.Rate
        assertEquals(10.0, right.panDps, 1e-9) // (110 - 10) * 0.1
        assertEquals(0.0, right.tiltDps, 1e-9)
        val up = g.onMove(1, 100f, 0f, 100).single() as GestureIntent.Rate
        assertEquals(0.0, up.panDps, 1e-9)
        assertEquals(9.0, up.tiltDps, 1e-9)
    }

    @Test fun invertTiltFlipsVerticalDirection() {
        val g = GestureInterpreter(cfg.copy(invertTilt = true))
        g.onDown(0f, 0f, 0)
        val r = g.onMove(1, 0f, -100f, 10).single() as GestureIntent.Rate
        assertEquals(-9.0, r.tiltDps, 1e-9)
    }

    @Test fun largeJumpIsClampedToMaxRate() {
        val g = GestureInterpreter(cfg)
        g.onDown(0f, 0f, 0)
        val r = g.onMove(1, 5000f, -5000f, 10).single() as GestureIntent.Rate
        assertEquals(30.0, r.panDps, 1e-9)
        assertEquals(30.0, r.tiltDps, 1e-9)
    }

    @Test fun releaseAfterDragStopsAndIsNotATap() {
        val g = GestureInterpreter(cfg)
        g.onDown(0f, 0f, 0)
        g.onMove(1, 80f, 0f, 50)
        val up = g.onUp(80f, 0f, 100)
        assertEquals(listOf(GestureIntent.StopMotion), up)
    }

    @Test fun smallQuickPressIsATapAndSendsNoMotion() {
        val g = GestureInterpreter(cfg)
        g.onDown(50f, 50f, 0)
        assertTrue(g.onMove(1, 58f, 55f, 40).isEmpty())
        val up = g.onUp(58f, 55f, 120)
        assertEquals(listOf(GestureIntent.Tap(58f, 55f)), up)
    }

    @Test fun tapIgnoredWhenTargetSelectionDisabled() {
        val g = GestureInterpreter(cfg.copy(tapSelectsTarget = false))
        g.onDown(50f, 50f, 0)
        assertTrue(g.onUp(50f, 50f, 50).isEmpty())
    }

    @Test fun movementBeyondSlopButInsideDeadbandIsNotATap() {
        val g = GestureInterpreter(cfg.copy(deadbandPx = 40f))
        g.onDown(0f, 0f, 0)
        assertTrue(g.onMove(1, 25f, 0f, 20).isEmpty())
        assertTrue(g.onUp(0f, 0f, 60).isEmpty())
    }

    @Test fun cancelAlwaysStopsMotionAndZoom() {
        val g = GestureInterpreter(cfg)
        g.onDown(0f, 0f, 0)
        g.onMove(1, 100f, 0f, 10)
        assertEquals(listOf(GestureIntent.StopMotion, GestureIntent.ZoomStop), g.onCancel())
    }

    @Test fun twoFingerVerticalDragZoomsAndStopsPan() {
        val g = GestureInterpreter(cfg)
        g.onDown(0f, 0f, 0)
        g.onMove(1, 100f, 0f, 10) // panning
        val start = g.onMove(2, 100f, 200f, 20)
        assertEquals(listOf(GestureIntent.StopMotion), start)
        assertEquals(listOf(GestureIntent.ZoomStart(ZoomDirection.IN)), g.onMove(2, 100f, 140f, 30))
        assertTrue(g.onMove(2, 100f, 130f, 40).isEmpty())
        assertEquals(listOf(GestureIntent.ZoomStop, GestureIntent.ZoomStart(ZoomDirection.OUT)), g.onMove(2, 100f, 260f, 50))
        assertTrue(g.onMove(1, 300f, 300f, 60).isEmpty()) // lifting one finger never starts a pan
        assertEquals(listOf(GestureIntent.ZoomStop), g.onUp(0f, 0f, 70))
    }

    @Test fun wheelUpZoomsInAndPulseEnds() {
        val g = GestureInterpreter(cfg.copy(wheelPulseMs = 300))
        assertEquals(listOf(GestureIntent.ZoomStart(ZoomDirection.IN)), g.onScroll(-1f, 0))
        assertTrue(g.onScroll(-1f, 100).isEmpty())
        assertTrue(g.onTick(350).isEmpty())
        assertEquals(listOf(GestureIntent.ZoomStop), g.onTick(400))
        assertEquals(listOf(GestureIntent.ZoomStart(ZoomDirection.OUT)), g.onScroll(1f, 500))
    }

    @Test fun invertWheel() {
        val g = GestureInterpreter(cfg.copy(invertWheel = true))
        assertEquals(listOf(GestureIntent.ZoomStart(ZoomDirection.OUT)), g.onScroll(-1f, 0))
    }
}

class CameraCommandQueueTest {
    @Test fun ratesAreCoalescedAndRateLimited() {
        val q = CameraCommandQueue(minIntervalMs = 100, keepaliveMs = 10_000)
        q.offer(CameraCommand.Rate(1.0, 0.0))
        q.offer(CameraCommand.Rate(2.0, 0.0))
        q.offer(CameraCommand.Rate(3.0, 0.0))
        assertEquals(CameraCommand.Rate(3.0, 0.0), q.poll(0))
        q.offer(CameraCommand.Rate(5.0, 0.0))
        assertNull(q.poll(50))
        assertEquals(CameraCommand.Rate(5.0, 0.0), q.poll(100))
    }

    @Test fun identicalRateSuppressedUntilKeepalive() {
        val q = CameraCommandQueue(minIntervalMs = 0, keepaliveMs = 500)
        q.offer(CameraCommand.Rate(4.0, 1.0))
        assertEquals(CameraCommand.Rate(4.0, 1.0), q.poll(0))
        q.offer(CameraCommand.Rate(4.1, 1.0))
        assertNull(q.poll(100))
        assertEquals(CameraCommand.Rate(4.0, 1.0), q.poll(600)) // keepalive repeat
    }

    @Test fun stopBypassesRateLimitAndDropsPendingRate() {
        val q = CameraCommandQueue(minIntervalMs = 100)
        q.offer(CameraCommand.Rate(5.0, 0.0))
        assertEquals(CameraCommand.Rate(5.0, 0.0), q.poll(0))
        q.offer(CameraCommand.Rate(6.0, 0.0))
        q.offer(CameraCommand.StopMotion)
        assertEquals(CameraCommand.StopMotion, q.poll(1))
        assertNull(q.poll(500)) // no stale rate or keepalive after stop
    }

    @Test fun zoomStopCancelsQueuedZoom() {
        val q = CameraCommandQueue(minIntervalMs = 100)
        q.offer(CameraCommand.Rate(1.0, 0.0))
        q.poll(0)
        q.offer(CameraCommand.Zoom(ZoomDirection.IN))
        q.offer(CameraCommand.ZoomStop)
        assertEquals(CameraCommand.ZoomStop, q.poll(10))
        assertNull(q.poll(200)?.takeIf { it is CameraCommand.Zoom })
    }
}

class AuthorityArbiterTest {
    @Test fun manualInputBlocksAutoTrackingDuringHoldoff() {
        val a = AuthorityArbiter(holdoffMs = 3000)
        assertTrue(a.requestAuto(0))
        assertEquals(ControlAuthority.AUTO_TRACK, a.authority)
        a.manual(1000)
        assertEquals(ControlAuthority.MANUAL, a.authority)
        assertFalse(a.requestAuto(2000))
        a.release(2500)
        assertFalse(a.requestAuto(5000))
        assertTrue(a.requestAuto(5600))
    }
}

class SimCamProtocolTest {
    private val p = SimCamProtocol()

    @Test fun encodesCommands() {
        assertEquals("RATE 1.50 -2.00\n", String(p.encode(CameraCommand.Rate(1.5, -2.0))))
        assertEquals("STOP\n", String(p.encode(CameraCommand.StopMotion)))
        assertEquals("ZOOM IN\n", String(p.encode(CameraCommand.Zoom(ZoomDirection.IN))))
        assertEquals("ZOOM STOP\n", String(p.encode(CameraCommand.ZoomStop)))
    }

    @Test fun decodesStatusAcrossChunksAndFlagsMalformed() {
        val a = "STATUS pan=12.5 tilt=-30.0 zo".toByteArray()
        val b = "om=2.0 mode=IR_WHITE\nACK STOP\nGARBAGE\nSTATUS pan=x\n".toByteArray()
        assertTrue(p.decode(a, a.size, 0).isEmpty())
        val ev = p.decode(b, b.size, 10)
        val st = (ev[0] as CameraEvent.Status).status
        assertEquals(12.5, st.panDeg!!, 1e-9)
        assertEquals(VideoMode.IR_WHITE, st.videoMode)
        assertTrue(st.reported)
        assertEquals(CameraEvent.Ack("STOP", true), ev[1])
        assertTrue(ev[2] is CameraEvent.Malformed)
        assertTrue(ev[3] is CameraEvent.Malformed)
    }

    @Test fun encodesExtendedCommands() {
        assertEquals("MODE IR_PSEUDO\n", String(p.encode(CameraCommand.SetVideoMode(VideoMode.IR_PSEUDO))))
        assertEquals("REC START\n", String(p.encode(CameraCommand.Recording(true))))
        assertEquals("DZOOM OUT\n", String(p.encode(CameraCommand.DigitalZoom(ZoomDirection.OUT))))
        assertFalse(CameraCapabilities.NONE.supports(CameraCommand.TakePhoto))
    }
}
