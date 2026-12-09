package com.skywatch360.gcs.safety

import com.skywatch360.gcs.core.Geo
import com.skywatch360.gcs.core.LatLon
import com.skywatch360.gcs.mavlink.MavCmd
import com.skywatch360.gcs.mavlink.MavFrameType
import com.skywatch360.gcs.missions.IssueSeverity
import com.skywatch360.gcs.missions.MissionPlanBuilder
import com.skywatch360.gcs.missions.MissionValidator
import com.skywatch360.gcs.settings.MissionPlanConfig
import com.skywatch360.gcs.settings.SafetyConfig
import com.skywatch360.gcs.vehicle.LinkHealth
import com.skywatch360.gcs.vehicle.VehicleState
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class ManualCommandChecksTest {
    private val home = LatLon(47.3977, 8.5456)
    private val s = SafetyConfig(minAltRelM = 10.0, maxAltRelM = 120.0, geofenceRadiusM = 500.0)
    private val ground = VehicleState(heartbeatCount = 1, armed = false, altRelM = 0.2, groundSpeedMs = 0.0, home = home, position = home)
    private val flying = ground.copy(armed = true, altRelM = 30.0, groundSpeedMs = 2.0)
    private val ok = LinkHealth.CONNECTED

    @Test fun arm() {
        assertNull(ManualCommandChecks.arm(ground, ok))
        assertNotNull(ManualCommandChecks.arm(ground, LinkHealth.STALE))
        assertNotNull(ManualCommandChecks.arm(flying, ok))
    }

    @Test fun disarmOnlyOnGround() {
        assertNull(ManualCommandChecks.disarm(ground.copy(armed = true), ok))
        assertTrue(ManualCommandChecks.disarm(flying, ok)!!.contains("airborne"))
    }

    @Test fun takeoffNeedsArmedOnGroundAndAltitudeInRange() {
        val armed = ground.copy(armed = true)
        assertNull(ManualCommandChecks.takeoff(armed, ok, 20.0, s))
        assertNotNull(ManualCommandChecks.takeoff(ground, ok, 20.0, s)) // disarmed
        assertNotNull(ManualCommandChecks.takeoff(flying, ok, 20.0, s)) // already airborne
        assertNotNull(ManualCommandChecks.takeoff(armed, ok, 1.0, s))
        assertNotNull(ManualCommandChecks.takeoff(armed, ok, 200.0, s))
        assertNotNull(ManualCommandChecks.takeoff(armed, LinkHealth.NO_LINK, 20.0, s))
    }

    @Test fun flyToChecks() {
        val near = Geo.destination(home, 0.0, 100.0)
        assertNull(ManualCommandChecks.flyTo(flying, ok, false, near, 30.0, s))
        assertTrue(ManualCommandChecks.flyTo(ground.copy(armed = true), ok, false, near, 30.0, s)!!.contains("airborne"))
        assertTrue(ManualCommandChecks.flyTo(flying, ok, true, near, 30.0, s)!!.contains("STOP FOLLOW"))
        assertTrue(ManualCommandChecks.flyTo(flying, ok, false, Geo.destination(home, 0.0, 800.0), 30.0, s)!!.contains("fence"))
        assertNotNull(ManualCommandChecks.flyTo(flying, ok, false, near, 5.0, s))
        assertNotNull(ManualCommandChecks.flyTo(flying, ok, false, near, 150.0, s))
        assertNotNull(ManualCommandChecks.flyTo(flying.copy(home = null), ok, false, near, 30.0, s))
        assertNotNull(ManualCommandChecks.flyTo(flying, LinkHealth.STALE, false, near, 30.0, s))
    }

    @Test fun flyToAcceptsPointsAnywhereInsideFence() {
        listOf(0.0, 10.0, 250.0, 499.0).forEach { d ->
            assertNull("$d m", ManualCommandChecks.flyTo(flying, ok, false, Geo.destination(home, 135.0, d), 30.0, s))
        }
    }

    @Test fun motorTestOnlyDisarmedOnGroundWithinLimits() {
        assertNull(ManualCommandChecks.motorTest(ground, ok, 1, 1, 5.0, 2.0))
        assertNull(ManualCommandChecks.motorTest(ground, ok, 1, 8, 30.0, 5.0)) // all motors of an octo, in turn
        assertTrue(ManualCommandChecks.motorTest(ground.copy(armed = true), ok, 1, 1, 5.0, 2.0)!!.contains("Disarm"))
        assertNotNull(ManualCommandChecks.motorTest(ground, LinkHealth.STALE, 1, 1, 5.0, 2.0))
        assertNotNull(ManualCommandChecks.motorTest(ground, ok, 0, 1, 5.0, 2.0))
        assertNotNull(ManualCommandChecks.motorTest(ground, ok, 5, 6, 5.0, 2.0)) // beyond motor 8
        assertNotNull(ManualCommandChecks.motorTest(ground, ok, 1, 1, 31.0, 2.0))
        assertNotNull(ManualCommandChecks.motorTest(ground, ok, 1, 1, 5.0, 6.0))
        assertNotNull(ManualCommandChecks.motorTest(ground, ok, 1, 1, 5.0, 0.1))
    }

    /** Bench test: baro drift / GPS speed noise must not block MOTOR TEST while disarmed. */
    @Test fun motorTestOnBenchWithSensorNoise() {
        val bench = ground.copy(altRelM = 3.4, groundSpeedMs = 1.6)
        assertTrue(ManualCommandChecks.onGround(bench))
        assertNull(ManualCommandChecks.motorTest(bench, ok, 1, 4, 12.0, 2.0))
        // The autopilot's own landed state wins when it is reported.
        assertNull(ManualCommandChecks.motorTest(bench.copy(landedState = 1), ok, 1, 4, 12.0, 2.0))
        assertTrue(ManualCommandChecks.motorTest(bench.copy(landedState = 2), ok, 1, 4, 12.0, 2.0)!!.contains("ground"))
        assertNotNull(ManualCommandChecks.motorTest(bench, LinkHealth.NO_LINK, 1, 4, 12.0, 2.0))
        assertEquals(4, ManualCommandChecks.MOTOR_TEST_SEQUENCE_MOTORS)
        assertEquals(12.0, ManualCommandChecks.MOTOR_TEST_SEQUENCE_THROTTLE_PCT, 0.0)
    }
}

