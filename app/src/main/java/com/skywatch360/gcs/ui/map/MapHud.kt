package com.skywatch360.gcs.ui.map

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.drawscope.rotate
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.skywatch360.gcs.GcsSnapshot
import com.skywatch360.gcs.mavlink.CopterMode
import com.skywatch360.gcs.mavlink.GpsFix
import com.skywatch360.gcs.ui.theme.Sw
import com.skywatch360.gcs.vehicle.LinkHealth

/** HUD text, derived only from the live MAVLink telemetry in the snapshot. */
data class HudValues(
    val available: Boolean,
    val mode: String,
    val roll: String,
    val pitch: String,
    val heading: String,
    val altRel: String,
    val groundSpeed: String,
    val climb: String,
    val gps: String,
    val gpsOk: Boolean,
    /** Raw attitude for the horizon; null when unavailable. */
    val rollDeg: Double?,
    val pitchDeg: Double?,
)

const val HUD_UNAVAILABLE = "—"

/**
 * Values for the HUD. When the vehicle link is not CONNECTED (no link, stale telemetry, no
 * heartbeat) every value is shown as unavailable instead of the last value received; a value the
 * autopilot has not sent yet is also unavailable. Nothing is invented.
 */
fun hudValues(snap: GcsSnapshot): HudValues {
    val v = snap.vehicle
    if (snap.health != LinkHealth.CONNECTED) {
        val u = HUD_UNAVAILABLE
        return HudValues(false, u, u, u, u, u, u, u, u, false, null, null)
    }
    fun f(x: Double?, d: Int, unit: String) = x?.let { "%.${d}f".format(it) + unit } ?: HUD_UNAVAILABLE
    val fix = v.gpsFix
    return HudValues(
        available = true,
        mode = if (v.customMode == null) HUD_UNAVAILABLE else CopterMode.label(v.customMode),
        roll = f(v.rollDeg, 0, "°"),
        pitch = f(v.pitchDeg, 0, "°"),
        heading = v.headingDeg?.let { "%03d°".format(((Math.round(it) % 360) + 360) % 360) } ?: HUD_UNAVAILABLE,
        altRel = f(v.altRelM, 1, " m"),
        groundSpeed = f(v.groundSpeedMs, 1, " m/s"),
        climb = v.climbMs?.let { "%+.1f m/s".format(it) } ?: HUD_UNAVAILABLE,
        gps = fix?.let { GpsFix.label(it) + (v.satellites?.let { s -> " · $s sats" } ?: "") } ?: HUD_UNAVAILABLE,
        gpsOk = (fix ?: 0) >= 3,
        rollDeg = v.rollDeg,
        pitchDeg = v.pitchDeg,
    )
}

/**
 * Compact HUD for the map panel on HOME: a small attitude indicator plus flight values in a
 * translucent corner box. Tapping it folds it to a one-line chip so it can never hide map detail.
 */
