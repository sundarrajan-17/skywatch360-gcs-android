package com.skywatch360.gcs.safety

import com.skywatch360.gcs.core.Geo
import com.skywatch360.gcs.guidance.FollowPoint
import com.skywatch360.gcs.mavlink.CopterMode
import com.skywatch360.gcs.mavlink.EkfFlags
import com.skywatch360.gcs.mavlink.SysStatusSensor
import com.skywatch360.gcs.settings.FollowConfig
import com.skywatch360.gcs.settings.SafetyConfig
import com.skywatch360.gcs.terrain.TerrainAssessment
import com.skywatch360.gcs.terrain.TerrainStatus
import com.skywatch360.gcs.tracking.TargetState
import com.skywatch360.gcs.vehicle.LinkHealth
import com.skywatch360.gcs.vehicle.VehicleState

data class GateResult(val id: String, val label: String, val passed: Boolean, val detail: String, val critical: Boolean = true)

data class SafetyInputs(
    val nowMs: Long,
    val vehicle: VehicleState,
    val link: LinkHealth,
    val target: TargetState,
    val cameraConnected: Boolean,
    val followPoint: FollowPoint?,
    val terrain: TerrainAssessment,
    val safety: SafetyConfig,
    val follow: FollowConfig,
)

/**
 * GCS-side gates for follow guidance. These supplement — never replace — ArduPilot's onboard
 * failsafes, fence and arming checks.
 */
object SafetyEvaluator {
    fun followGates(i: SafetyInputs): List<GateResult> {
        val v = i.vehicle
        val s = i.safety
        val gates = mutableListOf<GateResult>()
        gates += GateResult("hb", "Vehicle heartbeat", i.link == LinkHealth.CONNECTED, i.link.label)

        val ekfFresh = v.ekfFlags != null && i.nowMs - v.lastEkfMs < 5000
        val navOk = when {
            ekfFresh -> EkfFlags.navigationUsable(v.ekfFlags!!)
            v.sensorsHealth != null && v.sensorsPresent != null ->
                v.sensorsPresent and SysStatusSensor.AHRS != 0L && v.sensorsHealth and SysStatusSensor.AHRS != 0L
            else -> false
        }
        gates += GateResult(
            "ekf", "EKF / navigation", navOk,
            if (ekfFresh) "EKF flags 0x%04x".format(v.ekfFlags) else if (v.sensorsHealth != null) "SYS_STATUS AHRS bit (no EKF report)" else "no navigation status",
        )
        val fix = v.gpsFix ?: 0
        val sats = v.satellites ?: 0
        gates += GateResult("gps", "GPS", fix >= s.minGpsFix && sats >= s.minSatellites, "fix=$fix sats=$sats (need ${s.minGpsFix}/${s.minSatellites})")
        gates += GateResult("pos", "Aircraft position", v.position != null, if (v.position != null) "valid" else "unknown")
        gates += GateResult("mode", "Flight mode GUIDED", v.mode == CopterMode.GUIDED, CopterMode.label(v.customMode))
        gates += GateResult("armed", "Armed", v.armed, if (v.armed) "armed" else "disarmed")
        val batt = v.batteryPercent
        gates += GateResult("batt", "Battery", batt != null && batt >= s.minBatteryPercent, batt?.let { "$it% (min ${s.minBatteryPercent}%)" } ?: "unknown")

        val age = i.target.ageMs(i.nowMs)
        gates += GateResult("target", "Target coordinates fresh", i.target.isUsable, i.target.validity.label + (age?.let { " · ${it} ms" } ?: ""))
        if (s.requireCamera) gates += GateResult("camera", "Camera link", i.cameraConnected, if (i.cameraConnected) "connected" else "not connected")

        val fp = i.followPoint
        gates += GateResult("fp", "Follow point computed", fp != null, fp?.let { "%.0f m @ %.0f°".format(it.separationM, it.bearingFromTargetDeg) } ?: "none")
        val home = v.home
        if (fp != null && home != null) {
            val d = Geo.distanceM(home, fp.position)
            gates += GateResult("fence", "Inside GCS geofence", d <= s.geofenceRadiusM, "%.0f m from home (max %.0f m)".format(d, s.geofenceRadiusM))
        } else {
            gates += GateResult("fence", "Inside GCS geofence", false, if (home == null) "home unknown" else "no follow point")
        }
        gates += GateResult(
            "alt", "Altitude limits", i.follow.altitudeRelM in s.minAltRelM..s.maxAltRelM,
            "%.0f m (allowed %.0f–%.0f m)".format(i.follow.altitudeRelM, s.minAltRelM, s.maxAltRelM),
        )
        gates += GateResult("speed", "Speed limit", i.follow.maxSpeedMs in 0.5..15.0, "%.1f m/s".format(i.follow.maxSpeedMs))
        gates += GateResult(
            "terrain", "Terrain assessment", i.terrain.status == TerrainStatus.VALID,
            i.terrain.status.name + " · " + i.terrain.message, critical = s.requireTerrain,
        )
        return gates
    }

    /** Preflight readiness summary (informational; ArduPilot performs the authoritative arming checks). */
    fun preflight(i: SafetyInputs, videoOk: Boolean, isSimulation: Boolean): List<GateResult> {
        val follow = followGates(i).filter { it.id in setOf("hb", "ekf", "gps", "pos", "batt", "camera") }
        return follow + listOf(
            GateResult("home", "Home position set", i.vehicle.home != null, i.vehicle.home?.let { "%.6f, %.6f".format(it.lat, it.lon) } ?: "not received", critical = true),
            GateResult("video", "Video stream", videoOk, if (videoOk) "playing" else "no video", critical = false),
            GateResult("terrain", "Terrain data", i.terrain.status != TerrainStatus.UNAVAILABLE, i.terrain.status.name, critical = false),
            GateResult("profile", "Endpoint profile", !isSimulation, if (isSimulation) "SIMULATION – not for flight" else "HARDWARE", critical = false),
        )
    }
}
