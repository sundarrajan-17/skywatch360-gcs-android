package com.skywatch360.gcs.ui.screens

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.detectDragGestures
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.draw.clip
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.zIndex
import com.skywatch360.gcs.ui.components.outcomeColor
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.ui.Alignment
import com.skywatch360.gcs.core.Geo
import com.skywatch360.gcs.core.LatLon
import com.skywatch360.gcs.safety.ManualCommandChecks
import com.skywatch360.gcs.ui.components.AltitudeDialog
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.skywatch360.gcs.GcsSnapshot
import com.skywatch360.gcs.MainViewModel
import com.skywatch360.gcs.guidance.FollowState
import com.skywatch360.gcs.mavlink.CommandOutcome
import com.skywatch360.gcs.mavlink.CopterMode
import com.skywatch360.gcs.mavlink.GpsFix
import com.skywatch360.gcs.mavlink.MavCmd
import com.skywatch360.gcs.ui.components.ConfirmDialog
import com.skywatch360.gcs.ui.components.fmt
import com.skywatch360.gcs.ui.map.TacticalMap
import com.skywatch360.gcs.ui.map.MapHud
import com.skywatch360.gcs.ui.theme.Sw
import com.skywatch360.gcs.ui.video.VideoPanel
import com.skywatch360.gcs.vehicle.LinkHealth

private data class Pending(val title: String, val body: String, val label: String, val dismissLabel: String = "CANCEL", val action: () -> Unit)

fun GcsSnapshot.modeCommandPending(): Boolean =
    commands.any { it.command == MavCmd.DO_SET_MODE && it.outcome == CommandOutcome.REQUESTED }

/** Altitude prompt shown before TAKEOFF or FLY TO. */
private sealed interface AltAsk {
    data object Takeoff : AltAsk
    data class FlyTo(val point: LatLon) : AltAsk
}

/**
 * Home page (sketch layout): video fills the screen with a floating map picture-in-picture at the
 * bottom right, a live STATUS column on the right and the flight actions along the bottom.
 * The map PiP and the STATUS column fold away independently; the video takes the freed space.
 */
@Composable
fun FlightScreen(snap: GcsSnapshot, vm: MainViewModel) {
    var confirm by remember { mutableStateOf<Pending?>(null) }
    var altAsk by remember { mutableStateOf<AltAsk?>(null) }
    var statusOpen by rememberSaveable { mutableStateOf(true) }
    Column(Modifier.fillMaxSize().testTag("screen_home"), verticalArrangement = Arrangement.spacedBy(5.dp)) {
        BoxWithConstraints(Modifier.fillMaxWidth().weight(1f)) {
            val statusW = (maxWidth * 0.17f).coerceIn(150.dp, 230.dp)
            Row(Modifier.fillMaxSize(), horizontalArrangement = Arrangement.spacedBy(5.dp)) {
                VideoMapArea(snap, vm, Modifier.weight(1f).fillMaxHeight()) { altAsk = AltAsk.FlyTo(it) }
                if (statusOpen) {
                    StatusPanel(snap, Modifier.width(statusW).fillMaxHeight().testTag("status_panel")) { statusOpen = false }
                } else {
                    StatusRail(Modifier.width(22.dp).fillMaxHeight().testTag("status_restore")) { statusOpen = true }
                }
            }
        }
        ActionBar(snap, vm, onTakeoff = { altAsk = AltAsk.Takeoff }) { confirm = it }
    }
    confirm?.let { p ->
        ConfirmDialog(p.title, p.body, p.label, onConfirm = { p.action(); confirm = null }, onDismiss = { confirm = null }, dismissLabel = p.dismissLabel)
    }
    val s = snap.settings.safety
    val v = snap.vehicle
    when (val a = altAsk) {
        AltAsk.Takeoff -> AltitudeDialog(
            "Take off?",
            "The aircraft is switched to GUIDED (if needed) and climbs vertically to the altitude below. " +
                "Arm first and take off promptly: ArduPilot disarms automatically if it stays on the ground (DISARM_DELAY).",
            initialM = snap.settings.missionPlan.takeoffAltM, minM = ManualCommandChecks.MIN_TAKEOFF_ALT_M, maxM = s.maxAltRelM,
            confirmLabel = "TAKE OFF", onConfirm = { vm.takeoff(it); altAsk = null }, onDismiss = { altAsk = null },
        )
        is AltAsk.FlyTo -> {
            val dist = v.position?.let { Geo.distanceM(it, a.point) }
            val fromHome = v.home?.let { Geo.distanceM(it, a.point) }
            AltitudeDialog(
                "Fly to here?",
                "%.6f, %.6f".format(a.point.lat, a.point.lon) +
                    (dist?.let { " · %.0f m from aircraft".format(it) } ?: "") + (fromHome?.let { " · %.0f m from home".format(it) } ?: "") +
                    ".\nThe aircraft is switched to GUIDED (if needed) and flies straight to this point, then holds there. Check the path is clear of obstacles.",
                initialM = (v.altRelM?.takeIf { it > ManualCommandChecks.GROUND_ALT_M } ?: snap.settings.missionPlan.waypointAltM),
                minM = s.minAltRelM, maxM = s.maxAltRelM,
                confirmLabel = "FLY HERE", onConfirm = { vm.flyTo(a.point, it); altAsk = null }, onDismiss = { altAsk = null },
            )
        }
        null -> Unit
    }
}