@Composable
fun MapHud(snap: GcsSnapshot, modifier: Modifier = Modifier, compact: Boolean = false) {
    var folded by rememberSaveable { mutableStateOf(false) }
    val h = hudValues(snap)
    val fs = if (compact) 9.sp else 11.sp
    val box = modifier
        .clip(RoundedCornerShape(4.dp))
        .background(Color.Black.copy(alpha = 0.55f))
        .border(1.dp, Sw.Border.copy(alpha = 0.6f), RoundedCornerShape(4.dp))
        .clickable { folded = !folded }
        .padding(horizontal = 5.dp, vertical = 3.dp)
        .testTag("map_hud")
    if (folded) {
        Text(
            if (h.available) "HUD ${h.mode} · ${h.altRel} · ${h.heading}" else "HUD · NO LINK",
            color = if (h.available) Sw.Text else Sw.Warn, fontSize = fs, fontFamily = FontFamily.Monospace, modifier = box,
        )
        return
    }
    Row(box, horizontalArrangement = Arrangement.spacedBy(5.dp), verticalAlignment = Alignment.CenterVertically) {
        AttitudeBall(h.rollDeg, h.pitchDeg, if (compact) 34 else 48)
        Column {
            if (!h.available) {
                Text("TELEMETRY UNAVAILABLE", color = Sw.Warn, fontSize = fs, fontWeight = FontWeight.Bold, modifier = Modifier.testTag("hud_unavailable"))
                Text(snap.health.label, color = Sw.TextDim, fontSize = fs)
                return@Column
            }
            HudLine("MODE", h.mode, fs, Sw.Accent, "hud_mode")
            if (compact) {
                // Small PiP: 4 short lines so the HUD stays clear of the map legend.
                HudLine("R/P", "${h.roll}/${h.pitch} HDG ${h.heading}", fs)
                HudLine("ALT", "${h.altRel} GS ${h.groundSpeed}", fs, tag = "hud_alt")
                HudLine("VS", h.climb, fs)
                HudLine("GPS", h.gps, fs, if (h.gpsOk) Sw.Text else Sw.Critical)
            } else {
                HudLine("R/P", "${h.roll} / ${h.pitch}", fs)
                HudLine("HDG", h.heading, fs)
                HudLine("ALT", h.altRel, fs, tag = "hud_alt")
                HudLine("GS", h.groundSpeed, fs)
                HudLine("VS", h.climb, fs)
                HudLine("GPS", h.gps, fs, if (h.gpsOk) Sw.Text else Sw.Critical)
            }
        }
    }
}

@Composable
private fun HudLine(label: String, value: String, fs: androidx.compose.ui.unit.TextUnit, color: Color = Sw.Text, tag: String? = null) {
    Row(if (tag != null) Modifier.testTag(tag) else Modifier) {
        Text("$label ", color = Sw.TextDim, fontSize = fs, fontFamily = FontFamily.Monospace)
        Text(value, color = color, fontSize = fs, fontFamily = FontFamily.Monospace, fontWeight = FontWeight.SemiBold, maxLines = 1)
    }
}

/** Artificial horizon: sky/ground split rotated by roll and shifted by pitch. Grey when unavailable. */
@Composable
private fun AttitudeBall(rollDeg: Double?, pitchDeg: Double?, sizeDp: Int) {
    Canvas(Modifier.size(sizeDp.dp).clip(CircleShape).border(1.dp, Sw.Border, CircleShape)) {
        val c = center
        if (rollDeg == null || pitchDeg == null) {
            drawRect(Color(0xFF2A2F36))
            return@Canvas
        }
        // 1 px of shift per (radius / 45°) of pitch: ±45° fills the ball.
        val shift = (pitchDeg.coerceIn(-60.0, 60.0) / 45.0 * (size.minDimension / 2)).toFloat()
        rotate(-rollDeg.toFloat(), c) {
            drawRect(Color(0xFF2D6FB3), topLeft = Offset(-size.width, -size.height), size = androidx.compose.ui.geometry.Size(size.width * 3, size.height + c.y + shift))
            drawRect(Color(0xFF7A5230), topLeft = Offset(-size.width, c.y + shift), size = androidx.compose.ui.geometry.Size(size.width * 3, size.height * 2))
            drawLine(Color.White, Offset(-size.width, c.y + shift), Offset(size.width * 2, c.y + shift), strokeWidth = 1.5f)
        }
        // Fixed aircraft symbol.
        val w = size.width * 0.28f
        drawLine(Color.Yellow, Offset(c.x - w, c.y), Offset(c.x - w * 0.3f, c.y), strokeWidth = 2.5f)
        drawLine(Color.Yellow, Offset(c.x + w * 0.3f, c.y), Offset(c.x + w, c.y), strokeWidth = 2.5f)
        drawCircle(Color.Yellow, radius = 2f, center = c)
    }
}
