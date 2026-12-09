package com.skywatch360.gcs.guidance

import com.skywatch360.gcs.core.Geo
import com.skywatch360.gcs.core.LatLon
import com.skywatch360.gcs.safety.GateResult
import com.skywatch360.gcs.settings.FollowConfig
import com.skywatch360.gcs.settings.FollowDirection
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Test

class FollowPointCalculatorTest {
    private val target = LatLon(47.398, 8.546)

    @Test fun keepsConfiguredSeparationOnAircraftSide() {
        val aircraft = Geo.destination(target, 90.0, 200.0) // east of target
        val fp = FollowPointCalculator.compute(target, aircraft, FollowConfig(separationM = 30.0))!!
        assertEquals(30.0, Geo.distanceM(target, fp.position), 0.05)
        assertEquals(90.0, fp.bearingFromTargetDeg, 0.1)
        assertEquals(170.0, Geo.distanceM(aircraft, fp.position), 0.2)
    }

    @Test fun fixedBearing() {
        val fp = FollowPointCalculator.compute(target, null, FollowConfig(separationM = 50.0, direction = FollowDirection.FIXED_BEARING, fixedBearingDeg = 225.0))!!
        assertEquals(50.0, Geo.distanceM(target, fp.position), 0.05)
        assertEquals(225.0, Geo.bearingDeg(target, fp.position), 0.1)
    }

    @Test fun aircraftOverTargetFallsBackToFixedBearing() {
        val fp = FollowPointCalculator.compute(target, target, FollowConfig(separationM = 20.0, fixedBearingDeg = 180.0))!!
        assertEquals(180.0, fp.bearingFromTargetDeg, 1e-9)
    }

    @Test fun followPointDiffersFromTarget() {
        val fp = FollowPointCalculator.compute(target, Geo.destination(target, 0.0, 100.0), FollowConfig(separationM = 25.0))!!
        assert(Geo.distanceM(fp.position, target) > 24.0)
    }

    @Test fun invalidTargetGivesNoPoint() {
        assertNull(FollowPointCalculator.compute(LatLon(0.0, 0.0), null, FollowConfig()))
    }
}

class FollowStateMachineTest {
    private val ok = listOf(GateResult("hb", "Heartbeat", true, ""), GateResult("target", "Target", true, ""))
    private val hbLost = listOf(GateResult("hb", "Heartbeat", false, ""), GateResult("target", "Target", true, ""))
    private val nonCriticalFail = ok + GateResult("terrain", "Terrain", false, "", critical = false)

    @Test fun passiveStates() {
        val sm = FollowStateMachine()
        sm.update(ok, cameraConnected = false, targetUsable = true)
        assertEquals(FollowState.CAMERA_DISCONNECTED, sm.state)
        sm.update(ok, cameraConnected = true, targetUsable = false)
        assertEquals(FollowState.WAITING_FOR_COORDINATES, sm.state)
        sm.update(hbLost, cameraConnected = true, targetUsable = true)
        assertEquals(FollowState.TARGET_AVAILABLE, sm.state)
        sm.update(nonCriticalFail, cameraConnected = true, targetUsable = true)
        assertEquals(FollowState.FOLLOW_READY, sm.state)
    }

    @Test fun cannotEnableWithFailingGates() {
        val sm = FollowStateMachine()
        sm.update(hbLost, true, true)
        assertNotNull(sm.requestEnable(hbLost))
        assertEquals(FollowState.TARGET_AVAILABLE, sm.state)
    }

    @Test fun suspendsOnGateFailureAndNeverAutoResumes() {
        val sm = FollowStateMachine()
        sm.update(ok, true, true)
        assertNull(sm.requestEnable(ok))
        assertEquals(FollowState.FOLLOW_ACTIVE, sm.state)
        sm.update(hbLost, true, true)
        assertEquals(FollowState.FOLLOW_SUSPENDED, sm.state)
        // link recovers: must remain suspended
        repeat(10) { sm.update(ok, true, true) }
        assertEquals(FollowState.FOLLOW_SUSPENDED, sm.state)
        // acknowledging goes to READY, still not ACTIVE
        sm.acknowledge(ok, true, true)
        assertEquals(FollowState.FOLLOW_READY, sm.state)
        // explicit operator re-enable is required
        assertNull(sm.requestEnable(ok))
        assertEquals(FollowState.FOLLOW_ACTIVE, sm.state)
    }

    @Test fun stopLatchesAndFaultBlocksEnable() {
        val sm = FollowStateMachine()
        sm.update(ok, true, true)
        sm.requestEnable(ok)
        sm.stop("operator")
        sm.update(ok, true, true)
        assertEquals(FollowState.FOLLOW_STOPPED, sm.state)
        sm.fault("speed limit rejected")
        assertNotNull(sm.requestEnable(ok))
        assertEquals(FollowState.FAULT, sm.state)
    }

    @Test fun targetLossSuspendsActiveFollow() {
        val sm = FollowStateMachine()
        sm.update(ok, true, true)
        sm.requestEnable(ok)
        sm.update(listOf(GateResult("target", "Target", false, "STALE")), true, false)
        assertEquals(FollowState.FOLLOW_SUSPENDED, sm.state)
    }
}
