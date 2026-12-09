package com.skywatch360.gcs.camera

import kotlin.math.abs

/**
 * Rate-limits and coalesces camera commands. Only the latest Rate is kept; a Rate equal to the
 * last one sent is suppressed unless [keepaliveMs] has passed. Stop commands discard any queued
 * Rate and are released immediately, bypassing the rate limit. Discrete commands are FIFO.
 *
 * It also remembers whether a motion or zoom command went out without its stop yet, so a
 * precautionary stop (screen left, dialog opened) is only sent when something is moving: on
 * Viewpro a gimbal "rate 0" frame cancels the camera's own tracker.
 */
class CameraCommandQueue(
    private val minIntervalMs: Long = 100,
    private val keepaliveMs: Long = 500,
    private val rateEpsilonDps: Double = 0.25,
) {
    private var pendingRate: CameraCommand.Rate? = null
    private val pendingStops = ArrayDeque<CameraCommand>()
    private val discrete = ArrayDeque<CameraCommand>()
    private var lastSentRate: CameraCommand.Rate? = null
    private var lastRateSentMs = Long.MIN_VALUE / 2
    private var lastSendMs = Long.MIN_VALUE / 2
    private var motionOutstanding = false
    private var zoomOutstanding = false

    @Synchronized
    fun offer(cmd: CameraCommand) {
        when {
            cmd is CameraCommand.Rate -> pendingRate = cmd
            cmd == CameraCommand.StopMotion -> {
                pendingRate = null
                if (CameraCommand.StopMotion !in pendingStops) pendingStops.addLast(cmd)
            }
            cmd == CameraCommand.ZoomStop -> {
                discrete.removeAll { it is CameraCommand.Zoom }
                if (CameraCommand.ZoomStop !in pendingStops) pendingStops.addLast(cmd)
            }
            else -> discrete.addLast(cmd)
        }
    }

    /** Returns the next command to transmit now, or null. */
    @Synchronized
    fun poll(nowMs: Long): CameraCommand? {
        pendingStops.removeFirstOrNull()?.let {
            if (it == CameraCommand.StopMotion) {
                lastSentRate = null
                motionOutstanding = false
            } else {
                zoomOutstanding = false
            }
            lastSendMs = nowMs
            return it
        }
        if (nowMs - lastSendMs < minIntervalMs) return null
        discrete.removeFirstOrNull()?.let {
            if (it is CameraCommand.Zoom) zoomOutstanding = true
            lastSendMs = nowMs
            return it
        }
        val rate = pendingRate ?: lastSentRate?.takeIf { nowMs - lastRateSentMs >= keepaliveMs }
        if (rate != null) {
            val prev = lastSentRate
            val same = prev != null && abs(prev.panDps - rate.panDps) < rateEpsilonDps && abs(prev.tiltDps - rate.tiltDps) < rateEpsilonDps
            pendingRate = null
            if (same && nowMs - lastRateSentMs < keepaliveMs) return null
            lastSentRate = rate
            motionOutstanding = true
            lastRateSentMs = nowMs
            lastSendMs = nowMs
            return rate
        }
        return null
    }

    /**
     * Drops motion/zoom that has not been sent yet, then queues StopMotion / ZoomStop for whatever
     * was sent and not stopped; with [force] both stops are always queued.
     */
    @Synchronized
    fun stopMotion(force: Boolean) {
        pendingRate = null
        discrete.removeAll { it is CameraCommand.Zoom || it is CameraCommand.DigitalZoom }
        if (force || motionOutstanding || lastSentRate != null) offer(CameraCommand.StopMotion)
        if (force || zoomOutstanding) offer(CameraCommand.ZoomStop)
    }

    /** Removes queued gimbal motion that has not been sent (used before starting a track). */
    @Synchronized
    fun dropPendingMotion() {
        pendingRate = null
    }

    @Synchronized
    fun clearMotion() {
        pendingRate = null
        lastSentRate = null
    }
}

enum class ControlAuthority(val label: String) { IDLE("IDLE"), MANUAL("MANUAL"), AUTO_TRACK("AUTO TRACK") }

/**
 * Arbitrates gimbal authority. Manual input always wins and suppresses automatic tracking
 * commands for [holdoffMs] after the last manual input.
 */
class AuthorityArbiter(private var holdoffMs: Long) {
    var authority = ControlAuthority.IDLE
        private set
    private var lastManualMs = Long.MIN_VALUE / 2

    fun setHoldoff(ms: Long) {
        holdoffMs = ms
    }

    fun manual(nowMs: Long) {
        authority = ControlAuthority.MANUAL
        lastManualMs = nowMs
    }

    /** Returns true if an automatic command may be issued now. */
    fun requestAuto(nowMs: Long): Boolean {
        if (authority == ControlAuthority.MANUAL && nowMs - lastManualMs < holdoffMs) return false
        authority = ControlAuthority.AUTO_TRACK
        return true
    }

    fun release(nowMs: Long) {
        if (authority == ControlAuthority.MANUAL) lastManualMs = nowMs
    }

    fun tick(nowMs: Long) {
        if (authority == ControlAuthority.MANUAL && nowMs - lastManualMs >= holdoffMs) authority = ControlAuthority.IDLE
    }
}
