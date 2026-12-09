package com.skywatch360.gcs.camera

import java.util.Locale

enum class ZoomDirection { IN, OUT }

/** Video source / thermal palette. PIP = picture-in-picture, first source is the main image. */
enum class VideoMode(val label: String) {
    EO("EO"),
    IR_WHITE("IR WHITE-HOT"),
    IR_BLACK("IR BLACK-HOT"),
    IR_PSEUDO("IR PSEUDO"),
    EO_IR_WHITE("EO+IR WHITE"),
    IR_EO_WHITE("IR+EO WHITE"),
    EO_IR_BLACK("EO+IR BLACK"),
    IR_EO_BLACK("IR+EO BLACK"),
    EO_IR_PSEUDO("EO+IR PSEUDO"),
    IR_EO_PSEUDO("IR+EO PSEUDO"),
}

/** Image sensor the camera's tracker works on (Viewpro E1 "source" field). */
enum class TrackSource(val code: Int, val label: String) { EO(0x01, "EO"), IR(0x02, "IR") }

/** Tracker state reported by the camera (Viewpro status frame, bits 3–4 of byte 22). */
enum class TrackingStatus(val label: String) {
    STOPPED("STOPPED"), SEARCHING("SEARCHING"), TRACKING("TRACKING"), LOST("TARGET LOST");

    val active: Boolean get() = this == SEARCHING || this == TRACKING
}

/**
 * Point in the video image for tracking: x −960 (left) … +960 (right), y −540 (top) … +540
 * (bottom), centre = 0,0 — the Viewpro E2 convention, independent of the stream resolution.
 */
data class TrackPoint(val x: Int, val y: Int) {
    companion object {
        const val HALF_W = 960
        const val HALF_H = 540

        /** [nx],[ny] in 0..1 of the displayed image (0 = left/top). */
        fun fromNormalized(nx: Float, ny: Float) = TrackPoint(
            ((nx.coerceIn(0f, 1f) - 0.5f) * 2f * HALF_W).toInt(),
            ((ny.coerceIn(0f, 1f) - 0.5f) * 2f * HALF_H).toInt(),
        )
    }
}

sealed interface CameraCommand {
    /** Continuous angular rate, degrees/second. Positive pan = right, positive tilt = up. */
    data class Rate(val panDps: Double, val tiltDps: Double) : CameraCommand
    data object StopMotion : CameraCommand
    data class Zoom(val direction: ZoomDirection) : CameraCommand
    data object ZoomStop : CameraCommand
    /** One digital-zoom step. */
    data class DigitalZoom(val direction: ZoomDirection) : CameraCommand
    data class SetVideoMode(val mode: VideoMode) : CameraCommand
    /** Return gimbal to its home (forward) position. */
    data object Center : CameraCommand
    data object TakePhoto : CameraCommand
    data class Recording(val start: Boolean) : CameraCommand
    /** Start the camera's tracker on [source]; followed by [TrackAt] or [TrackBox]. */
    data class StartTracking(val source: TrackSource) : CameraCommand
    /** Track the object at this image point. */
    data class TrackAt(val point: TrackPoint) : CameraCommand
    /** Track the object inside this image rectangle. */
    data class TrackBox(val topLeft: TrackPoint, val bottomRight: TrackPoint) : CameraCommand
    data class StopTracking(val source: TrackSource = TrackSource.EO) : CameraCommand
    data class Osd(val on: Boolean) : CameraCommand
    data class AiOsd(val on: Boolean) : CameraCommand
    data object RequestStatus : CameraCommand

    /** Commands that must never be delayed or coalesced away. */
    val isStop: Boolean get() = this is StopMotion || this is ZoomStop
}

