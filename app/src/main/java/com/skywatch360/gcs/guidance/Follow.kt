package com.skywatch360.gcs.guidance

import com.skywatch360.gcs.core.Geo
import com.skywatch360.gcs.core.LatLon
import com.skywatch360.gcs.safety.GateResult
import com.skywatch360.gcs.settings.FollowConfig
import com.skywatch360.gcs.settings.FollowDirection

/** The point the aircraft is asked to fly to. Always distinct from the target coordinate itself. */
data class FollowPoint(
    val position: LatLon,
    val altRelM: Double,
    val bearingFromTargetDeg: Double,
    val separationM: Double,
)

object FollowPointCalculator {
    /**
     * BEHIND_ALONG_LINE_OF_SIGHT keeps the aircraft on its current side of the target at the
     * configured separation; FIXED_BEARING places it on a fixed true bearing from the target.
     * Falls back to the fixed bearing when the aircraft is (almost) over the target.
     */
    fun compute(target: LatLon, aircraft: LatLon?, cfg: FollowConfig): FollowPoint? {
        if (!target.isValid || cfg.separationM < 0) return null
        val bearing = when {
            cfg.direction == FollowDirection.FIXED_BEARING -> cfg.fixedBearingDeg
            aircraft == null || !aircraft.isValid || Geo.distanceM(target, aircraft) < 1.0 -> cfg.fixedBearingDeg
            else -> Geo.bearingDeg(target, aircraft)
        }
        val p = Geo.destination(target, Geo.normalizeDeg(bearing), cfg.separationM)
        return FollowPoint(p, cfg.altitudeRelM, Geo.normalizeDeg(bearing), cfg.separationM)
    }
}

enum class FollowState(val label: String, val engaged: Boolean) {
    CAMERA_DISCONNECTED("CAMERA DISCONNECTED", false),
    WAITING_FOR_COORDINATES("WAITING FOR COORDINATES", false),
    TARGET_AVAILABLE("TARGET AVAILABLE · NOT READY", false),
    FOLLOW_READY("FOLLOW READY", false),
    FOLLOW_ACTIVE("FOLLOW ACTIVE", true),
    FOLLOW_SUSPENDED("FOLLOW SUSPENDED", false),
    FOLLOW_STOPPED("FOLLOW STOPPED", false),
    FAULT("FAULT", false),
}

data class FollowTransition(val from: FollowState, val to: FollowState, val reason: String)

/**
 * Follow state machine. SUSPENDED, STOPPED and FAULT are latched: they never return to ACTIVE
 * on their own (e.g. after a link recovers). Re-engaging always needs [requestEnable], which is
 * only granted when every gate passes at that moment.
 */
class FollowStateMachine {
    var state: FollowState = FollowState.CAMERA_DISCONNECTED
        private set
    var reason: String = ""
        private set

    fun update(gates: List<GateResult>, cameraConnected: Boolean, targetUsable: Boolean): FollowTransition? {
        val failing = gates.filter { !it.passed && it.critical }
        val next: FollowState = when (state) {
            FollowState.FOLLOW_ACTIVE -> if (failing.isEmpty()) FollowState.FOLLOW_ACTIVE else FollowState.FOLLOW_SUSPENDED
            FollowState.FOLLOW_SUSPENDED, FollowState.FOLLOW_STOPPED, FollowState.FAULT -> state
            else -> passive(failing, cameraConnected, targetUsable)
        }
        return move(next, if (next == FollowState.FOLLOW_SUSPENDED && state == FollowState.FOLLOW_ACTIVE) failing.joinToString { it.label } else reason)
    }

    /** Operator confirmation. Returns the reason for refusal, or null on success. */
    fun requestEnable(gates: List<GateResult>): String? {
        if (state == FollowState.FAULT) return "Clear the fault first"
        if (state == FollowState.FOLLOW_ACTIVE) return "Already active"
        val failing = gates.filter { !it.passed && it.critical }
        if (failing.isNotEmpty()) return "Blocked: " + failing.joinToString { it.label }
        move(FollowState.FOLLOW_ACTIVE, "operator enabled")
        return null
    }

    fun stop(reason: String): FollowTransition? = move(FollowState.FOLLOW_STOPPED, reason)

    fun fault(reason: String): FollowTransition? = move(FollowState.FAULT, reason)

    /** Operator acknowledges a latched state; the machine re-evaluates passively (never to ACTIVE). */
    fun acknowledge(gates: List<GateResult>, cameraConnected: Boolean, targetUsable: Boolean): FollowTransition? {
        if (state == FollowState.FOLLOW_ACTIVE) return null
        val failing = gates.filter { !it.passed && it.critical }
        return move(passive(failing, cameraConnected, targetUsable), "acknowledged")
    }

    private fun passive(failing: List<GateResult>, cameraConnected: Boolean, targetUsable: Boolean) = when {
        !cameraConnected -> FollowState.CAMERA_DISCONNECTED
        !targetUsable -> FollowState.WAITING_FOR_COORDINATES
        failing.isNotEmpty() -> FollowState.TARGET_AVAILABLE
        else -> FollowState.FOLLOW_READY
    }

    private fun move(next: FollowState, why: String): FollowTransition? {
        if (next == state) return null
        val t = FollowTransition(state, next, why)
        state = next
        reason = why
        return t
    }
}
