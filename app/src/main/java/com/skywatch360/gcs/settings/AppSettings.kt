package com.skywatch360.gcs.settings

import android.content.SharedPreferences
import com.skywatch360.gcs.mavlink.UdpEndpoint

enum class EndpointProfile { SIMULATION, HARDWARE }

enum class CameraProtocolType(val label: String) {
    SIMULATION("SKYSIM-CAM/1 (simulation only)"),
    VIEWPRO_A10T("Viewpro A10T (EB90 frames from supplied samples)"),
}

/** One complete set of endpoints. Simulation and hardware never share a set. */
data class EndpointConfig(
    val mavLocalPort: Int,
    val mavRemoteHost: String,
    val mavRemotePort: Int,
    val mavAcceptAnyPeer: Boolean,
    val cameraHost: String,
    val cameraPort: Int,
    val cameraProtocol: CameraProtocolType,
    val videoUrl: String,
    val videoRtspTcp: Boolean,
) {
    companion object {
        // Android emulator reaches the Windows host at 10.0.2.2. The simulator learns the app's
        // address from its GCS heartbeat, so no adb port redirection is needed.
        val SIMULATION_DEFAULT = EndpointConfig(
            mavLocalPort = 0, mavRemoteHost = "10.0.2.2", mavRemotePort = 14560, mavAcceptAnyPeer = false,
            cameraHost = "10.0.2.2", cameraPort = 5760, cameraProtocol = CameraProtocolType.SIMULATION,
            videoUrl = "testpattern://", videoRtspTcp = true,
        )

        // Typical ArduPilot telemetry bridge streams to the GCS on UDP 14550. Camera/video
        // addresses must be confirmed against the A10T configuration.
        val HARDWARE_DEFAULT = EndpointConfig(
            mavLocalPort = 14550, mavRemoteHost = "", mavRemotePort = 14550, mavAcceptAnyPeer = true,
            cameraHost = "192.168.2.119", cameraPort = 2000, cameraProtocol = CameraProtocolType.VIEWPRO_A10T,
            videoUrl = "rtsp://192.168.2.119:554/stream0", videoRtspTcp = true,
        )
    }
}

data class SafetyConfig(
    val heartbeatTimeoutMs: Long = 3000,
    val minSatellites: Int = 8,
    val minGpsFix: Int = 3,
    val minBatteryPercent: Int = 30,
    val geofenceRadiusM: Double = 500.0,
    val minAltRelM: Double = 10.0,
    val maxAltRelM: Double = 120.0,
    val requireTerrain: Boolean = true,
    val minTerrainClearanceM: Double = 20.0,
    val terrainMaxAgeMs: Long = 120_000,
    val requireCamera: Boolean = true,
)

enum class FollowDirection { BEHIND_ALONG_LINE_OF_SIGHT, FIXED_BEARING }

enum class SuspendAction { LOITER, NONE }

data class FollowConfig(
    val separationM: Double = 30.0,
    val altitudeRelM: Double = 30.0,
    val maxSpeedMs: Double = 5.0,
    val direction: FollowDirection = FollowDirection.BEHIND_ALONG_LINE_OF_SIGHT,
    val fixedBearingDeg: Double = 180.0,
    val minUpdateIntervalMs: Long = 500,
    val updateDeadbandM: Double = 2.0,
    val suspendAction: SuspendAction = SuspendAction.LOITER,
)

data class GestureConfig(
    val panSensitivity: Double = 0.15,
    val tiltSensitivity: Double = 0.15,
    val maxRateDps: Double = 30.0,
    val deadbandPx: Float = 12f,
    val tapSlopPx: Float = 18f,
    val invertTilt: Boolean = false,
    val invertWheel: Boolean = false,
    val wheelPulseMs: Long = 300,
    val twoFingerZoomThresholdPx: Float = 40f,
    val tapSelectsTarget: Boolean = false,
    val manualHoldoffMs: Long = 3000,
)

data class TargetConfig(
    val maxAgeMs: Long = 2000,
    val maxJumpSpeedMps: Double = 60.0,
    val jumpConfirmDistanceM: Double = 25.0,
)

/** Map-planned missions: every waypoint is flown at [waypointAltM] relative to home. */
data class MissionPlanConfig(
    val takeoffAltM: Double = 20.0,
    val waypointAltM: Double = 30.0,
    val endWithRtl: Boolean = true,
)

