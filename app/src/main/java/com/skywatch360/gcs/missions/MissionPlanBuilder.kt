package com.skywatch360.gcs.missions

import com.skywatch360.gcs.core.LatLon
import com.skywatch360.gcs.mavlink.MavCmd
import com.skywatch360.gcs.mavlink.MavFrameType
import com.skywatch360.gcs.settings.MissionPlanConfig

/**
 * Turns waypoints tapped on the map into an ArduCopter mission:
 *   0 home · 1 TAKEOFF (takeoffAltM) · WAYPOINT × n (waypointAltM, relative to home) · [RTL]
 */
object MissionPlanBuilder {
    fun build(home: LatLon?, homeAltMslM: Double?, waypoints: List<LatLon>, cfg: MissionPlanConfig): List<MissionItem> {
        if (waypoints.isEmpty()) return emptyList()
        val h = home ?: waypoints.first()
        val items = mutableListOf(
            MissionItem(0, MavCmd.NAV_WAYPOINT, MavFrameType.GLOBAL, h.lat, h.lon, homeAltMslM ?: 0.0),
            MissionItem(1, MavCmd.NAV_TAKEOFF, MavFrameType.GLOBAL_RELATIVE_ALT, 0.0, 0.0, cfg.takeoffAltM),
        )
        waypoints.forEach { p -> items += MissionItem(items.size, MavCmd.NAV_WAYPOINT, MavFrameType.GLOBAL_RELATIVE_ALT, p.lat, p.lon, cfg.waypointAltM) }
        if (cfg.endWithRtl) items += MissionItem(items.size, MavCmd.NAV_RETURN_TO_LAUNCH, MavFrameType.GLOBAL_RELATIVE_ALT, 0.0, 0.0, 0.0)
        return items
    }
}