class MissionPlanBuilderTest {
    private val home = LatLon(47.3977, 8.5456)
    private val wps = listOf(Geo.destination(home, 0.0, 100.0), Geo.destination(home, 90.0, 150.0), Geo.destination(home, 180.0, 80.0))

    @Test fun buildsHomeTakeoffWaypointsRtl() {
        val items = MissionPlanBuilder.build(home, 488.0, wps, MissionPlanConfig(takeoffAltM = 15.0, waypointAltM = 35.0, endWithRtl = true))
        assertEquals(listOf(MavCmd.NAV_WAYPOINT, MavCmd.NAV_TAKEOFF, MavCmd.NAV_WAYPOINT, MavCmd.NAV_WAYPOINT, MavCmd.NAV_WAYPOINT, MavCmd.NAV_RETURN_TO_LAUNCH), items.map { it.command })
        assertEquals((0 until 6).toList(), items.map { it.seq })
        assertEquals(488.0, items[0].alt, 0.0)
        assertEquals(15.0, items[1].alt, 0.0)
        assertTrue(items.subList(2, 5).all { it.alt == 35.0 && it.frame == MavFrameType.GLOBAL_RELATIVE_ALT })
        assertEquals(wps[1].lat, items[3].lat, 0.0)
        assertFalse(MissionValidator.validate(items, home, 500.0, 120.0).any { it.severity == IssueSeverity.ERROR })
    }

    @Test fun noRtlOptionAndEmptyPlan() {
        val items = MissionPlanBuilder.build(home, 488.0, wps, MissionPlanConfig(endWithRtl = false))
        assertEquals(MavCmd.NAV_WAYPOINT, items.last().command)
        assertTrue(MissionPlanBuilder.build(home, 488.0, emptyList(), MissionPlanConfig()).isEmpty())
    }

    @Test fun configuredAltitudeAboveLimitIsAnError() {
        val items = MissionPlanBuilder.build(home, 488.0, wps, MissionPlanConfig(waypointAltM = 200.0))
        assertTrue(MissionValidator.validate(items, home, 500.0, 120.0).any { it.severity == IssueSeverity.ERROR && "Altitude" in it.message })
    }
}