data class AppSettings(
    val missionPlan: MissionPlanConfig = MissionPlanConfig(),
    val profile: EndpointProfile = EndpointProfile.SIMULATION,
    val simulation: EndpointConfig = EndpointConfig.SIMULATION_DEFAULT,
    val hardware: EndpointConfig = EndpointConfig.HARDWARE_DEFAULT,
    val gcsSysId: Int = 255,
    val gcsCompId: Int = 190,
    val safety: SafetyConfig = SafetyConfig(),
    val follow: FollowConfig = FollowConfig(),
    val gesture: GestureConfig = GestureConfig(),
    val target: TargetConfig = TargetConfig(),
    val mapTileSource: String = "Mapnik",
    val mapOfflineOnly: Boolean = false,
    val videoMinBufferMs: Int = 300,
    val videoMaxBufferMs: Int = 1500,
    val videoConnectTimeoutMs: Long = 8000,
) {
    val endpoints: EndpointConfig get() = if (profile == EndpointProfile.SIMULATION) simulation else hardware
    val isSimulation: Boolean get() = profile == EndpointProfile.SIMULATION

    /**
     * The only MAVLink setting the operator edits. HARDWARE: the UDP port the GCS listens on
     * (the vehicle/telemetry bridge streams to it; the GCS replies to the sender). SIMULATION:
     * the simulator's UDP port. Vehicle sysid/compid are detected from the heartbeat.
     */
    val mavUdpPort: Int get() = if (isSimulation) simulation.mavRemotePort else hardware.mavLocalPort

    fun withMavUdpPort(port: Int): AppSettings =
        if (isSimulation) copy(simulation = simulation.copy(mavRemotePort = port)) else copy(hardware = hardware.copy(mavLocalPort = port))

    /** Effective UDP endpoint. HARDWARE always listens (server mode) and accepts the first sender. */
    fun mavlinkEndpoint(): UdpEndpoint =
        if (isSimulation) UdpEndpoint(simulation.mavLocalPort, simulation.mavRemoteHost, simulation.mavRemotePort, simulation.mavAcceptAnyPeer)
        else UdpEndpoint(hardware.mavLocalPort, "", 0, acceptAnyPeer = true)
}

/** SharedPreferences persistence. Only operator-editable fields are stored; others use defaults. */
class SettingsStore(private val prefs: SharedPreferences) {
    fun load(): AppSettings {
        val d = AppSettings()
        return d.copy(
            profile = runCatching { EndpointProfile.valueOf(prefs.getString("profile", d.profile.name)!!) }.getOrDefault(d.profile),
            simulation = loadEndpoint("sim", d.simulation),
            hardware = loadEndpoint("hw", d.hardware),
            safety = d.safety.copy(
                minBatteryPercent = prefs.getInt("safety.minBattery", d.safety.minBatteryPercent),
                geofenceRadiusM = prefs.getFloat("safety.fenceRadius", d.safety.geofenceRadiusM.toFloat()).toDouble(),
                maxAltRelM = prefs.getFloat("safety.maxAlt", d.safety.maxAltRelM.toFloat()).toDouble(),
                minAltRelM = prefs.getFloat("safety.minAlt", d.safety.minAltRelM.toFloat()).toDouble(),
                requireTerrain = prefs.getBoolean("safety.requireTerrain", d.safety.requireTerrain),
                minTerrainClearanceM = prefs.getFloat("safety.terrainClearance", d.safety.minTerrainClearanceM.toFloat()).toDouble(),
            ),
            follow = d.follow.copy(
                separationM = prefs.getFloat("follow.sep", d.follow.separationM.toFloat()).toDouble(),
                altitudeRelM = prefs.getFloat("follow.alt", d.follow.altitudeRelM.toFloat()).toDouble(),
                maxSpeedMs = prefs.getFloat("follow.speed", d.follow.maxSpeedMs.toFloat()).toDouble(),
                direction = runCatching { FollowDirection.valueOf(prefs.getString("follow.dir", d.follow.direction.name)!!) }.getOrDefault(d.follow.direction),
                fixedBearingDeg = prefs.getFloat("follow.bearing", d.follow.fixedBearingDeg.toFloat()).toDouble(),
            ),
            gesture = d.gesture.copy(
                panSensitivity = prefs.getFloat("gesture.pan", d.gesture.panSensitivity.toFloat()).toDouble(),
                tiltSensitivity = prefs.getFloat("gesture.tilt", d.gesture.tiltSensitivity.toFloat()).toDouble(),
                invertTilt = prefs.getBoolean("gesture.invertTilt", d.gesture.invertTilt),
                invertWheel = prefs.getBoolean("gesture.invertWheel", d.gesture.invertWheel),
                tapSelectsTarget = prefs.getBoolean("gesture.tapSelect", d.gesture.tapSelectsTarget),
            ),
            target = d.target.copy(maxAgeMs = prefs.getLong("target.maxAge", d.target.maxAgeMs)),
            missionPlan = d.missionPlan.copy(
                takeoffAltM = prefs.getFloat("plan.takeoffAlt", d.missionPlan.takeoffAltM.toFloat()).toDouble(),
                waypointAltM = prefs.getFloat("plan.wpAlt", d.missionPlan.waypointAltM.toFloat()).toDouble(),
                endWithRtl = prefs.getBoolean("plan.rtl", d.missionPlan.endWithRtl),
            ),
            mapTileSource = prefs.getString("map.tiles", d.mapTileSource) ?: d.mapTileSource,
            mapOfflineOnly = prefs.getBoolean("map.offline", d.mapOfflineOnly),
        )
    }