/**
 * Video fills the area; the map floats as a picture-in-picture at the bottom right (resizable by
 * dragging its corner handle, collapsible, and swappable with the video). Both views keep the
 * same call site whatever the layout, so the video player and the map are never recreated.
 */
@Composable
private fun VideoMapArea(snap: GcsSnapshot, vm: MainViewModel, modifier: Modifier, onFlyTo: (LatLon) -> Unit) {
    var swapped by rememberSaveable { mutableStateOf(false) }
    var collapsed by rememberSaveable { mutableStateOf(false) }
    var pipFrac by rememberSaveable { mutableFloatStateOf(0.34f) }
    BoxWithConstraints(modifier.testTag("video_map_area")) {
        val density = LocalDensity.current
        val widthPx = with(density) { maxWidth.toPx() }
        val pipW = maxWidth * pipFrac
        val pipH = minOf(pipW * 0.62f, maxHeight * 0.62f)
        val gap = 6.dp
        val headerH = 20.dp
        val full = Modifier.fillMaxSize()
        val pip = if (collapsed) Modifier.align(Alignment.BottomEnd).size(0.dp)
        else Modifier.align(Alignment.BottomEnd).padding(end = gap, bottom = gap).size(pipW, pipH)
            .border(1.dp, Sw.Accent.copy(alpha = 0.7f), RoundedCornerShape(6.dp))

        VideoPanel(
            snap, vm.core.camera, vm.core::reportVideo,
            (if (swapped) pip.zIndex(2f) else full.zIndex(0f)).testTag("video_panel"),
            compact = swapped,
        )
        Box((if (swapped) full.zIndex(0f) else pip.zIndex(2f)).clip(RoundedCornerShape(6.dp)).testTag("map_panel")) {
            TacticalMap(snap, Modifier.fillMaxSize(), onTap = onFlyTo, compact = !swapped)
            if (!collapsed || swapped) MapHud(snap, Modifier.align(Alignment.TopStart).padding(if (swapped) 6.dp else 3.dp), compact = !swapped)
            if (swapped) {
                Text(
                    "TAP MAP = FLY TO HERE", color = Sw.Accent, fontSize = 10.sp,
                    modifier = Modifier.align(Alignment.TopCenter).padding(8.dp).background(Color.Black.copy(alpha = 0.55f), RoundedCornerShape(3.dp)).padding(horizontal = 5.dp, vertical = 2.dp),
                )
            }
        }

        val pipName = if (swapped) "VIDEO" else "MAP"
        if (collapsed) {
            PipChip("$pipName «", Modifier.align(Alignment.BottomEnd).padding(gap).zIndex(3f).testTag("pip_restore")) { collapsed = false }
        } else {
            // Control strip just above the PiP: resize handle (drag), swap, collapse.
            Row(
                Modifier.align(Alignment.BottomEnd).padding(end = gap, bottom = gap + pipH + 2.dp).width(pipW).height(headerH).zIndex(3f),
                horizontalArrangement = Arrangement.spacedBy(4.dp), verticalAlignment = Alignment.CenterVertically,
            ) {
                PipChip("⤡", Modifier.testTag("pip_resize").pointerInput(widthPx) {
                    detectDragGestures { change, drag ->
                        change.consume()
                        // Dragging up/left grows the window, down/right shrinks it.
                        pipFrac = (pipFrac - (drag.x + drag.y * 1.6f) / widthPx).coerceIn(PIP_MIN, PIP_MAX)
                    }
                }) {}
                Text(pipName, color = Sw.TextDim, fontSize = 9.sp, modifier = Modifier.weight(1f))
                PipChip("⇄ SWAP", Modifier.testTag("pip_swap")) { swapped = !swapped }
                PipChip("»", Modifier.testTag("pip_collapse")) { collapsed = true }
            }
        }
    }
}