data class CameraCapabilities(
    val panTiltRate: Boolean,
    val zoomContinuous: Boolean,
    val videoModeSwitch: Boolean,
    val center: Boolean,
    val statusFeedback: Boolean,
    val digitalZoom: Boolean = false,
    val photo: Boolean = false,
    val recording: Boolean = false,
    val tracking: Boolean = false,
    val osd: Boolean = false,
    val focus: Boolean = false,
) {
    fun supports(cmd: CameraCommand): Boolean = when (cmd) {
        is CameraCommand.Rate, CameraCommand.StopMotion -> panTiltRate
        is CameraCommand.Zoom, CameraCommand.ZoomStop -> zoomContinuous
        is CameraCommand.DigitalZoom -> digitalZoom
        is CameraCommand.SetVideoMode -> videoModeSwitch
        CameraCommand.Center -> center
        CameraCommand.TakePhoto -> photo
        is CameraCommand.Recording -> recording
        is CameraCommand.StopTracking, is CameraCommand.StartTracking, is CameraCommand.TrackAt, is CameraCommand.TrackBox -> tracking
        is CameraCommand.Osd, is CameraCommand.AiOsd -> osd
        CameraCommand.RequestStatus -> statusFeedback
    }

    companion object {
        val NONE = CameraCapabilities(false, false, false, false, false)
        val ALL = CameraCapabilities(true, true, true, true, true, true, true, true, true, true)
    }
}

/** Gimbal state as reported by the camera. [reported] is false when values are not from camera feedback. */
data class GimbalStatus(
    val panDeg: Double? = null,
    val tiltDeg: Double? = null,
    val zoomLevel: Double? = null,
    val videoMode: VideoMode? = null,
    val reported: Boolean = false,
    val updatedMs: Long = 0,
    /** Active image sensor as reported (Viewpro numbering: 1 EO, 2 IR, 3 EO+IR PIP, 4 IR+EO PIP, 5 fusion …). */
    val imageSensor: Int? = null,
    val tracking: TrackingStatus? = null,
    val recording: Boolean? = null,
) {
    val sensorLabel: String?
        get() = when (imageSensor) {
            null -> null
            1 -> "EO"
            2 -> "IR"
            3 -> "EO+IR PIP"
            4 -> "IR+EO PIP"
            5 -> "FUSION"
            6 -> "IR 13MM"
            7 -> "IR 52MM"
            else -> "SENSOR $imageSensor"
        }

    /** Sensor the tracker should use for the image currently shown as main. */
    val mainIsIr: Boolean? get() = imageSensor?.let { it == 2 || it == 4 || it == 6 || it == 7 }
}

sealed interface CameraEvent {
    data class Ack(val command: String, val ok: Boolean, val detail: String = "") : CameraEvent
    data class Status(val status: GimbalStatus) : CameraEvent
    /** A checksum-valid frame whose content is not decoded (no format documentation). */
    data class Frame(val frameId: Int, val length: Int) : CameraEvent
    data class Malformed(val raw: String) : CameraEvent
}

/**
 * Wire protocol adapter. Implementations must be based on verified documentation or captured
 * frames; [implemented] = false makes the client refuse to connect rather than send guessed bytes.
 */
interface CameraProtocol {
    val name: String
    val implemented: Boolean
    val isSimulation: Boolean
    val capabilities: CameraCapabilities
    fun encode(cmd: CameraCommand): ByteArray?
    /** Consumes bytes from the stream, returning decoded events. Keeps partial data internally. */
    fun decode(bytes: ByteArray, count: Int, nowMs: Long): List<CameraEvent>
    fun reset()
}

/**
 * SKYSIM-CAM/1 — an ASCII line protocol defined by this project for the Windows simulator.
 * It is NOT the Viewpro protocol and must never be pointed at real hardware.
 *
 *   GCS -> camera:  RATE <pan_dps> <tilt_dps> | STOP | ZOOM IN|OUT|STOP | DZOOM IN|OUT | MODE <VideoMode>
 *                   | CENTER | PHOTO | REC START|STOP | TRACK START|STOP EO|IR | TRACK POINT <x> <y>
 *                   | TRACK BOX <x1> <y1> <x2> <y2> | OSD ON|OFF | AIOSD ON|OFF | STATUS?
 *   camera -> GCS:  ACK <verb> | NAK <verb> <reason>
 *                   | STATUS pan=<deg> tilt=<deg> zoom=<x> mode=<VideoMode> [track=<TrackingStatus>]
 */
