package com.skywatch360.gcs.camera

import com.skywatch360.gcs.logging.EventLog
import com.skywatch360.gcs.logging.LogCategory
import com.skywatch360.gcs.settings.GestureConfig
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlin.math.abs
import kotlin.math.hypot

/** How the operator marks the object: tap a point, or drag a box around it. */
enum class TrackMethod(val label: String) { POINT("POINT"), BOX("BOX") }

/** Sensor for the camera's tracker. AUTO = the sensor shown as the main image. */
enum class TrackSourceChoice(val label: String) { AUTO("AUTO"), EO("EO"), IR("IR") }

/** What the GCS has done; whether the camera actually tracks comes only from its status frames. */
enum class TrackRequest { NONE, QUEUED, START_SENT, STOP_SENT, SEND_FAILED }

data class TrackingUi(
    /** Next tap (POINT) or drag (BOX) on the video starts tracking instead of moving the gimbal. */
    val armed: TrackMethod? = null,
    val sourceChoice: TrackSourceChoice = TrackSourceChoice.AUTO,
    /** Sensor used for the last start/stop command. */
    val source: TrackSource? = null,
    val request: TrackRequest = TrackRequest.NONE,
    val requestMs: Long = 0,
    /** The last tracking request was STOP (cleared by a new start). */
    val stopping: Boolean = false,
    /** Normalised box (left, top, right, bottom in 0..1 of the image) being drawn or last sent. */
    val box: List<Float>? = null,
    /** Normalised point last sent. */
    val point: Pair<Float, Float>? = null,
    val hint: String = "",
)

data class CameraUiState(
    val authority: ControlAuthority = ControlAuthority.IDLE,
    val lastCommand: String = "",
    val lastCommandOk: Boolean? = null,
    val lastAck: String = "",
    val requestedZoom: ZoomDirection? = null,
    /** Last commanded (not camera-confirmed) video mode and recording state. */
    val requestedVideoMode: VideoMode? = null,
    val recordingRequested: Boolean? = null,
    val commandsSent: Long = 0,
    val commandsFailed: Long = 0,
    val tracking: TrackingUi = TrackingUi(),
)

/** Size of the video surface and the aspect ratio of the picture shown in it (letterboxed). */
data class VideoViewport(val widthPx: Float, val heightPx: Float, val aspect: Float = 16f / 9f)

object VideoGeometry {
    /** Maps a surface position to 0..1 image coordinates; null when it is on a letterbox bar. */
    fun normalize(x: Float, y: Float, vp: VideoViewport, clamp: Boolean = false): Pair<Float, Float>? {
        if (vp.widthPx <= 0f || vp.heightPx <= 0f) return null
        val surfaceAspect = vp.widthPx / vp.heightPx
        val cw = if (surfaceAspect > vp.aspect) vp.heightPx * vp.aspect else vp.widthPx
        val ch = if (surfaceAspect > vp.aspect) vp.heightPx else vp.widthPx / vp.aspect
        var nx = (x - (vp.widthPx - cw) / 2f) / cw
        var ny = (y - (vp.heightPx - ch) / 2f) / ch
        if (clamp) {
            nx = nx.coerceIn(0f, 1f); ny = ny.coerceIn(0f, 1f)
        } else if (nx !in 0f..1f || ny !in 0f..1f) {
            return null
        }
        return nx to ny
    }
}

/**
 * Owns the camera command queue and the gesture interpreter. UI code only forwards raw pointer
 * events; this class turns them into rate-limited commands and guarantees stop behaviour.
 */