/** Folded STATUS column: a thin rail on the right edge; tap to open it again. */
@Composable
private fun StatusRail(modifier: Modifier, onOpen: () -> Unit) {
    Column(
        modifier.clip(RoundedCornerShape(4.dp)).background(Sw.Panel).border(1.dp, Sw.Accent.copy(alpha = 0.6f), RoundedCornerShape(4.dp)).clickable(onClick = onOpen).padding(vertical = 6.dp),
        horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.spacedBy(1.dp),
    ) {
        Text("«", color = Sw.Accent, fontSize = 12.sp, fontWeight = FontWeight.Bold)
        "STATUS".forEach { Text(it.toString(), color = Sw.Accent, fontSize = 9.sp, fontWeight = FontWeight.SemiBold, lineHeight = 10.sp) }
    }
}

private const val PIP_MIN = 0.22f
private const val PIP_MAX = 0.6f

@Composable
private fun PipChip(label: String, modifier: Modifier = Modifier, onClick: () -> Unit) {
    Box(
        modifier
            .clip(RoundedCornerShape(3.dp))
            .background(Color.Black.copy(alpha = 0.7f))
            .border(1.dp, Sw.Accent.copy(alpha = 0.6f), RoundedCornerShape(3.dp))
            .clickable(onClick = onClick)
            .padding(horizontal = 6.dp, vertical = 1.dp),
    ) {
        Text(label, color = Sw.Accent, fontSize = 10.sp, fontWeight = FontWeight.SemiBold, maxLines = 1)
    }
}

