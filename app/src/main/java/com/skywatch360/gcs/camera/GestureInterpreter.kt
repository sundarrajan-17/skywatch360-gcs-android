package com.skywatch360.gcs.camera

import com.skywatch360.gcs.settings.GestureConfig
import kotlin.math.abs
import kotlin.math.hypot
import kotlin.math.sign

sealed interface GestureIntent {
    data class Rate(val panDps: Double, val tiltDps: Double) : GestureIntent
    data object StopMotion : GestureIntent
    data class ZoomStart(val direction: ZoomDirection) : GestureIntent
    data object ZoomStop : GestureIntent
    data class Tap(val x: Float, val y: Float) : GestureIntent
}

/**
 * Platform-independent gesture logic for the video surface, so it can be unit tested.
 *
 * One pointer acts as a virtual joystick: the rate is proportional to the displacement from the
 * press point (minus a dead band), clamped to [GestureConfig.maxRateDps], so a single large jump
 * cannot produce an excessive command. Two pointers moving vertically zoom. Mouse wheel pulses
 * zoom. A press that never leaves [GestureConfig.tapSlopPx] and is short is a tap.
 *
 * Screen y grows downward; dragging up gives positive tilt unless [GestureConfig.invertTilt].
 */
class GestureInterpreter(var config: GestureConfig) {
    private var downX = 0f
    private var downY = 0f
    private var downMs = 0L
    private var dragging = false
    private var moving = false
    private var multi = false
    private var twoFingerStartY = 0f
    private var zooming: ZoomDirection? = null
    private var active = false
    private var wheelZoomUntilMs = 0L
    private var wheelDirection: ZoomDirection? = null

    fun onDown(x: Float, y: Float, nowMs: Long): List<GestureIntent> {
        active = true
        downX = x; downY = y; downMs = nowMs
        dragging = false; moving = false; multi = false; zooming = null
        return emptyList()
    }

    /** [x],[y] is the primary pointer (or the centroid when [pointers] >= 2). */
    fun onMove(pointers: Int, x: Float, y: Float, nowMs: Long): List<GestureIntent> {
        if (!active) return emptyList()
        val out = mutableListOf<GestureIntent>()
        if (pointers >= 2) {
            if (!multi) {
                multi = true
                dragging = true
                twoFingerStartY = y
                if (moving) {
                    moving = false
                    out += GestureIntent.StopMotion
                }
            }
            val dy = y - twoFingerStartY
            val dir = when {
                dy < -config.twoFingerZoomThresholdPx -> ZoomDirection.IN
                dy > config.twoFingerZoomThresholdPx -> ZoomDirection.OUT
                else -> null
            }
            if (dir != zooming) {
                if (zooming != null) out += GestureIntent.ZoomStop
                if (dir != null) out += GestureIntent.ZoomStart(dir)
                zooming = dir
            }
            return out
        }
        if (multi) return out // a lifted finger during a zoom gesture does not start a pan
        val dx = x - downX
        val dy = y - downY
        if (!dragging && hypot(dx, dy) > config.tapSlopPx) dragging = true
        if (!dragging) return out
        val pan = axisRate(dx, config.panSensitivity)
        var tilt = axisRate(-dy, config.tiltSensitivity)
        if (config.invertTilt) tilt = -tilt
        if (pan == 0.0 && tilt == 0.0) {
            if (moving) {
                moving = false
                out += GestureIntent.StopMotion
            }
        } else {
            moving = true
            out += GestureIntent.Rate(pan, tilt)
        }
        return out
    }

    fun onUp(x: Float, y: Float, nowMs: Long): List<GestureIntent> {
        if (!active) return emptyList()
        val out = end()
        if (!dragging && !multi && nowMs - downMs < TAP_MAX_MS && config.tapSelectsTarget) out += GestureIntent.Tap(x, y)
        return out
    }

    /** Pointer cancelled, focus lost, app backgrounded or screen left: always stop. */
    fun onCancel(): List<GestureIntent> {
        if (active) end()
        wheelDirection = null
        return listOf(GestureIntent.StopMotion, GestureIntent.ZoomStop)
    }

    /** Mouse wheel. [deltaY] < 0 is wheel-up (away from user) in Compose; that zooms in. */
    fun onScroll(deltaY: Float, nowMs: Long): List<GestureIntent> {
        if (deltaY == 0f) return emptyList()
        var dir = if (deltaY.sign < 0) ZoomDirection.IN else ZoomDirection.OUT
        if (config.invertWheel) dir = if (dir == ZoomDirection.IN) ZoomDirection.OUT else ZoomDirection.IN
        val out = mutableListOf<GestureIntent>()
        if (wheelDirection != dir) {
            if (wheelDirection != null) out += GestureIntent.ZoomStop
            out += GestureIntent.ZoomStart(dir)
            wheelDirection = dir
        }
        wheelZoomUntilMs = nowMs + config.wheelPulseMs
        return out
    }

    /** Ends a wheel zoom pulse once no wheel event arrived for [GestureConfig.wheelPulseMs]. */
    fun onTick(nowMs: Long): List<GestureIntent> {
        if (wheelDirection != null && nowMs >= wheelZoomUntilMs) {
            wheelDirection = null
            return listOf(GestureIntent.ZoomStop)
        }
        return emptyList()
    }

    private fun end(): MutableList<GestureIntent> {
        val out = mutableListOf<GestureIntent>()
        if (moving) out += GestureIntent.StopMotion
        if (zooming != null) out += GestureIntent.ZoomStop
        active = false
        moving = false
        zooming = null
        return out
    }

    private fun axisRate(disp: Float, sensitivity: Double): Double {
        val beyond = abs(disp) - config.deadbandPx
        if (beyond <= 0f) return 0.0
        return (sign(disp) * beyond * sensitivity).coerceIn(-config.maxRateDps, config.maxRateDps)
    }

    companion object {
        const val TAP_MAX_MS = 300L
    }
}
