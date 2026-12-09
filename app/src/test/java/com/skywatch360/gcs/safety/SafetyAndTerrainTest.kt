package com.skywatch360.gcs.safety

import com.skywatch360.gcs.core.Geo
import com.skywatch360.gcs.core.LatLon
import com.skywatch360.gcs.guidance.FollowPointCalculator
import com.skywatch360.gcs.mavlink.CopterMode
import com.skywatch360.gcs.missions.IssueSeverity
import com.skywatch360.gcs.missions.MissionItem
import com.skywatch360.gcs.missions.MissionValidator
import com.skywatch360.gcs.mavlink.MavCmd
import com.skywatch360.gcs.mavlink.MavFrameType
import com.skywatch360.gcs.settings.FollowConfig
import com.skywatch360.gcs.settings.SafetyConfig
import com.skywatch360.gcs.terrain.GoogleElevationProvider
import com.skywatch360.gcs.terrain.TERRAIN_LIMITATION
import com.skywatch360.gcs.terrain.TerrainAssessment
import com.skywatch360.gcs.terrain.TerrainAssessor
import com.skywatch360.gcs.terrain.TerrainSample
import com.skywatch360.gcs.terrain.TerrainStatus
import com.skywatch360.gcs.tracking.TargetFix
import com.skywatch360.gcs.tracking.TargetSourceType
import com.skywatch360.gcs.tracking.TargetState
import com.skywatch360.gcs.tracking.TargetValidity
import com.skywatch360.gcs.vehicle.LinkHealth
import com.skywatch360.gcs.vehicle.VehicleState
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class SafetyEvaluatorTest {
    private val home = LatLon(47.3977, 8.5456)
    private val target = Geo.destination(home, 45.0, 100.0)
    private val now = 100_000L

    private fun inputs(
        vehicle: VehicleState = goodVehicle(),
        link: LinkHealth = LinkHealth.CONNECTED,
        targetValid: Boolean = true,
        terrain: TerrainStatus = TerrainStatus.VALID,
        safety: SafetyConfig = SafetyConfig(),
        follow: FollowConfig = FollowConfig(),
        tgt: LatLon = target,
    ): SafetyInputs {
        val fix = TargetFix(tgt, null, now - 100, TargetSourceType.CAMERA_FOV_STATUS, 1, 100)
        val ts = TargetState(lastValid = fix, validity = if (targetValid) TargetValidity.VALID else TargetValidity.STALE)
        return SafetyInputs(
            now, vehicle, link, ts, true, FollowPointCalculator.compute(tgt, vehicle.position, follow),
            TerrainAssessment(status = terrain, message = "test"), safety, follow,
        )
    }

    private fun goodVehicle() = VehicleState(
        heartbeatCount = 5, armed = true, customMode = CopterMode.GUIDED.number, gpsFix = 3, satellites = 12,
        position = home, home = home, homeAltMslM = 400.0, batteryPercent = 80, ekfFlags = 0x7F, lastEkfMs = now,
    )

    private fun failing(i: SafetyInputs) = SafetyEvaluator.followGates(i).filter { !it.passed && it.critical }.map { it.id }

    @Test fun allGatesPassForHealthyState() {
        assertEquals(emptyList<String>(), failing(inputs()))
    }

    @Test fun eachConditionBlocksFollow() {
        assertEquals(listOf("hb"), failing(inputs(link = LinkHealth.STALE)))
        assertEquals(listOf("target"), failing(inputs(targetValid = false)))
        assertEquals(listOf("mode"), failing(inputs(vehicle = goodVehicle().copy(customMode = CopterMode.LOITER.number))))
        assertEquals(listOf("armed"), failing(inputs(vehicle = goodVehicle().copy(armed = false))))
        assertEquals(listOf("gps"), failing(inputs(vehicle = goodVehicle().copy(satellites = 4))))
        assertEquals(listOf("batt"), failing(inputs(vehicle = goodVehicle().copy(batteryPercent = 10))))
        assertEquals(listOf("ekf"), failing(inputs(vehicle = goodVehicle().copy(ekfFlags = 0x02))))
        assertEquals(listOf("terrain"), failing(inputs(terrain = TerrainStatus.STALE)))
        assertEquals(listOf("alt"), failing(inputs(follow = FollowConfig(altitudeRelM = 500.0))))
    }

    @Test fun geofenceRejectsFollowPointOutsideRadius() {
        val far = Geo.destination(home, 0.0, 900.0)
        assertTrue("fence" in failing(inputs(tgt = far)))
    }

    @Test fun terrainGateNonCriticalWhenNotRequired() {
        assertEquals(emptyList<String>(), failing(inputs(terrain = TerrainStatus.UNAVAILABLE, safety = SafetyConfig(requireTerrain = false))))
    }

    @Test fun missingEkfAndSysStatusFailsNavigation() {
        assertEquals(listOf("ekf"), failing(inputs(vehicle = goodVehicle().copy(ekfFlags = null))))
    }
}