@Composable
private fun ActionBar(snap: GcsSnapshot, vm: MainViewModel, onTakeoff: () -> Unit, ask: (Pending) -> Unit) {
    val linked = snap.health == LinkHealth.CONNECTED
    val modeBusy = snap.modeCommandPending()
    val latched = snap.followState == FollowState.FOLLOW_SUSPENDED || snap.followState == FollowState.FOLLOW_STOPPED || snap.followState == FollowState.FAULT
    val v = snap.vehicle
    val armBusy = snap.commands.any { it.command == MavCmd.COMPONENT_ARM_DISARM && it.outcome == CommandOutcome.REQUESTED }
    val motorBusy = snap.commands.any { it.command == MavCmd.DO_MOTOR_TEST && it.outcome == CommandOutcome.REQUESTED }
    Row(Modifier.fillMaxWidth().height(46.dp).testTag("action_bar"), horizontalArrangement = Arrangement.spacedBy(4.dp)) {
        val w = Modifier.weight(1f).fillMaxHeight()
        if (!v.armed) {
            BarButton("ARM", Sw.Critical, enabled = linked && !armBusy, modifier = w.testTag("btn_arm")) {
                ask(Pending(
                    "Arm the motors?",
                    "Mode: ${CopterMode.label(v.customMode)}. Propellers will be able to spin. Make sure everyone is clear of the aircraft. " +
                        "ArduPilot runs its pre-arm checks and may refuse.",
                    "YES, ARM", dismissLabel = "NO",
                ) { vm.arm(true) })
            }
        } else {
            BarButton("DISARM", Sw.Warn, enabled = linked && !armBusy && ManualCommandChecks.onGround(v), modifier = w.testTag("btn_disarm")) {
                ask(Pending("Disarm the motors?", "Only allowed on the ground. Motors stop immediately.", "YES, DISARM", dismissLabel = "NO") { vm.arm(false) })
            }
        }
        // MOTOR TEST stays pressable so the operator always learns WHY it cannot run;
        // the checks below (and ArduPilot's own motor-test checks) decide.
        BarButton(if (motorBusy) "MOTOR TEST…" else "MOTOR TEST", Sw.Warn, enabled = !motorBusy, modifier = w.testTag("btn_motor_test")) {
            val n = ManualCommandChecks.MOTOR_TEST_SEQUENCE_MOTORS
            val pct = ManualCommandChecks.MOTOR_TEST_SEQUENCE_THROTTLE_PCT
            val sec = ManualCommandChecks.MOTOR_TEST_SEQUENCE_SECONDS
            val refusal = ManualCommandChecks.motorTest(v, snap.health, 1, n, pct, sec)
            if (refusal != null) {
                vm.notify("MOTOR TEST not available: $refusal. Needs: link CONNECTED, aircraft DISARMED and on the ground.")
            } else {
                ask(Pending(
                    "Run motor test?",
                    "REMOVE THE PROPELLERS. Motors A → B → C → D spin one after another at %.0f %% throttle, %.0f s each ".format(pct, sec) +
                        "(ArduPilot test order: A = front-right on a quad X, then clockwise). Make sure everyone is clear.\n" +
                        "ArduPilot runs its own motor-test checks (e.g. safety switch, not armed) and may refuse; the result is shown.",
                    "YES, TEST", dismissLabel = "NO",
                ) { vm.motorTest(1, n, pct, sec) })
            }
        }
        BarButton("TAKEOFF", Sw.Accent, enabled = linked && v.armed && ManualCommandChecks.onGround(v) && !modeBusy, modifier = w.testTag("btn_takeoff")) { onTakeoff() }
        BarButton("GUIDED", Sw.Accent, enabled = linked && !modeBusy, modifier = w.testTag("btn_guided")) {
            ask(Pending("Switch to GUIDED?", "Requests GUIDED mode (required for follow). The aircraft holds position until a target is sent.", "GUIDED") { vm.setMode(CopterMode.GUIDED, "GUIDED") })
        }
        BarButton("FOLLOW", Sw.Ok, enabled = snap.followState == FollowState.FOLLOW_READY ||
            ((snap.followState == FollowState.FOLLOW_SUSPENDED || snap.followState == FollowState.FOLLOW_STOPPED) && snap.gates.all { it.passed || !it.critical }),
            modifier = w.testTag("btn_follow")) {
            val fp = snap.followPoint
            ask(Pending(
                "Enable target follow?",
                "The aircraft (GUIDED) will be sent to the follow point " +
                    (fp?.let { "%.6f, %.6f at %.0f m rel, %.0f m from the target".format(it.position.lat, it.position.lon, it.altRelM, it.separationM) } ?: "—") +
                    ". Speed limit %.1f m/s. Terrain data does not detect obstacles; keep visual line of sight and be ready to take over.".format(snap.settings.follow.maxSpeedMs),
                "ENABLE FOLLOW",
            ) { vm.enableFollow() })
        }
        BarButton("FOLLOW STOP", Sw.Critical, enabled = snap.followState.engaged || snap.followState == FollowState.FOLLOW_SUSPENDED,
            modifier = w.testTag("btn_stop_follow")) { vm.stopFollow() }
        if (latched) {
            BarButton("ACK", Sw.Warn, modifier = Modifier.weight(0.6f).fillMaxHeight().testTag("btn_ack")) {
                ask(Pending("Acknowledge?", "Clears the latched follow state (${snap.followState.label}). Follow will NOT restart automatically.", "ACKNOWLEDGE") { vm.acknowledgeFollow() })
            }
        }
        BarButton("LOITER", Sw.Warn, enabled = linked && !modeBusy, modifier = w.testTag("btn_loiter")) {
            ask(Pending("Switch to LOITER?", "Requests LOITER mode. The result is shown when the vehicle acknowledges.", "LOITER") { vm.setMode(CopterMode.LOITER, "LOITER") })
        }
        BarButton("MISSION", Sw.Accent, enabled = linked && !modeBusy && snap.mission.items.size > 1, modifier = w.testTag("btn_mission")) {
            ask(Pending("Start/resume mission (AUTO)?", "Requests AUTO mode. The vehicle will fly the mission currently stored on the flight controller.", "AUTO") { vm.setMode(CopterMode.AUTO, "AUTO (mission)") })
        }
        BarButton("RTL", Sw.Critical, enabled = linked && !modeBusy, modifier = w.testTag("btn_rtl")) {
            ask(Pending("Return to launch?", "Requests RTL mode. The aircraft climbs to RTL_ALT and returns home per the flight controller's RTL parameters.", "RTL") { vm.setMode(CopterMode.RTL, "RTL") })
        }
    }
}

/** Bottom-bar button: equal width, label may wrap to two lines instead of being clipped. */
@Composable
private fun BarButton(label: String, color: Color, enabled: Boolean = true, modifier: Modifier = Modifier, onClick: () -> Unit) {
    Button(
        onClick = onClick,
        enabled = enabled,
        shape = RoundedCornerShape(5.dp),
        contentPadding = PaddingValues(horizontal = 2.dp, vertical = 2.dp),
        colors = ButtonDefaults.buttonColors(containerColor = color.copy(alpha = 0.22f), contentColor = color, disabledContainerColor = Sw.PanelRaised, disabledContentColor = Sw.TextDim),
        modifier = modifier.border(1.dp, if (enabled) color.copy(alpha = 0.7f) else Sw.Border, RoundedCornerShape(5.dp)),
    ) {
        Text(label, fontSize = 12.sp, lineHeight = 13.sp, fontWeight = FontWeight.Bold, textAlign = TextAlign.Center, maxLines = 2, softWrap = true)
    }
}