class SimCamProtocol : CameraProtocol {
    override val name = "SKYSIM-CAM/1"
    override val implemented = true
    override val isSimulation = true
    override val capabilities = CameraCapabilities.ALL
    private val line = StringBuilder()

    override fun encode(cmd: CameraCommand): ByteArray = when (cmd) {
        is CameraCommand.Rate -> String.format(Locale.US, "RATE %.2f %.2f", cmd.panDps, cmd.tiltDps)
        CameraCommand.StopMotion -> "STOP"
        is CameraCommand.Zoom -> "ZOOM ${cmd.direction.name}"
        CameraCommand.ZoomStop -> "ZOOM STOP"
        is CameraCommand.DigitalZoom -> "DZOOM ${cmd.direction.name}"
        is CameraCommand.SetVideoMode -> "MODE ${cmd.mode.name}"
        CameraCommand.Center -> "CENTER"
        CameraCommand.TakePhoto -> "PHOTO"
        is CameraCommand.Recording -> if (cmd.start) "REC START" else "REC STOP"
        is CameraCommand.StopTracking -> "TRACK STOP ${cmd.source.name}"
        is CameraCommand.StartTracking -> "TRACK START ${cmd.source.name}"
        is CameraCommand.TrackAt -> "TRACK POINT ${cmd.point.x} ${cmd.point.y}"
        is CameraCommand.TrackBox -> "TRACK BOX ${cmd.topLeft.x} ${cmd.topLeft.y} ${cmd.bottomRight.x} ${cmd.bottomRight.y}"
        is CameraCommand.Osd -> if (cmd.on) "OSD ON" else "OSD OFF"
        is CameraCommand.AiOsd -> if (cmd.on) "AIOSD ON" else "AIOSD OFF"
        CameraCommand.RequestStatus -> "STATUS?"
    }.plus("\n").toByteArray(Charsets.US_ASCII)

    override fun decode(bytes: ByteArray, count: Int, nowMs: Long): List<CameraEvent> {
        val out = mutableListOf<CameraEvent>()
        for (i in 0 until count) {
            val c = (bytes[i].toInt() and 0xFF).toChar()
            if (c == '\n') {
                parseLine(line.toString().trim(), nowMs)?.let { out += it }
                line.setLength(0)
            } else if (line.length < 512) {
                line.append(c)
            } else {
                out += CameraEvent.Malformed("line too long")
                line.setLength(0)
            }
        }
        return out
    }

    override fun reset() {
        line.setLength(0)
    }

    fun parseLine(l: String, nowMs: Long): CameraEvent? {
        if (l.isEmpty()) return null
        val parts = l.split(' ')
        return when (parts[0]) {
            "ACK" -> CameraEvent.Ack(parts.drop(1).joinToString(" "), true)
            "NAK" -> CameraEvent.Ack(parts.getOrElse(1) { "" }, false, parts.drop(2).joinToString(" "))
            "STATUS" -> {
                val kv = parts.drop(1).mapNotNull { p -> p.split('=').takeIf { it.size == 2 }?.let { it[0] to it[1] } }.toMap()
                val pan = kv["pan"]?.toDoubleOrNull()
                val tilt = kv["tilt"]?.toDoubleOrNull()
                val zoom = kv["zoom"]?.toDoubleOrNull()
                if (pan == null || tilt == null || zoom == null) {
                    CameraEvent.Malformed(l)
                } else {
                    CameraEvent.Status(
                        GimbalStatus(
                            pan, tilt, zoom, runCatching { VideoMode.valueOf(kv["mode"] ?: "") }.getOrNull(), true, nowMs,
                            tracking = kv["track"]?.let { t -> runCatching { TrackingStatus.valueOf(t) }.getOrNull() },
                        ),
                    )
                }
            }
            else -> CameraEvent.Malformed(l)
        }
    }
}
