package com.skywatch360.gcs.vehicle

import com.skywatch360.gcs.core.LatLon
import com.skywatch360.gcs.mavlink.Attitude
import com.skywatch360.gcs.mavlink.BatteryStatus
import com.skywatch360.gcs.mavlink.CopterMode
import com.skywatch360.gcs.mavlink.EkfStatusReport
import com.skywatch360.gcs.mavlink.ExtendedSysState
import com.skywatch360.gcs.mavlink.GlobalPositionInt
import com.skywatch360.gcs.mavlink.GpsRawInt
import com.skywatch360.gcs.mavlink.Heartbeat
import com.skywatch360.gcs.mavlink.HomePosition
import com.skywatch360.gcs.mavlink.MavAutopilot
import com.skywatch360.gcs.mavlink.MavFrame
import com.skywatch360.gcs.mavlink.MavMessage
import com.skywatch360.gcs.mavlink.MavModeFlag
import com.skywatch360.gcs.mavlink.MavType
import com.skywatch360.gcs.mavlink.MissionCurrent
import com.skywatch360.gcs.mavlink.StatusText
import com.skywatch360.gcs.mavlink.SysStatus
import com.skywatch360.gcs.mavlink.VfrHud

/** All values are null until received from the vehicle; nothing here is ever defaulted to a plausible number. */
data class VehicleState(
    val sysId: Int = 0,
    val compId: Int = 0,
    val heartbeatCount: Long = 0,
    val lastHeartbeatMs: Long = 0,
    val lastTelemetryMs: Long = 0,
    val mavType: Int? = null,
    val armed: Boolean = false,
    val customMode: Long? = null,
    val systemStatus: Int? = null,
    val batteryVoltageV: Double? = null,
    val batteryCurrentA: Double? = null,
    val batteryPercent: Int? = null,
    val sensorsHealth: Long? = null,
    val sensorsPresent: Long? = null,
    val gpsFix: Int? = null,
    val satellites: Int? = null,
    val hdop: Double? = null,
    val position: LatLon? = null,
    val altMslM: Double? = null,
    val altRelM: Double? = null,
    val headingDeg: Double? = null,
    val groundSpeedMs: Double? = null,
    val climbMs: Double? = null,
    val rollDeg: Double? = null,
    val pitchDeg: Double? = null,
    val home: LatLon? = null,
    val homeAltMslM: Double? = null,
    val ekfFlags: Int? = null,
    val lastEkfMs: Long = 0,
    val missionCurrentSeq: Int? = null,
    val lastStatusText: String? = null,
    val lastStatusSeverity: Int? = null,
    val lastStatusTextMs: Long = 0,
    /** MAV_LANDED_STATE from EXTENDED_SYS_STATE; null until received. */
    val landedState: Int? = null,
    val lastLandedStateMs: Long = 0,
) {
    val heartbeatSeen get() = heartbeatCount > 0
    val mode: CopterMode? get() = customMode?.let { CopterMode.fromNumber(it) }
}

enum class LinkHealth(val label: String) {
    NO_LINK("NO LINK"),
    PACKETS_NO_HEARTBEAT("UDP OK · NO VEHICLE HB"),
    CONNECTED("CONNECTED"),
    STALE("TELEMETRY STALE"),
}

data class VehicleFilter(val sysId: Int, val compId: Int)

/**
 * Pure reducer: folds one decoded frame into [VehicleState]. Only frames from the configured
 * vehicle system/component are applied; GCS and camera heartbeats never count as the vehicle.
 */
