package com.skywatch360.gcs

import com.skywatch360.gcs.camera.CameraController
import com.skywatch360.gcs.camera.CameraLinkState
import com.skywatch360.gcs.camera.CameraUiState
import com.skywatch360.gcs.camera.GimbalStatus
import com.skywatch360.gcs.camera.SimCamProtocol
import com.skywatch360.gcs.camera.TcpCameraClient
import com.skywatch360.gcs.camera.ViewproA10TProtocol
import com.skywatch360.gcs.camera.ViewproCameraClient
import com.skywatch360.gcs.core.Geo
import com.skywatch360.gcs.core.LatLon
import com.skywatch360.gcs.missions.MissionItem
import com.skywatch360.gcs.missions.MissionPlanBuilder
import com.skywatch360.gcs.safety.ManualCommandChecks
import com.skywatch360.gcs.core.MonotonicClock
import com.skywatch360.gcs.guidance.FollowPoint
import com.skywatch360.gcs.guidance.FollowPointCalculator
import com.skywatch360.gcs.guidance.FollowState
import com.skywatch360.gcs.guidance.FollowStateMachine
import com.skywatch360.gcs.guidance.FollowTransition
import com.skywatch360.gcs.logging.EventLog
import com.skywatch360.gcs.logging.LogCategory
import com.skywatch360.gcs.mavlink.CameraFovStatus
import com.skywatch360.gcs.mavlink.CommandAck
import com.skywatch360.gcs.mavlink.CommandLong
import com.skywatch360.gcs.mavlink.CommandManager
import com.skywatch360.gcs.mavlink.CommandOutcome
import com.skywatch360.gcs.mavlink.CommandRecord
import com.skywatch360.gcs.mavlink.CopterMode
import com.skywatch360.gcs.mavlink.Heartbeat
import com.skywatch360.gcs.mavlink.LinkState
import com.skywatch360.gcs.mavlink.LinkStats
import com.skywatch360.gcs.mavlink.MavAutopilot
import com.skywatch360.gcs.mavlink.MavCmd
import com.skywatch360.gcs.mavlink.MavFrameType
import com.skywatch360.gcs.mavlink.MavMessage
import com.skywatch360.gcs.mavlink.MavMessages
import com.skywatch360.gcs.mavlink.MavModeFlag
import com.skywatch360.gcs.mavlink.MavType
import com.skywatch360.gcs.mavlink.MavlinkEncoder
import com.skywatch360.gcs.mavlink.PositionTargetMask
import com.skywatch360.gcs.mavlink.SetPositionTargetGlobalInt
import com.skywatch360.gcs.mavlink.StatusText
import com.skywatch360.gcs.mavlink.UdpEndpoint
import com.skywatch360.gcs.mavlink.UdpMavlinkLink
import com.skywatch360.gcs.missions.MissionIssuesHolder
import com.skywatch360.gcs.missions.MissionProtocol
import com.skywatch360.gcs.missions.MissionStatus
import com.skywatch360.gcs.missions.MissionValidator
import com.skywatch360.gcs.missions.ValidationIssue
import com.skywatch360.gcs.safety.GateResult
import com.skywatch360.gcs.safety.SafetyEvaluator
import com.skywatch360.gcs.safety.SafetyInputs
import com.skywatch360.gcs.settings.AppSettings
import com.skywatch360.gcs.settings.CameraProtocolType
import com.skywatch360.gcs.settings.SettingsStore
import com.skywatch360.gcs.settings.SuspendAction
import com.skywatch360.gcs.terrain.ElevationProvider
import com.skywatch360.gcs.terrain.GoogleElevationProvider
import com.skywatch360.gcs.terrain.NoObstacleMonitor
import com.skywatch360.gcs.terrain.ObstacleMonitor
import com.skywatch360.gcs.terrain.SimulatedFlatElevationProvider
import com.skywatch360.gcs.terrain.TerrainAssessment
import com.skywatch360.gcs.terrain.TerrainAssessor
import com.skywatch360.gcs.terrain.TerrainService
import com.skywatch360.gcs.tracking.TargetState
import com.skywatch360.gcs.tracking.TargetTracker
import com.skywatch360.gcs.vehicle.LinkHealth
import com.skywatch360.gcs.vehicle.LinkMonitor
import com.skywatch360.gcs.vehicle.LinkRates
import com.skywatch360.gcs.camera.TrackingStatus
import com.skywatch360.gcs.vehicle.VehicleFilter
import com.skywatch360.gcs.vehicle.VehicleSelector
import com.skywatch360.gcs.vehicle.VehicleState
import com.skywatch360.gcs.vehicle.VehicleStateReducer
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch

enum class VideoState { IDLE, CONNECTING, PLAYING, BUFFERING, ERROR, TEST_PATTERN }

data class VideoStatus(
    val state: VideoState = VideoState.IDLE,
    val message: String = "",
    val simulated: Boolean = false,
    /** When [state] was entered (stamped by the core). */
    val sinceMs: Long = 0,
) {
    val ok: Boolean get() = state == VideoState.PLAYING || state == VideoState.BUFFERING
}

/**
 * Camera indicator on the video: CONNECTED only while the RTSP/HTTP stream is actually delivering
 * pictures (player READY after the first rendered frame). A short re-buffer (< [stallMs]) keeps
 * CONNECTED; a longer stall, an error, connecting or no URL is DISCONNECTED. Starting a
 * connection never counts as connected. The generated test pattern is labelled as simulated.
 */
fun cameraStreamIndicator(v: VideoStatus, nowMs: Long, stallMs: Long = 3000): Pair<String, Boolean> = when {
    v.state == VideoState.TEST_PATTERN -> "CAM SIMULATED (test pattern)" to false
    v.state == VideoState.PLAYING -> "CAM CONNECTED" to true
    v.state == VideoState.BUFFERING && nowMs - v.sinceMs < stallMs -> "CAM CONNECTED" to true
    else -> "CAM DISCONNECTED" to false
}

/** Last "fly to here" point sent to the vehicle (requested, not acknowledged). */
data class FlyToTarget(val position: LatLon, val altRelM: Double, val sentMs: Long)

/** Immutable picture of the whole GCS, rebuilt at 4 Hz for the UI. */
data class GcsSnapshot(
    val nowMs: Long = 0,
    val settings: AppSettings = AppSettings(),
    val linkState: LinkState = LinkState.STOPPED,
    val linkStats: LinkStats = LinkStats(),
    val health: LinkHealth = LinkHealth.NO_LINK,
    val vehicle: VehicleState = VehicleState(),
    val target: TargetState = TargetState(),
    val followState: FollowState = FollowState.CAMERA_DISCONNECTED,
    val followReason: String = "",
    val followPoint: FollowPoint? = null,
    val targetDistanceM: Double? = null,
    val gates: List<GateResult> = emptyList(),
    val preflight: List<GateResult> = emptyList(),
    val cameraLink: CameraLinkState = CameraLinkState.DISABLED,
    val cameraProtocolName: String = "",
    val cameraError: String = "",
    val gimbal: GimbalStatus = GimbalStatus(),
    val cameraUi: CameraUiState = CameraUiState(),
    val cameraMavlinkHbAgeMs: Long? = null,
    val cameraFramesIn: Long = 0,
    val terrain: TerrainAssessment = TerrainAssessment(),
    val obstacle: ObstacleMonitor = NoObstacleMonitor,
    val mission: MissionStatus = MissionStatus(),
    val missionIssues: List<ValidationIssue> = emptyList(),
    val commands: List<CommandRecord> = emptyList(),
    val video: VideoStatus = VideoStatus(),
    val flyTo: FlyToTarget? = null,
    val plannedWaypoints: List<LatLon> = emptyList(),
    val plannedMission: List<MissionItem> = emptyList(),
    val plannedIssues: List<ValidationIssue> = emptyList(),
    val linkRates: LinkRates = LinkRates(),
) {
    val cameraConnected: Boolean
        get() = cameraLink == CameraLinkState.CONNECTED || (cameraMavlinkHbAgeMs != null && cameraMavlinkHbAgeMs < 3000)
}