/** Right-hand status column of the home page: live vehicle telemetry, one value per line. */
@Composable
private fun StatusPanel(snap: GcsSnapshot, modifier: Modifier, onClose: () -> Unit) {
    val v = snap.vehicle
    val stale = snap.health != LinkHealth.CONNECTED && v.heartbeatSeen
    val dim = if (stale) Sw.TextDim else Sw.Text
    Column(
        modifier.clip(RoundedCornerShape(6.dp)).background(Sw.Panel).border(1.dp, Sw.Border, RoundedCornerShape(6.dp)).padding(horizontal = 7.dp, vertical = 5.dp),
    ) {
        Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
            Text("STATUS" + if (stale) " (STALE)" else "", color = if (stale) Sw.Warn else Sw.Text, fontSize = 11.sp, fontWeight = FontWeight.Bold, modifier = Modifier.weight(1f))
            PipChip("»", Modifier.testTag("status_collapse"), onClick = onClose)
        }
        Column(Modifier.fillMaxWidth().weight(1f).verticalScroll(rememberScrollState())) {
            Stat("LINK", snap.health.label, if (snap.health == LinkHealth.CONNECTED) Sw.Ok else Sw.Critical)
            Stat("MODE", CopterMode.label(v.customMode), dim)
            Stat("ARMED", if (!v.heartbeatSeen) "—" else if (v.armed) "ARMED" else "DISARMED", if (v.armed) Sw.Warn else dim)
            Stat("LAT", v.position?.let { "%.6f".format(it.lat) } ?: "—", dim)
            Stat("LON", v.position?.let { "%.6f".format(it.lon) } ?: "—", dim)
            Stat("ALT REL", fmt(v.altRelM, 1, " m"), dim)
            Stat("ALT MSL", fmt(v.altMslM, 1, " m"), dim)
            Stat("HEADING", fmt(v.headingDeg, 0, "°"), dim)
            Stat("GND SPD", fmt(v.groundSpeedMs, 1, " m/s"), dim)
            Stat("CLIMB", fmt(v.climbMs, 1, " m/s"), dim)
            Stat("GPS", (v.gpsFix?.let { GpsFix.label(it) } ?: "—") + " · HDOP " + fmt(v.hdop, 1), if ((v.gpsFix ?: 0) >= 3) dim else Sw.Critical)
            Stat("SATS", v.satellites?.toString() ?: "—", dim)
            Stat("TGT DIST", snap.targetDistanceM?.let { "%.0f m".format(it) } ?: "—", if (snap.target.isUsable) dim else Sw.TextDim)
            Stat("BATTERY", (v.batteryPercent?.let { "$it% " } ?: "") + fmt(v.batteryVoltageV, 1, " V"),
                if ((v.batteryPercent ?: 100) < snap.settings.safety.minBatteryPercent) Sw.Critical else dim)
            val hbAge = if (v.lastHeartbeatMs == 0L) "—" else "%.1f s".format((snap.nowMs - v.lastHeartbeatMs).coerceAtLeast(0) / 1000.0)
            Stat("HB AGE", hbAge, if (snap.health == LinkHealth.CONNECTED) Sw.Text else Sw.Warn)
            Stat("RX RATE", "%.0f pkt/s".format(snap.linkRates.packetsPerS))
            snap.commands.lastOrNull()?.let { c -> Stat("LAST CMD", "${c.label}: ${c.outcome}", outcomeColor(c.outcome)) }
            v.lastStatusText?.let { Text(it, color = if ((v.lastStatusSeverity ?: 6) <= 3) Sw.Critical else Sw.TextDim, fontSize = 10.sp, maxLines = 3) }
        }
    }
}

@Composable
private fun Stat(label: String, value: String, color: Color = Sw.Text) {
    Row(Modifier.fillMaxWidth().padding(vertical = 1.dp), verticalAlignment = Alignment.CenterVertically) {
        Text(label, fontSize = 9.sp, color = Sw.TextDim, maxLines = 1, modifier = Modifier.padding(end = 4.dp))
        Text(value, fontSize = 11.sp, color = color, fontFamily = FontFamily.Monospace, textAlign = TextAlign.End, maxLines = 1,
            overflow = TextOverflow.Ellipsis, modifier = Modifier.weight(1f))
    }
}