class TerrainAssessorTest {
    private val p = LatLon(47.0, 8.0)
    private fun sample(elev: Double, at: Long) = TerrainSample(p, elev, 30.0, "test", at)

    @Test fun unavailableWithoutProvider() {
        val a = TerrainAssessor.assess(0, null, null, null, null, 30.0, 20.0, 60_000, false, "No key", null)
        assertEquals(TerrainStatus.UNAVAILABLE, a.status)
        assertEquals("No key", a.message)
    }

    @Test fun missingSampleIsUnavailable() {
        assertEquals(TerrainStatus.UNAVAILABLE, TerrainAssessor.assess(0, null, null, 450.0, 400.0, 30.0, 20.0, 60_000, true, "", "timeout").status)
    }

    @Test fun validClearance() {
        val a = TerrainAssessor.assess(1000, sample(400.0, 0), sample(405.0, 0), 430.0, 400.0, 30.0, 20.0, 60_000, true, "", null)
        assertEquals(TerrainStatus.VALID, a.status)
        assertEquals(25.0, a.followPointClearanceM!!, 1e-9)
        assertEquals(30.0, a.aircraftAglM!!, 1e-9)
    }

    @Test fun lowClearanceWarns() {
        assertEquals(TerrainStatus.WARNING, TerrainAssessor.assess(0, null, sample(420.0, 0), null, 400.0, 30.0, 20.0, 60_000, true, "", null).status)
    }

    @Test fun staleSample() {
        assertEquals(TerrainStatus.STALE, TerrainAssessor.assess(120_000, null, sample(400.0, 0), null, 400.0, 30.0, 20.0, 60_000, true, "", null).status)
    }

    @Test fun limitationNeverClaimsObstacleDetection() {
        assertTrue(TERRAIN_LIMITATION.contains("does NOT detect"))
        assertTrue(TerrainAssessment().limitation.contains("obstacles"))
    }

    @Test fun parsesGoogleElevationResponse() {
        val body = """{"results":[{"elevation":1608.6,"location":{"lat":39.7391536,"lng":-104.9847034},"resolution":4.77}],"status":"OK"}"""
        val s = GoogleElevationProvider.parse(body, "g", 5).single()
        assertEquals(1608.6, s.elevationM, 1e-9)
        assertEquals(4.77, s.resolutionM!!, 1e-9)
    }

    @Test(expected = IllegalStateException::class)
    fun googleErrorStatusThrows() {
        GoogleElevationProvider.parse("""{"results":[],"status":"REQUEST_DENIED","error_message":"bad key"}""", "g", 0)
    }
}

class MissionValidatorTest {
    private val home = LatLon(47.3977, 8.5456)
    private fun wp(seq: Int, lat: Double, lon: Double, alt: Double) = MissionItem(seq, MavCmd.NAV_WAYPOINT, MavFrameType.GLOBAL_RELATIVE_ALT_INT, lat, lon, alt)

    @Test fun validMissionHasNoErrors() {
        val items = listOf(wp(0, home.lat, home.lon, 0.0), wp(1, 47.398, 8.546, 30.0), wp(2, 47.3985, 8.5465, 40.0))
        assertFalse(MissionValidator.validate(items, home, 500.0, 120.0).any { it.severity == IssueSeverity.ERROR })
    }

    @Test fun detectsAltitudeFenceCoordinateAndSequenceErrors() {
        val items = listOf(wp(0, home.lat, home.lon, 0.0), wp(1, 47.398, 8.546, 300.0), wp(2, 47.42, 8.546, 30.0), wp(4, 95.0, 8.0, 30.0))
        val errors = MissionValidator.validate(items, home, 500.0, 120.0).filter { it.severity == IssueSeverity.ERROR }
        assertTrue(errors.any { it.seq == 1 && "Altitude" in it.message })
        assertTrue(errors.any { it.seq == 2 && "fence" in it.message })
        assertTrue(errors.any { it.seq == 4 && "Invalid" in it.message })
        assertTrue(errors.any { "Sequence" in it.message })
    }

    @Test fun emptyMissionIsError() {
        assertEquals(IssueSeverity.ERROR, MissionValidator.validate(emptyList(), home, 500.0, 120.0).single().severity)
    }
}
