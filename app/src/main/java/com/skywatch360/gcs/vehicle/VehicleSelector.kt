package com.skywatch360.gcs.vehicle

import com.skywatch360.gcs.mavlink.Heartbeat
import com.skywatch360.gcs.mavlink.MavAutopilot

/**
 * Detects the vehicle's MAVLink system and component ID from its HEARTBEAT (no manual entry).
 *
 * Strategy:
 *  - Only a valid vehicle heartbeat counts: autopilot != INVALID and a vehicle MAV_TYPE (not GCS,
 *    camera, gimbal, onboard controller, ADS-B, …). Other packets never select a vehicle.
 *  - The first such heartbeat selects the vehicle (source sysid/compid of the frame).
 *  - While the selected vehicle keeps sending heartbeats, heartbeats from any other vehicle are
 *    ignored (reported once per source), so a second MAVLink system on the network is never
 *    adopted by accident.
 *  - Only after the selected vehicle has been silent for longer than [switchAfterMs] may another
 *    vehicle be selected (e.g. a different aircraft powered on). The same vehicle coming back
 *    keeps its selection.
 */
class VehicleSelector(private val switchAfterMs: Long) {
    @Volatile var selected: VehicleFilter? = null
        private set
    private var lastHbMs = 0L
    private val reportedOthers = mutableSetOf<VehicleFilter>()

    sealed interface Event {
        data class Selected(val v: VehicleFilter) : Event
        data class Switched(val from: VehicleFilter, val to: VehicleFilter, val silentMs: Long) : Event
        data class IgnoredOther(val other: VehicleFilter, val selected: VehicleFilter) : Event
    }

    /** Returns what happened for this heartbeat, or null if nothing changed. */
    fun onHeartbeat(sysId: Int, compId: Int, hb: Heartbeat, nowMs: Long): Event? {
        if (!isVehicle(hb)) return null
        val src = VehicleFilter(sysId, compId)
        val cur = selected
        return when {
            cur == null -> {
                selected = src; lastHbMs = nowMs; reportedOthers.clear()
                Event.Selected(src)
            }
            cur == src -> {
                lastHbMs = nowMs
                null
            }
            nowMs - lastHbMs > switchAfterMs -> {
                val silent = nowMs - lastHbMs
                selected = src; lastHbMs = nowMs; reportedOthers.clear()
                Event.Switched(cur, src, silent)
            }
            reportedOthers.add(src) -> Event.IgnoredOther(src, cur)
            else -> null
        }
    }

    fun reset() {
        selected = null
        lastHbMs = 0
        reportedOthers.clear()
    }

    companion object {
        /** MAV_TYPE values that are never "the vehicle". */
        private val NON_VEHICLE_TYPES = setOf(
            6,  // GCS
            18, // ONBOARD_CONTROLLER
            26, // GIMBAL
            27, // ADSB
            30, // CAMERA
            31, // CHARGING_STATION
            32, // FLARM
            33, // SERVO
            34, // ODID
            36, // BATTERY
            37, // PARACHUTE
            38, // LOG
            39, // OSD
            40, // IMU
            41, // GPS
            42, // WINCH
        )

        fun isVehicle(hb: Heartbeat): Boolean = hb.autopilot != MavAutopilot.INVALID && hb.type !in NON_VEHICLE_TYPES
    }
}