class CameraController(
    private val scope: CoroutineScope,
    private val log: EventLog,
    private val nowMs: () -> Long,
    gestureConfig: GestureConfig,
) {
    @Volatile var client: ViewproCameraClient? = null
    val gestures = GestureInterpreter(gestureConfig)
    private val queue = CameraCommandQueue()
    private val arbiter = AuthorityArbiter(gestureConfig.manualHoldoffMs)
    private val _ui = MutableStateFlow(CameraUiState())
    val ui: StateFlow<CameraUiState> = _ui.asStateFlow()
    private var pump: Job? = null
    private var ackJob: Job? = null

    /** Video surface geometry, set by the UI; needed to turn touches into image coordinates. */
    @Volatile var viewport: VideoViewport? = null
    private var trackDown: Pair<Float, Float>? = null

    fun attach(c: ViewproCameraClient) {
        client = c
        ackJob?.cancel()
        ackJob = scope.launch {
            c.events.collect { ev ->
                if (ev is CameraEvent.Ack) _ui.value = _ui.value.copy(lastAck = (if (ev.ok) "ACK " else "NAK ") + ev.command + " " + ev.detail)
            }
        }
        if (pump == null) {
            pump = scope.launch {
                while (isActive) {
                    val now = nowMs()
                    handle(gestures.onTick(now), manual = true)
                    arbiter.tick(now)
                    queue.poll(now)?.let { transmit(it) }
                    if (_ui.value.authority != arbiter.authority) _ui.value = _ui.value.copy(authority = arbiter.authority)
                    delay(20)
                }
            }
        }
    }

    fun updateGestureConfig(c: GestureConfig) {
        gestures.config = c
        arbiter.setHoldoff(c.manualHoldoffMs)
    }

    // --- Raw input from the video surface ------------------------------------------------
    fun pointerDown(x: Float, y: Float) {
        val armed = _ui.value.tracking.armed
        if (armed != null) {
            trackDown = x to y
            return
        }
        handle(gestures.onDown(x, y, nowMs()), manual = true)
    }

    fun pointerMove(pointers: Int, x: Float, y: Float) {
        val d = trackDown
        if (d != null) {
            if (_ui.value.tracking.armed == TrackMethod.BOX) setTracking { it.copy(box = boxOf(d, x to y)) }
            return
        }
        handle(gestures.onMove(pointers, x, y, nowMs()), manual = true)
    }

    fun pointerUp(x: Float, y: Float) {
        val d = trackDown
        if (d != null) {
            trackDown = null
            finishTrackGesture(d, x, y)
            return
        }
        handle(gestures.onUp(x, y, nowMs()), manual = true)
        arbiter.release(nowMs())
    }

    fun pointerCancel() {
        if (trackDown != null) {
            trackDown = null
            setTracking { it.copy(box = null) }
            return
        }
        handle(gestures.onCancel(), manual = true)
    }

    fun wheel(deltaY: Float) = handle(gestures.onScroll(deltaY, nowMs()), manual = true)

    // --- Buttons ---------------------------------------------------------------------------
    fun zoomButton(direction: ZoomDirection?) = submitManual(if (direction == null) CameraCommand.ZoomStop else CameraCommand.Zoom(direction))
    fun submitManual(cmd: CameraCommand) {
        if (cmd is CameraCommand.StopTracking) {
            stopTracking()
            return
        }
        arbiter.manual(nowMs())
        queue.offer(cmd)
        if (cmd is CameraCommand.Zoom) _ui.value = _ui.value.copy(requestedZoom = cmd.direction)
        if (cmd == CameraCommand.ZoomStop) _ui.value = _ui.value.copy(requestedZoom = null)
        if (cmd is CameraCommand.SetVideoMode) _ui.value = _ui.value.copy(requestedVideoMode = cmd.mode)
        if (cmd is CameraCommand.Recording) _ui.value = _ui.value.copy(recordingRequested = cmd.start)
    }

    fun supports(cmd: CameraCommand): Boolean = client?.protocol?.capabilities?.supports(cmd) ?: false

    /** For a future automatic tracker. Ignored while the operator holds authority. */
    fun submitAuto(cmd: CameraCommand): Boolean {
        if (!arbiter.requestAuto(nowMs())) return false
        queue.offer(cmd)
        return true
    }

    /**
     * Stops gimbal motion and zoom. [operator] = the STOP button: both stops are always sent.
     * Otherwise (screen left, app paused, a dialog took focus) stops are sent only for motion
     * this GCS started, so an idle gimbal — or one the camera is tracking with — is left alone.
     */
    fun stopAll(reason: String, operator: Boolean = false) {
        gestures.onCancel()
        if (trackDown != null) {
            trackDown = null
            setTracking { it.copy(box = null) }
        }
        queue.stopMotion(force = operator)
        _ui.value = _ui.value.copy(requestedZoom = null)
        log.info(LogCategory.CAMERA, "Camera stop: $reason")
    }

    // --- Tracking ----------------------------------------------------------------------------
    /** Arms (or with null disarms) tracking for the next tap/drag on the video. */
    fun armTracking(method: TrackMethod?) {
        val hint = when (method) {
            TrackMethod.POINT -> "Tap the object on the video"
            TrackMethod.BOX -> "Drag a box around the object on the video"
            null -> ""
        }
        setTracking { it.copy(armed = method, box = null, hint = hint) }
    }

    fun setTrackSource(choice: TrackSourceChoice) = setTracking { it.copy(sourceChoice = choice) }

    /** Sensor for a new track: the operator's choice, else the reported main image, else the requested one. */
    fun resolveTrackSource(): TrackSource = when (_ui.value.tracking.sourceChoice) {
        TrackSourceChoice.EO -> TrackSource.EO
        TrackSourceChoice.IR -> TrackSource.IR
        TrackSourceChoice.AUTO -> {
            val reported = client?.status?.value?.takeIf { it.reported }?.mainIsIr
            val requested = _ui.value.requestedVideoMode?.name?.startsWith("IR")
            if (reported ?: requested ?: false) TrackSource.IR else TrackSource.EO
        }
    }

    /** Starts tracking the object at image point [nx],[ny] (0..1). Returns false if refused. */
    fun startTrackingAt(nx: Float, ny: Float): Boolean = startTracking(
        listOf(CameraCommand.TrackAt(TrackPoint.fromNormalized(nx, ny))),
    ) { it.copy(point = nx to ny, box = null) }

    /** Starts tracking the object inside the image box (0..1 coordinates). Returns false if refused. */
    fun startTrackingBox(l: Float, t: Float, r: Float, b: Float): Boolean = startTracking(
        listOf(CameraCommand.TrackBox(TrackPoint.fromNormalized(l, t), TrackPoint.fromNormalized(r, b))),
    ) { it.copy(box = listOf(l, t, r, b), point = null) }

    fun stopTracking() {
        val src = _ui.value.tracking.source ?: resolveTrackSource()
        trackDown = null
        queue.offer(CameraCommand.StopTracking(src))
        setTracking { it.copy(armed = null, request = TrackRequest.QUEUED, requestMs = nowMs(), box = null, point = null, hint = "", stopping = true) }
        log.info(LogCategory.CAMERA, "Tracking STOP requested (${src.label})")
    }

    private fun startTracking(target: List<CameraCommand>, mark: (TrackingUi) -> TrackingUi): Boolean {
        val c = client
        val refusal = when {
            c == null || !c.protocol.capabilities.supports(CameraCommand.StartTracking(TrackSource.EO)) -> "camera protocol has no tracking command"
            c.state.value != CameraLinkState.CONNECTED -> "camera not connected"
            else -> null
        }
        if (refusal != null) {
            setTracking { it.copy(armed = null, box = null, request = TrackRequest.SEND_FAILED, requestMs = nowMs(), hint = "Tracking not started: $refusal") }
            log.warn(LogCategory.CAMERA, "Tracking not started: $refusal")
            return false
        }
        val src = resolveTrackSource()
        // A queued gimbal rate sent after the start would take the gimbal away from the tracker.
        queue.dropPendingMotion()
        // AUTO: only the coordinate frame (the operator's proven reference); the camera tracks on
        // the image it is showing. An explicit EO/IR choice first sends E1 "start" with that source
        // (ArduPilot AP_Mount_Viewpro sequence).
        if (_ui.value.tracking.sourceChoice != TrackSourceChoice.AUTO) queue.offer(CameraCommand.StartTracking(src))
        target.forEach(queue::offer)
        setTracking { mark(it.copy(armed = null, source = src, request = TrackRequest.QUEUED, requestMs = nowMs(), hint = "", stopping = false)) }
        log.info(LogCategory.CAMERA, "Tracking START requested (${src.label}): ${target.joinToString()}")
        return true
    }

    private fun finishTrackGesture(down: Pair<Float, Float>, x: Float, y: Float) {
        val vp = viewport
        when (_ui.value.tracking.armed) {
            TrackMethod.POINT -> {
                if (hypot(x - down.first, y - down.second) > gestures.config.tapSlopPx) {
                    setTracking { it.copy(hint = "Tap (do not drag) the object to track") }
                    return
                }
                val n = vp?.let { VideoGeometry.normalize(x, y, it) }
                if (n == null) setTracking { it.copy(hint = "Tap inside the video picture") } else startTrackingAt(n.first, n.second)
            }
            TrackMethod.BOX -> {
                val b = boxOf(down, x to y)
                if (b == null || b[2] - b[0] < MIN_BOX || b[3] - b[1] < MIN_BOX) {
                    setTracking { it.copy(box = null, hint = "Drag a larger box around the object") }
                } else {
                    startTrackingBox(b[0], b[1], b[2], b[3])
                }
            }
            null -> Unit
        }
    }

    private fun boxOf(a: Pair<Float, Float>, b: Pair<Float, Float>): List<Float>? {
        val vp = viewport ?: return null
        val p = VideoGeometry.normalize(a.first, a.second, vp, clamp = true) ?: return null
        val q = VideoGeometry.normalize(b.first, b.second, vp, clamp = true) ?: return null
        return listOf(minOf(p.first, q.first), minOf(p.second, q.second), maxOf(p.first, q.first), maxOf(p.second, q.second))
    }

    private fun setTracking(f: (TrackingUi) -> TrackingUi) {
        synchronized(_ui) { _ui.value = _ui.value.copy(tracking = f(_ui.value.tracking)) }
    }

    private fun handle(intents: List<GestureIntent>, manual: Boolean) {
        for (i in intents) {
            when (i) {
                is GestureIntent.Rate -> {
                    if (manual) arbiter.manual(nowMs())
                    queue.offer(CameraCommand.Rate(i.panDps, i.tiltDps))
                }
                GestureIntent.StopMotion -> queue.offer(CameraCommand.StopMotion)
                is GestureIntent.ZoomStart -> submitManual(CameraCommand.Zoom(i.direction))
                GestureIntent.ZoomStop -> submitManual(CameraCommand.ZoomStop)
                // Only produced when "tap on video starts point tracking" is enabled.
                is GestureIntent.Tap -> viewport?.let { VideoGeometry.normalize(i.x, i.y, it) }?.let { startTrackingAt(it.first, it.second) }
            }
        }
    }

    private suspend fun transmit(cmd: CameraCommand) {
        val c = client
        val ok = c?.send(cmd) ?: false
        _ui.value = _ui.value.copy(
            lastCommand = cmd.toString(),
            lastCommandOk = ok,
            commandsSent = _ui.value.commandsSent + if (ok) 1 else 0,
            commandsFailed = _ui.value.commandsFailed + if (ok) 0 else 1,
        )
        when (cmd) {
            is CameraCommand.StartTracking -> if (!ok) trackSendFailed(cmd)
            is CameraCommand.TrackAt, is CameraCommand.TrackBox ->
                if (ok) setTracking { it.copy(request = TrackRequest.START_SENT, requestMs = nowMs()) } else trackSendFailed(cmd)
            is CameraCommand.StopTracking ->
                if (ok) setTracking { it.copy(request = TrackRequest.STOP_SENT, requestMs = nowMs()) } else trackSendFailed(cmd)
            else -> Unit
        }
        if (!ok && cmd.isStop) log.warn(LogCategory.CAMERA, "Stop command could not be sent: $cmd")
    }

    private fun trackSendFailed(cmd: CameraCommand) {
        setTracking { it.copy(request = TrackRequest.SEND_FAILED, requestMs = nowMs(), hint = "Tracking command not sent (camera link)") }
        log.warn(LogCategory.CAMERA, "Tracking command could not be sent: $cmd")
    }

    private companion object {
        const val MIN_BOX = 0.02f
    }
}

