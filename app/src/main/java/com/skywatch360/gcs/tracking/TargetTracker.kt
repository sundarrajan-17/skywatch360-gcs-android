package com.skywatch360.gcs.tracking

import com.skywatch360.gcs.core.Geo
import com.skywatch360.gcs.core.LatLon
import com.skywatch360.gcs.mavlink.CameraFovStatus
import com.skywatch360.gcs.settings.TargetConfig

enum class TargetSourceType(val label: String) {
    CAMERA_FOV_STATUS("CAMERA_FOV_STATUS (image-centre ground intersection)"),
    CAMERA_TRACKER("Camera tracking interface"),
    VISUAL_TRACKER("Visual tracking engine"),
}

enum class TargetValidity(val label: String) {
    NONE("NO DATA"),
    VALID("VALID"),
    STALE("STALE"),
    NO_GROUND_INTERSECTION("NO GROUND INTERSECTION"),
    INVALID_RANGE("INVALID COORDINATES"),
    JUMP_PENDING("JUMP · AWAITING CONFIRMATION"),
}

data class TargetFix(
    val position: LatLon,
    val altMslM: Double?,
    val receivedMs: Long,
    val source: TargetSourceType,
    val sourceSysId: Int,
    val sourceCompId: Int,
    val hfovDeg: Double? = null,
    val vfovDeg: Double? = null,
    val camera: LatLon? = null,
)

data class TargetState(
    val lastValid: TargetFix? = null,
    val validity: TargetValidity = TargetValidity.NONE,
    val lastMessageMs: Long = 0,
    val updates: Long = 0,
    val rejected: Long = 0,
    val history: List<TargetFix> = emptyList(),
    val note: String = "",
    /** Only populated by a source that reports it; CAMERA_FOV_STATUS carries no confidence. */
    val confidence: Double? = null,
) {
    fun ageMs(nowMs: Long): Long? = lastValid?.let { nowMs - it.receivedMs }
    val isUsable: Boolean get() = validity == TargetValidity.VALID && lastValid != null
}

/**
 * Turns raw target reports into a validated target. CAMERA_FOV_STATUS image-centre coordinates
 * are degE7; INT32_MAX means the centre ray has no ground intersection. A fix implying an
 * impossible target speed is held until a second report confirms it.
 */
class TargetTracker(private var config: TargetConfig, private val historySize: Int = 300) {
    var state = TargetState()
        private set
    private var pendingJump: TargetFix? = null

    fun updateConfig(c: TargetConfig) {
        config = c
    }

    fun onCameraFov(msg: CameraFovStatus, sysId: Int, compId: Int, nowMs: Long): TargetState {
        if (msg.latImage == CameraFovStatus.INT32_UNKNOWN || msg.lonImage == CameraFovStatus.INT32_UNKNOWN) {
            return reject(TargetValidity.NO_GROUND_INTERSECTION, nowMs, "lat_image/lon_image = INT32_MAX")
        }
        val pos = LatLon(msg.latImage / 1e7, msg.lonImage / 1e7)
        if (!pos.isValid) return reject(TargetValidity.INVALID_RANGE, nowMs, "lat=${pos.lat} lon=${pos.lon}")
        val cam = if (msg.latCamera != CameraFovStatus.INT32_UNKNOWN && msg.lonCamera != CameraFovStatus.INT32_UNKNOWN) {
            LatLon(msg.latCamera / 1e7, msg.lonCamera / 1e7).takeIf { it.isValid }
        } else {
            null
        }
        val fix = TargetFix(
            position = pos,
            altMslM = msg.altImage.takeIf { it != CameraFovStatus.INT32_UNKNOWN }?.let { it / 1000.0 },
            receivedMs = nowMs,
            source = TargetSourceType.CAMERA_FOV_STATUS,
            sourceSysId = sysId,
            sourceCompId = compId,
            hfovDeg = msg.hfov.toDouble().takeIf { !it.isNaN() },
            vfovDeg = msg.vfov.toDouble().takeIf { !it.isNaN() },
            camera = cam,
        )
        return accept(fix, nowMs)
    }

    /** Entry point for future tracker sources (camera tracker or visual tracking engine). */
    fun onExternalFix(fix: TargetFix, confidence: Double?, nowMs: Long): TargetState =
        accept(fix, nowMs).also { state = state.copy(confidence = confidence) }

    private fun accept(fix: TargetFix, nowMs: Long): TargetState {
        val last = state.lastValid
        if (last != null) {
            val dtS = ((fix.receivedMs - last.receivedMs).coerceAtLeast(1)) / 1000.0
            val dist = Geo.distanceM(last.position, fix.position)
            if (dist > config.jumpConfirmDistanceM && dist / dtS > config.maxJumpSpeedMps) {
                val pj = pendingJump
                if (pj == null || Geo.distanceM(pj.position, fix.position) > config.jumpConfirmDistanceM) {
                    pendingJump = fix
                    return reject(TargetValidity.JUMP_PENDING, nowMs, "jump %.0f m (%.0f m/s)".format(dist, dist / dtS))
                }
            }
        }
        pendingJump = null
        state = state.copy(
            lastValid = fix,
            validity = TargetValidity.VALID,
            lastMessageMs = nowMs,
            updates = state.updates + 1,
            history = (state.history + fix).takeLast(historySize),
            note = "",
        )
        return state
    }

    private fun reject(v: TargetValidity, nowMs: Long, note: String): TargetState {
        state = state.copy(validity = v, lastMessageMs = nowMs, rejected = state.rejected + 1, note = note)
        return state
    }

    /** Ages the target. Call periodically. */
    fun tick(nowMs: Long): TargetState {
        val age = state.ageMs(nowMs)
        if (state.validity == TargetValidity.VALID && age != null && age > config.maxAgeMs) {
            state = state.copy(validity = TargetValidity.STALE, note = "no valid update for ${age} ms")
        }
        return state
    }
}