    fun save(s: AppSettings) {
        prefs.edit().apply {
            putString("profile", s.profile.name)
            saveEndpoint(this, "sim", s.simulation)
            saveEndpoint(this, "hw", s.hardware)
            putInt("safety.minBattery", s.safety.minBatteryPercent)
            putFloat("safety.fenceRadius", s.safety.geofenceRadiusM.toFloat())
            putFloat("safety.maxAlt", s.safety.maxAltRelM.toFloat())
            putFloat("safety.minAlt", s.safety.minAltRelM.toFloat())
            putBoolean("safety.requireTerrain", s.safety.requireTerrain)
            putFloat("safety.terrainClearance", s.safety.minTerrainClearanceM.toFloat())
            putFloat("follow.sep", s.follow.separationM.toFloat())
            putFloat("follow.alt", s.follow.altitudeRelM.toFloat())
            putFloat("follow.speed", s.follow.maxSpeedMs.toFloat())
            putString("follow.dir", s.follow.direction.name)
            putFloat("follow.bearing", s.follow.fixedBearingDeg.toFloat())
            putFloat("gesture.pan", s.gesture.panSensitivity.toFloat())
            putFloat("gesture.tilt", s.gesture.tiltSensitivity.toFloat())
            putBoolean("gesture.invertTilt", s.gesture.invertTilt)
            putBoolean("gesture.invertWheel", s.gesture.invertWheel)
            putBoolean("gesture.tapSelect", s.gesture.tapSelectsTarget)
            putLong("target.maxAge", s.target.maxAgeMs)
            putFloat("plan.takeoffAlt", s.missionPlan.takeoffAltM.toFloat())
            putFloat("plan.wpAlt", s.missionPlan.waypointAltM.toFloat())
            putBoolean("plan.rtl", s.missionPlan.endWithRtl)
            putString("map.tiles", s.mapTileSource)
            putBoolean("map.offline", s.mapOfflineOnly)
        }.apply()
    }

    private fun loadEndpoint(p: String, d: EndpointConfig) = EndpointConfig(
        mavLocalPort = prefs.getInt("$p.mavLocal", d.mavLocalPort),
        mavRemoteHost = prefs.getString("$p.mavHost", d.mavRemoteHost) ?: d.mavRemoteHost,
        mavRemotePort = prefs.getInt("$p.mavRemote", d.mavRemotePort),
        mavAcceptAnyPeer = prefs.getBoolean("$p.mavAny", d.mavAcceptAnyPeer),
        cameraHost = prefs.getString("$p.camHost", d.cameraHost) ?: d.cameraHost,
        cameraPort = prefs.getInt("$p.camPort", d.cameraPort),
        cameraProtocol = runCatching { CameraProtocolType.valueOf(prefs.getString("$p.camProto", d.cameraProtocol.name)!!) }.getOrDefault(d.cameraProtocol),
        videoUrl = prefs.getString("$p.video", d.videoUrl) ?: d.videoUrl,
        videoRtspTcp = prefs.getBoolean("$p.rtspTcp", d.videoRtspTcp),
    )

    private fun saveEndpoint(e: SharedPreferences.Editor, p: String, c: EndpointConfig) {
        e.putInt("$p.mavLocal", c.mavLocalPort)
        e.putString("$p.mavHost", c.mavRemoteHost)
        e.putInt("$p.mavRemote", c.mavRemotePort)
        e.putBoolean("$p.mavAny", c.mavAcceptAnyPeer)
        e.putString("$p.camHost", c.cameraHost)
        e.putInt("$p.camPort", c.cameraPort)
        e.putString("$p.camProto", c.cameraProtocol.name)
        e.putString("$p.video", c.videoUrl)
        e.putBoolean("$p.rtspTcp", c.videoRtspTcp)
    }
}
