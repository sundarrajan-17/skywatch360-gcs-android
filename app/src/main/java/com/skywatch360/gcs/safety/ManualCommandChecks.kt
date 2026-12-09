package com.skywatch360.gcs.safety

import com.skywatch360.gcs.core.Geo
import com.skywatch360.gcs.core.LatLon
import com.skywatch360.gcs.mavlink.ExtendedSysState
import com.skywatch360.gcs.settings.SafetyConfig
import com.skywatch360.gcs.vehicle.LinkHealth
import com.skywatch360.gcs.vehicle.VehicleState

/**
 * GCS-side checks for operator flight commands. Each returns a refusal reason, or null if the
 * command may be sent. ArduPilot still performs its own arming/mode/takeoff checks.
 */
object ManualCommandChecks {
    /** Aircraft considered on the ground below this relative altitude. */
    const val GROUND_ALT_M = 1.0
    const val MIN_TAKEOFF_ALT_M = 2.0

    /**
     * Uses the autopilot's own landed state (EXTENDED_SYS_STATE) when it is streamed. Without it a
     * disarmed multicopter is on the ground by definition; only an armed one falls back to the
     * altitude/speed estimate (barometric altitude drifts on the bench, so it is not used disarmed).
     */
    fun onGround(v: VehicleState): Boolean = when {
        v.landedState != null -> v.landedState == ExtendedSysState.LANDED_ON_GROUND
        !v.armed -> true
        else -> (v.altRelM ?: 0.0) < GROUND_ALT_M && (v.groundSpeedMs ?: 0.0) < 1.0
    }

    fun arm(v: VehicleState, link: LinkHealth): String? = when {
        link != LinkHealth.CONNECTED -> "Vehicle link not connected"
        v.armed -> "Already armed"
        else -> null
    }

    fun disarm(v: VehicleState, link: LinkHealth): String? = when {
        link != LinkHealth.CONNECTED -> "Vehicle link not connected"
        !v.armed -> "Already disarmed"
        !onGround(v) -> "Aircraft is airborne — land first (disarming in the air stops the motors)"
        else -> null
    }

    fun takeoff(v: VehicleState, link: LinkHealth, altM: Double, s: SafetyConfig): String? = when {
        link != LinkHealth.CONNECTED -> "Vehicle link not connected"
        !v.armed -> "Arm the aircraft first"
        !onGround(v) -> "Aircraft is already airborne"
        altM.isNaN() || altM < MIN_TAKEOFF_ALT_M || altM > s.maxAltRelM ->
            "Altitude must be %.0f–%.0f m".format(MIN_TAKEOFF_ALT_M, s.maxAltRelM)
        else -> null
    }

    const val MOTOR_TEST_MAX_THROTTLE_PCT = 30.0
    const val MOTOR_TEST_MAX_SECONDS = 5.0
    const val MOTOR_TEST_MAX_MOTORS = 8

    /** HOME → MOTOR TEST: motors A, B, C, D one after another at 12 % throttle. */
    const val MOTOR_TEST_SEQUENCE_MOTORS = 4
    const val MOTOR_TEST_SEQUENCE_THROTTLE_PCT = 12.0
    const val MOTOR_TEST_SEQUENCE_SECONDS = 2.0

    /** [motor] 1-based (ArduPilot test order A=1, B=2 …); [count] > 1 tests that many motors in turn. */
    fun motorTest(v: VehicleState, link: LinkHealth, motor: Int, count: Int, throttlePct: Double, seconds: Double): String? = when {
        link != LinkHealth.CONNECTED -> "Vehicle link not connected"
        v.armed -> "Disarm first — motor test only runs disarmed"
        !onGround(v) -> "Aircraft is not on the ground (autopilot landed state)"
        motor < 1 || count < 1 || motor + count - 1 > MOTOR_TEST_MAX_MOTORS -> "Motor must be 1–$MOTOR_TEST_MAX_MOTORS"
        throttlePct.isNaN() || throttlePct < 1 || throttlePct > MOTOR_TEST_MAX_THROTTLE_PCT -> "Throttle must be 1–%.0f %%".format(MOTOR_TEST_MAX_THROTTLE_PCT)
        seconds.isNaN() || seconds < 0.5 || seconds > MOTOR_TEST_MAX_SECONDS -> "Duration must be 0.5–%.0f s".format(MOTOR_TEST_MAX_SECONDS)
        else -> null
    }

    fun flyTo(v: VehicleState, link: LinkHealth, followEngaged: Boolean, point: LatLon, altM: Double, s: SafetyConfig): String? {
        val home = v.home
        return when {
            link != LinkHealth.CONNECTED -> "Vehicle link not connected"
            followEngaged -> "Target follow is active — STOP FOLLOW first"
            !v.armed || onGround(v) -> "Aircraft must be airborne — ARM and TAKEOFF first"
            !point.isValid -> "Invalid map position"
            altM.isNaN() || altM < s.minAltRelM || altM > s.maxAltRelM -> "Altitude must be %.0f–%.0f m".format(s.minAltRelM, s.maxAltRelM)
            home == null -> "Home position unknown"
            Geo.distanceM(home, point) > s.geofenceRadiusM ->
                "Point is %.0f m from home, outside the %.0f m fence".format(Geo.distanceM(home, point), s.geofenceRadiusM)
            else -> null
        }
    }
}