/** Result of the operator's TRACK STOP, judged only from what the camera reports. */
enum class StopTrackState(val busy: Boolean) {
    IDLE(false), PENDING(true), CONFIRMED(false), NOT_CONFIRMED(false), NO_FEEDBACK(false), FAILED(false)
}

/**
 * TRACK STOP outcome. "Stopped" is reported only when a camera status received after the stop was
 * sent says STOPPED. While waiting (up to [timeoutMs]) the button is busy so the stop is not
 * sent repeatedly. Afterwards: still tracking -> NOT_CONFIRMED; no camera status -> NO_FEEDBACK;
 * not sent or camera control link down -> FAILED.
 */
fun stopTrackOutcome(t: TrackingUi, g: GimbalStatus, cameraConnected: Boolean, nowMs: Long, timeoutMs: Long = 3000): Pair<StopTrackState, String> {
    if (!t.stopping) return StopTrackState.IDLE to ""
    val fresh = g.reported && g.updatedMs >= t.requestMs
    return when {
        t.request == TrackRequest.SEND_FAILED -> StopTrackState.FAILED to "TRACK STOP FAILED · command not sent (camera control link)"
        t.request == TrackRequest.QUEUED && !cameraConnected -> StopTrackState.FAILED to "TRACK STOP FAILED · camera control link down"
        t.request == TrackRequest.QUEUED -> StopTrackState.PENDING to "TRACK STOP · sending…"
        t.request != TrackRequest.STOP_SENT -> StopTrackState.IDLE to ""
        fresh && g.tracking == TrackingStatus.STOPPED -> StopTrackState.CONFIRMED to "TRACKING STOPPED (camera confirmed)"
        nowMs - t.requestMs < timeoutMs && cameraConnected -> StopTrackState.PENDING to "TRACK STOP sent · waiting for camera"
        !cameraConnected -> StopTrackState.FAILED to "TRACK STOP sent · camera control link lost, not confirmed"
        fresh && g.tracking != null -> StopTrackState.NOT_CONFIRMED to "TRACK STOP NOT CONFIRMED · camera reports ${g.tracking.label}"
        else -> StopTrackState.NO_FEEDBACK to "TRACK STOP sent · camera gave no confirmation"
    }
}

/** Short operator-facing tracking state; camera status wins over what the GCS requested. */
fun trackingSummary(t: TrackingUi, g: GimbalStatus, cameraConnected: Boolean, nowMs: Long): Pair<String, Boolean?> {
    val reported = g.tracking.takeIf { g.reported }
    return when {
        !cameraConnected -> "TRACK · CAMERA DISCONNECTED" to false
        reported != null && (reported.active || t.request == TrackRequest.START_SENT || t.request == TrackRequest.STOP_SENT) ->
            "TRACK ${reported.label}${t.source?.let { " · ${it.label}" } ?: ""}" to (reported != TrackingStatus.LOST)
        t.request == TrackRequest.SEND_FAILED -> "TRACK · ${t.hint.ifBlank { "COMMAND NOT SENT" }}" to false
        t.request == TrackRequest.START_SENT && abs(nowMs - t.requestMs) > 2000 -> "TRACK START SENT · NO CAMERA STATUS" to null
        t.request == TrackRequest.START_SENT || t.request == TrackRequest.QUEUED -> "TRACK START SENT…" to null
        t.request == TrackRequest.STOP_SENT -> "TRACK STOP SENT" to null
        else -> "TRACK OFF" to null
    }
}