object VehicleStateReducer {
    fun reduce(state: VehicleState, frame: MavFrame, msg: MavMessage, filter: VehicleFilter, nowMs: Long): VehicleState {
        if (frame.sysId != filter.sysId) return state
        if (msg is Heartbeat) {
            if (frame.compId != filter.compId) return state
            if (msg.type == MavType.GCS || msg.autopilot == MavAutopilot.INVALID) return state
            return state.copy(
                sysId = frame.sysId, compId = frame.compId, heartbeatCount = state.heartbeatCount + 1,
                lastHeartbeatMs = nowMs, mavType = msg.type,
                armed = msg.baseMode and MavModeFlag.SAFETY_ARMED != 0,
                customMode = if (msg.baseMode and MavModeFlag.CUSTOM_MODE_ENABLED != 0) msg.customMode else null,
                systemStatus = msg.systemStatus,
            )
        }
        // Telemetry from the autopilot component only (camera FOV etc. are routed elsewhere).
        if (frame.compId != filter.compId) return state
        val s = state.copy(lastTelemetryMs = nowMs)
        return when (msg) {
            is SysStatus -> s.copy(
                batteryVoltageV = msg.voltageBatteryMv.takeIf { it != 0xFFFF && it > 0 }?.let { it / 1000.0 },
                batteryCurrentA = msg.currentBatteryCa.takeIf { it != -1 }?.let { it / 100.0 },
                batteryPercent = msg.batteryRemaining.takeIf { it in 0..100 },
                sensorsHealth = msg.sensorsHealth,
                sensorsPresent = msg.sensorsPresent,
            )
            is BatteryStatus -> s.copy(
                batteryPercent = msg.batteryRemaining.takeIf { it in 0..100 } ?: s.batteryPercent,
                batteryVoltageV = msg.totalVoltageMv?.let { it / 1000.0 } ?: s.batteryVoltageV,
            )
            is GpsRawInt -> s.copy(
                gpsFix = msg.fixType,
                satellites = msg.satellitesVisible.takeIf { it != 255 },
                hdop = msg.eph.takeIf { it != 0xFFFF }?.let { it / 100.0 },
            )
            is GlobalPositionInt -> {
                val p = LatLon(msg.lat / 1e7, msg.lon / 1e7)
                s.copy(
                    position = p.takeIf { it.isValid },
                    altMslM = msg.altMm / 1000.0,
                    altRelM = msg.relativeAltMm / 1000.0,
                    headingDeg = msg.hdgCdeg.takeIf { it != 0xFFFF }?.let { it / 100.0 } ?: s.headingDeg,
                )
            }
            is VfrHud -> s.copy(groundSpeedMs = msg.groundspeed.toDouble(), climbMs = msg.climb.toDouble())
            is Attitude -> s.copy(rollDeg = Math.toDegrees(msg.roll.toDouble()), pitchDeg = Math.toDegrees(msg.pitch.toDouble()))
            is HomePosition -> {
                val h = LatLon(msg.latitude / 1e7, msg.longitude / 1e7)
                if (h.isValid) s.copy(home = h, homeAltMslM = msg.altitudeMm / 1000.0) else s
            }
            is EkfStatusReport -> s.copy(ekfFlags = msg.flags, lastEkfMs = nowMs)
            is MissionCurrent -> s.copy(missionCurrentSeq = msg.seq)
            is StatusText -> s.copy(lastStatusText = msg.text, lastStatusSeverity = msg.severity, lastStatusTextMs = nowMs)
            is ExtendedSysState -> if (msg.landedState == ExtendedSysState.LANDED_UNDEFINED) s else s.copy(landedState = msg.landedState, lastLandedStateMs = nowMs)
            else -> state
        }
    }

    fun health(state: VehicleState, lastRxMs: Long, nowMs: Long, heartbeatTimeoutMs: Long): LinkHealth = when {
        lastRxMs == 0L || nowMs - lastRxMs > heartbeatTimeoutMs * 2 -> if (state.heartbeatSeen) LinkHealth.STALE else LinkHealth.NO_LINK
        !state.heartbeatSeen -> LinkHealth.PACKETS_NO_HEARTBEAT
        nowMs - state.lastHeartbeatMs > heartbeatTimeoutMs -> LinkHealth.STALE
        else -> LinkHealth.CONNECTED
    }
}