class GcsCore(
    private val store: SettingsStore,
    val log: EventLog,
    private val elevationApiKey: String,
) {
    private val clock = MonotonicClock
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)

    private val _settings = MutableStateFlow(store.load())
    val settings: StateFlow<AppSettings> = _settings.asStateFlow()

    private val link = UdpMavlinkLink(scope, log) { clock.nowMs() }
    private val linkMonitor = LinkMonitor(log)
    /** Vehicle sysid/compid detected from its heartbeat (never configured by the operator). */
    private val selector = VehicleSelector(switchAfterMs = 10_000)
    /** Target of vehicle commands. Only valid while a vehicle is selected; [transmit] refuses otherwise. */
    private val target: VehicleFilter get() = selector.selected ?: VehicleFilter(0, 0)
    @Volatile private var lastTrackingStatus: TrackingStatus? = null
    private val encoder = MavlinkEncoder(_settings.value.gcsSysId, _settings.value.gcsCompId)
    val commands = CommandManager(::transmit, clock, log)
    val missions = MissionProtocol(::transmit, log)
    private val tracker = TargetTracker(_settings.value.target)
    private val follow = FollowStateMachine()
    val camera = CameraController(scope, log, { clock.nowMs() }, _settings.value.gesture)
    private var cameraClient: ViewproCameraClient? = null
    private val terrain = TerrainService(selectElevationProvider(_settings.value))

    @Volatile private var vehicle = VehicleState()
    @Volatile private var lastCameraHbMs = 0L
    @Volatile private var lastTargetLogMs = 0L
    @Volatile private var video = VideoStatus()
    @Volatile private var lastSetpoint: FollowPoint? = null
    @Volatile private var lastSetpointMs = 0L
    @Volatile private var streamsRequestedForHb = false
    private val missionIssues = MissionIssuesHolder()
    @Volatile private var flyTo: FlyToTarget? = null
    private val _planned = MutableStateFlow<List<LatLon>>(emptyList())

    private val _snapshot = MutableStateFlow(GcsSnapshot())
    val snapshot: StateFlow<GcsSnapshot> = _snapshot.asStateFlow()

    private var routerJob: Job? = null

    fun start() {
        log.info(LogCategory.APP, "XAG SKYWATCH GCS starting (profile ${_settings.value.profile})")
        routerJob = scope.launch { link.frames.collect { onFrame(it) } }
        applyEndpoints(_settings.value)
        scope.launch { heartbeatLoop() }
        scope.launch { tickLoop() }
        scope.launch { terrainLoop() }
    }

    fun shutdown() {
        log.info(LogCategory.APP, "XAG SKYWATCH GCS shutting down")
        camera.stopAll("shutdown")
        cameraClient?.disconnect()
        link.stop()
    }

    // ----------------------------------------------------------------------------- settings
    fun updateSettings(new: AppSettings) {
        val old = _settings.value
        _settings.value = new
        store.save(new)
        tracker.updateConfig(new.target)
        camera.updateGestureConfig(new.gesture)
        terrain.provider = selectElevationProvider(new)
        if (old.endpoints != new.endpoints || old.profile != new.profile) {
            if (follow.state == FollowState.FOLLOW_ACTIVE) stopFollow("endpoint configuration changed")
            log.warn(LogCategory.SETTINGS, "Endpoints changed: profile ${old.profile} -> ${new.profile}")
            vehicle = VehicleState()
            applyEndpoints(new)
        }
    }

    private fun applyEndpoints(s: AppSettings) {
        val e = s.endpoints
        streamsRequestedForHb = false
        linkMonitor.reset()
        selector.reset()
        link.peerFilter = { f ->
            val sel = selector.selected
            if (sel == null) f.msgId == Heartbeat.ID && (MavMessages.decode(f) as? Heartbeat)?.let(VehicleSelector::isVehicle) == true
            else f.sysId == sel.sysId && f.compId == sel.compId
        }
        val ep = s.mavlinkEndpoint()
        log.info(LogCategory.MAVLINK, if (ep.remoteHost.isBlank()) "MAVLink: listening on UDP ${ep.localPort}; vehicle sysid/compid detected from its heartbeat"
            else "MAVLink: simulator at ${ep.remoteHost}:${ep.remotePort}; vehicle sysid/compid detected from its heartbeat")
        link.start(ep)
        cameraClient?.disconnect()
        val protocol = when (e.cameraProtocol) {
            CameraProtocolType.SIMULATION -> SimCamProtocol()
            CameraProtocolType.VIEWPRO_A10T -> ViewproA10TProtocol()
        }
        if (!s.isSimulation && protocol.isSimulation) {
            log.critical(LogCategory.CAMERA, "Simulation camera protocol refused in HARDWARE profile")
            cameraClient = null
            return
        }
        val client = TcpCameraClient(protocol, scope, log, { clock.nowMs() })
        cameraClient = client
        camera.attach(client)
        client.connect(e.cameraHost, e.cameraPort)
    }

    private fun selectElevationProvider(s: AppSettings): ElevationProvider = when {
        elevationApiKey.isNotBlank() -> GoogleElevationProvider(elevationApiKey)
        s.isSimulation -> SimulatedFlatElevationProvider { vehicle.homeAltMslM }
        else -> com.skywatch360.gcs.terrain.UnavailableElevationProvider("No elevation API key configured (see docs/CONFIGURATION.md)")
    }

    fun reportVideo(status: VideoStatus) {
        val prev = video
        if (status.state != prev.state) log.info(LogCategory.VIDEO, "Video ${status.state} ${status.message}")
        video = status.copy(sinceMs = if (status.state == prev.state && prev.sinceMs > 0) prev.sinceMs else clock.nowMs())
    }

    // ------------------------------------------------------------------------------ routing
    private fun onFrame(frame: com.skywatch360.gcs.mavlink.MavFrame) {
        val msg = MavMessages.decode(frame) ?: return
        val now = clock.nowMs()
        if (msg is Heartbeat) {
            if (msg.type == MavType.CAMERA) lastCameraHbMs = now
            when (val ev = selector.onHeartbeat(frame.sysId, frame.compId, msg, now)) {
                is VehicleSelector.Event.Selected ->
                    log.info(LogCategory.MAVLINK, "Vehicle detected from heartbeat: sysid ${ev.v.sysId}, compid ${ev.v.compId} (type ${msg.type}, autopilot ${msg.autopilot})")
                is VehicleSelector.Event.Switched -> {
                    log.warn(LogCategory.MAVLINK, "Vehicle sysid ${ev.from.sysId}/${ev.from.compId} silent for ${ev.silentMs} ms; now using sysid ${ev.to.sysId}/${ev.to.compId}")
                    if (follow.state == FollowState.FOLLOW_ACTIVE) stopFollow("vehicle changed")
                    vehicle = VehicleState()
                    streamsRequestedForHb = false
                }
                is VehicleSelector.Event.IgnoredOther ->
                    log.warn(LogCategory.MAVLINK, "Ignoring heartbeat from another vehicle sysid ${ev.other.sysId}/${ev.other.compId} (connected to ${ev.selected.sysId}/${ev.selected.compId})")
                null -> Unit
            }
        }
        val filter = selector.selected ?: return
        val before = vehicle
        vehicle = VehicleStateReducer.reduce(vehicle, frame, msg, filter, now)
        if (vehicle.heartbeatCount != before.heartbeatCount) linkMonitor.onVehicleHeartbeat(now, link.stats.value)
        if (!before.heartbeatSeen && vehicle.heartbeatSeen) {
            log.info(LogCategory.MAVLINK, "Vehicle heartbeat: sys ${frame.sysId} comp ${frame.compId} type ${vehicle.mavType}")
        }
        if (before.customMode != vehicle.customMode && vehicle.customMode != null) {
            log.info(LogCategory.MAVLINK, "Flight mode: ${CopterMode.label(vehicle.customMode)}")
        }
        if (frame.sysId != filter.sysId) return
        when (msg) {
            is CommandAck -> commands.onAck(msg)
            is CameraFovStatus -> {
                val t = tracker.onCameraFov(msg, frame.sysId, frame.compId, now)
                if (now - lastTargetLogMs > 1000) {
                    lastTargetLogMs = now
                    log.debug(LogCategory.TARGET, "CAMERA_FOV_STATUS from ${frame.sysId}/${frame.compId}: ${t.validity} " +
                        (t.lastValid?.position?.let { "%.7f, %.7f".format(it.lat, it.lon) } ?: "") + " ${t.note}")
                }
            }
            is StatusText -> log.info(LogCategory.MAVLINK, "STATUSTEXT[${msg.severity}] ${msg.text}")
            else -> missions.onMessage(msg)
        }
    }

    private suspend fun transmit(msg: MavMessage): Boolean {
        // Everything except our own heartbeat is addressed to the vehicle: never send it before
        // a vehicle has been detected (it would go to sysid 0 = broadcast).
        if (msg !is Heartbeat && selector.selected == null) return false
        val s = _settings.value
        encoder.sysId = s.gcsSysId
        encoder.compId = s.gcsCompId
        return link.send(encoder.encode(msg))
    }

    // -------------------------------------------------------------------------------- loops
    private suspend fun heartbeatLoop() {
        while (scope.isActive) {
            transmit(Heartbeat(0, MavType.GCS, MavAutopilot.INVALID, 0, 4))
            if (vehicle.heartbeatSeen && !streamsRequestedForHb) {
                streamsRequestedForHb = true
                scope.launch { requestStreams() }
            }
            delay(1000)
        }
    }

    private suspend fun requestStreams() {
        // message id -> interval (µs)
        val rates = listOf(33 to 200_000, 24 to 500_000, 1 to 1_000_000, 74 to 250_000, 30 to 200_000, 147 to 1_000_000,
            242 to 2_000_000, 193 to 1_000_000, 271 to 200_000, 245 to 1_000_000)
        for ((id, us) in rates) {
            commands.send(
                "Stream ${MavMessages.spec(id)?.name ?: id}",
                CommandLong(target.sysId, target.compId, MavCmd.SET_MESSAGE_INTERVAL, param1 = id.toFloat(), param2 = us.toFloat()),
            )
        }
    }

    private suspend fun tickLoop() {
        while (scope.isActive) {
            runCatching { tick() }.onFailure {
                log.critical(LogCategory.APP, "Tick failure: ${it.message}")
                follow.fault("internal error: ${it.message}")?.let(::logTransition)
            }
            delay(250)
        }
    }

    private suspend fun terrainLoop() {
        while (scope.isActive) {
            val snap = _snapshot.value
            runCatching { terrain.refresh(snap.vehicle.position, snap.followPoint?.position, clock.nowMs()) }
            delay(2000)
        }
    }

    private suspend fun tick() {
        val now = clock.nowMs()
        val s = _settings.value
        val v = vehicle
        val stats = link.stats.value
        val health = VehicleStateReducer.health(v, stats.lastRxMs, now, s.safety.heartbeatTimeoutMs)
        if (health != LinkHealth.CONNECTED && streamsRequestedForHb && health == LinkHealth.STALE) streamsRequestedForHb = false
        linkMonitor.onTick(now, health, v, stats)
        val target = tracker.tick(now)
        val fp = target.lastValid?.let { FollowPointCalculator.compute(it.position, v.position, s.follow) }
        val t = TerrainAssessor.assess(
            now, terrain.aircraft.value, terrain.followPoint.value?.takeIf { fp != null && Geo.distanceM(it.position, fp.position) < 60 },
            v.altMslM, v.homeAltMslM, s.follow.altitudeRelM, s.safety.minTerrainClearanceM, s.safety.terrainMaxAgeMs,
            terrain.provider.available, terrain.provider.unavailableReason, terrain.lastError,
        )
        val camLink = cameraClient?.state?.value ?: CameraLinkState.DISABLED
        val gimbal = cameraClient?.status?.value ?: GimbalStatus()
        val trk = gimbal.tracking.takeIf { gimbal.reported }
        if (trk != lastTrackingStatus) {
            val msg = "Camera tracking status: ${trk?.name ?: "not reported"}"
            if (trk == TrackingStatus.LOST) log.warn(LogCategory.CAMERA, msg) else log.info(LogCategory.CAMERA, msg)
            lastTrackingStatus = trk
        }
        val camHbAge = lastCameraHbMs.takeIf { it > 0 }?.let { now - it }
        val camConnected = camLink == CameraLinkState.CONNECTED || (camHbAge != null && camHbAge < 3000)
        val inputs = SafetyInputs(now, v, health, target, camConnected, fp, t, s.safety, s.follow)
        val gates = SafetyEvaluator.followGates(inputs)

        val wasActive = follow.state == FollowState.FOLLOW_ACTIVE
        follow.update(gates, camConnected, target.isUsable)?.let { tr ->
            logTransition(tr)
            if (wasActive && tr.to == FollowState.FOLLOW_SUSPENDED && s.follow.suspendAction == SuspendAction.LOITER && health == LinkHealth.CONNECTED) {
                scope.launch { setMode(CopterMode.LOITER, "LOITER (follow suspended)") }
            }
        }
        if (follow.state == FollowState.FOLLOW_ACTIVE && fp != null) sendSetpointIfNeeded(fp, now)

        val mission = missions.status.value
        val planned = plannedMission(s, v).let { it to if (it.isEmpty()) emptyList() else MissionValidator.validate(it, v.home, s.safety.geofenceRadiusM, s.safety.maxAltRelM) }
        _snapshot.value = GcsSnapshot(
            nowMs = now, settings = s, linkState = link.state.value, linkStats = stats, health = health, vehicle = v,
            target = target, followState = follow.state, followReason = follow.reason, followPoint = fp,
            targetDistanceM = if (target.lastValid != null && v.position != null) Geo.distanceM(target.lastValid.position, v.position) else null,
            gates = gates, preflight = SafetyEvaluator.preflight(inputs, video.ok, s.isSimulation),
            cameraLink = camLink, cameraProtocolName = cameraClient?.protocol?.name ?: "none (refused)",
            cameraError = cameraClient?.lastError?.value ?: "", gimbal = gimbal,
            cameraUi = camera.ui.value, cameraMavlinkHbAgeMs = camHbAge,
            cameraFramesIn = (cameraClient as? TcpCameraClient)?.framesIn?.value ?: 0, terrain = t, mission = mission,
            missionIssues = missionIssues.get(mission) { MissionValidator.validate(it.items, v.home, s.safety.geofenceRadiusM, s.safety.maxAltRelM) },
            commands = commands.history.value, video = video,
            flyTo = flyTo, plannedWaypoints = _planned.value,
            plannedMission = planned.first, plannedIssues = planned.second, linkRates = linkMonitor.rates,
        )
    }

    private suspend fun sendSetpointIfNeeded(fp: FollowPoint, now: Long) {
        val f = _settings.value.follow
        val last = lastSetpoint
        val moved = last == null || Geo.distanceM(last.position, fp.position) > f.updateDeadbandM
        if (now - lastSetpointMs < f.minUpdateIntervalMs) return
        if (!moved && now - lastSetpointMs < 2000) return
        val ok = transmit(
            SetPositionTargetGlobalInt(
                timeBootMs = 0, latInt = (fp.position.lat * 1e7).toInt(), lonInt = (fp.position.lon * 1e7).toInt(),
                alt = fp.altRelM.toFloat(), typeMask = PositionTargetMask.POSITION_ONLY,
                targetSystem = target.sysId, targetComponent = target.compId, coordinateFrame = MavFrameType.GLOBAL_RELATIVE_ALT_INT,
            ),
        )
        lastSetpoint = fp
        lastSetpointMs = now
        if (moved) commands.recordUnacknowledged("Follow setpoint %.6f,%.6f".format(fp.position.lat, fp.position.lon), SetPositionTargetGlobalInt.ID, ok)
    }

    private fun logTransition(t: FollowTransition) {
        val critical = t.to == FollowState.FOLLOW_SUSPENDED || t.to == FollowState.FAULT
        val msg = "Follow ${t.from} -> ${t.to}: ${t.reason}"
        if (critical) log.critical(LogCategory.FOLLOW, msg) else log.info(LogCategory.FOLLOW, msg)
    }

    // ------------------------------------------------------------------------------ actions
    suspend fun setMode(mode: CopterMode, label: String = mode.name): CommandRecord {
        return commands.send(
            label,
            CommandLong(target.sysId, target.compId, MavCmd.DO_SET_MODE, param1 = MavModeFlag.CUSTOM_MODE_ENABLED.toFloat(), param2 = mode.number.toFloat()),
        )
    }

    /** Called after the operator confirmed in the UI. Returns a refusal reason or null. */
    suspend fun enableFollow(): String? {
        val snap = _snapshot.value
        follow.requestEnable(snap.gates)?.let { return it }
        logTransition(FollowTransition(snap.followState, FollowState.FOLLOW_ACTIVE, "operator enabled"))
        lastSetpoint = null
        lastSetpointMs = 0
        val r = commands.send(
            "Follow speed limit",
            CommandLong(target.sysId, target.compId, MavCmd.DO_CHANGE_SPEED, param1 = 1f, param2 = _settings.value.follow.maxSpeedMs.toFloat(), param3 = -1f),
        )
        if (r.outcome != CommandOutcome.ACCEPTED) {
            follow.fault("speed limit not accepted (${r.outcome})")?.let(::logTransition)
            setMode(CopterMode.LOITER, "LOITER (follow fault)")
            return "Vehicle did not accept the speed limit: ${r.outcome}"
        }
        return null
    }

    fun stopFollow(reason: String = "operator stop") {
        val was = follow.state
        follow.stop(reason)?.let(::logTransition)
        if (was == FollowState.FOLLOW_ACTIVE || was == FollowState.FOLLOW_SUSPENDED) {
            scope.launch { setMode(CopterMode.LOITER, "LOITER (stop follow)") }
        }
    }

    fun acknowledgeFollow() {
        val s = _snapshot.value
        follow.acknowledge(s.gates, s.cameraConnected, s.target.isUsable)?.let(::logTransition)
    }

    fun launch(block: suspend () -> Unit) {
        scope.launch { block() }
    }

    // --------------------------------------------------------------- arm / takeoff / fly to
    suspend fun arm(arm: Boolean): String? {
        val v = vehicle
        val h = _snapshot.value.health
        (if (arm) ManualCommandChecks.arm(v, h) else ManualCommandChecks.disarm(v, h))?.let { return it }
        val r = commands.send(if (arm) "ARM" else "DISARM", CommandLong(target.sysId, target.compId, MavCmd.COMPONENT_ARM_DISARM, param1 = if (arm) 1f else 0f))
        return if (r.outcome == CommandOutcome.ACCEPTED) null else "${if (arm) "ARM" else "DISARM"} ${r.outcome} — see the vehicle's message in the Status column"
    }

    /**
     * MAV_CMD_DO_MOTOR_TEST: spins motor [motor] (1-based test order) at [throttlePct] % for [seconds];
     * with [count] > 1 ArduPilot runs motors motor..motor+count-1 one after another. Disarmed only.
     */
    suspend fun motorTest(motor: Int, count: Int, throttlePct: Double, seconds: Double): String? {
        ManualCommandChecks.motorTest(vehicle, _snapshot.value.health, motor, count, throttlePct, seconds)?.let { return it }
        val started = clock.nowMs()
        val what = if (count > 1) "motors $motor–${motor + count - 1}" else "motor $motor"
        val r = commands.send(
            "MOTOR TEST $what %.0f%% %.1f s".format(throttlePct, seconds),
            CommandLong(
                target.sysId, target.compId, MavCmd.DO_MOTOR_TEST,
                param1 = motor.toFloat(), param2 = 0f /* MOTOR_TEST_THROTTLE_PERCENT */, param3 = throttlePct.toFloat(),
                param4 = seconds.toFloat(), param5 = count.toFloat(), param6 = 1f /* MOTOR_TEST_ORDER_SEQUENCE: A, B, C … */,
            ),
        )
        if (r.outcome == CommandOutcome.ACCEPTED) return null
        // ArduPilot explains a refusal in a STATUSTEXT sent just before the COMMAND_ACK.
        val reason = vehicle.takeIf { it.lastStatusTextMs >= started }?.lastStatusText
        return "${r.outcome}" + when {
            reason != null -> " — autopilot: $reason"
            r.outcome == CommandOutcome.TIMEOUT -> " — no COMMAND_ACK after ${r.attempts} attempts (link or autopilot not responding)"
            r.outcome == CommandOutcome.NOT_SENT -> " — ${r.detail}"
            else -> ""
        }
    }

    /** Switches to GUIDED if needed, then MAV_CMD_NAV_TAKEOFF to [altM] relative to home. */
    suspend fun takeoff(altM: Double): String? {
        ManualCommandChecks.takeoff(vehicle, _snapshot.value.health, altM, _settings.value.safety)?.let { return it }
        ensureGuided()?.let { return it }
        val r = commands.send("TAKEOFF %.0f m".format(altM), CommandLong(target.sysId, target.compId, MavCmd.NAV_TAKEOFF, param7 = altM.toFloat()))
        return if (r.outcome == CommandOutcome.ACCEPTED) null else "TAKEOFF ${r.outcome}"
    }

    /** "Fly to here": GUIDED position target at [altM] relative to home. */
    suspend fun flyTo(point: LatLon, altM: Double): String? {
        val snap = _snapshot.value
        ManualCommandChecks.flyTo(vehicle, snap.health, snap.followState.engaged, point, altM, _settings.value.safety)?.let { return it }
        ensureGuided()?.let { return it }
        val ok = transmit(
            SetPositionTargetGlobalInt(
                timeBootMs = 0, latInt = (point.lat * 1e7).toInt(), lonInt = (point.lon * 1e7).toInt(), alt = altM.toFloat(),
                typeMask = PositionTargetMask.POSITION_ONLY, targetSystem = target.sysId, targetComponent = target.compId,
                coordinateFrame = MavFrameType.GLOBAL_RELATIVE_ALT_INT,
            ),
        )
        commands.recordUnacknowledged("FLY TO %.6f,%.6f @ %.0f m".format(point.lat, point.lon, altM), SetPositionTargetGlobalInt.ID, ok)
        log.info(LogCategory.COMMAND, "FLY TO %.7f, %.7f alt %.1f m rel: %s".format(point.lat, point.lon, altM, if (ok) "sent" else "NOT sent"))
        if (!ok) return "Not sent (no link)"
        flyTo = FlyToTarget(point, altM, clock.nowMs())
        return null
    }

    private suspend fun ensureGuided(): String? {
        if (vehicle.mode == CopterMode.GUIDED) return null
        val r = setMode(CopterMode.GUIDED, "GUIDED")
        return if (r.outcome == CommandOutcome.ACCEPTED) null else "GUIDED mode ${r.outcome}"
    }

    // ------------------------------------------------------------------ map mission planner
    val plannedWaypoints: StateFlow<List<LatLon>> = _planned.asStateFlow()
    fun addPlannedWaypoint(p: LatLon) { if (p.isValid) _planned.value = _planned.value + p }
    fun removeLastPlannedWaypoint() { _planned.value = _planned.value.dropLast(1) }
    fun clearPlannedWaypoints() { _planned.value = emptyList() }

    private fun plannedMission(s: AppSettings, v: VehicleState): List<MissionItem> =
        MissionPlanBuilder.build(v.home, v.homeAltMslM, _planned.value, s.missionPlan)

    /** Uploads the map-planned mission (heights from SYSTEM → Mission planning). */
    suspend fun uploadPlannedMission(): String? {
        val s = _settings.value
        val items = plannedMission(s, vehicle)
        if (items.isEmpty()) return "Tap the map to add waypoints first"
        if (_snapshot.value.health != LinkHealth.CONNECTED) return "Vehicle link not connected"
        val errors = MissionValidator.validate(items, vehicle.home, s.safety.geofenceRadiusM, s.safety.maxAltRelM)
            .filter { it.severity == com.skywatch360.gcs.missions.IssueSeverity.ERROR }
        if (errors.isNotEmpty()) return "Fix first: " + errors.first().message
        return if (missions.upload(target.sysId, target.compId, items)) null else missions.status.value.message
    }

    suspend fun downloadMission() {
        missions.download(target.sysId, target.compId)
    }

    suspend fun uploadMission(): Boolean {
        val st = missions.status.value
        return missions.upload(target.sysId, target.compId, st.items)
    }
}
