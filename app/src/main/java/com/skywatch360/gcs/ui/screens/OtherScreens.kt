package com.skywatch360.gcs.ui.screens

import android.content.Intent
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.skywatch360.gcs.BuildConfig
import com.skywatch360.gcs.GcsSnapshot
import com.skywatch360.gcs.MainViewModel
import com.skywatch360.gcs.camera.CameraCommand
import com.skywatch360.gcs.camera.ControlAuthority
import com.skywatch360.gcs.core.Geo
import androidx.compose.ui.graphics.Color
import com.skywatch360.gcs.camera.VideoMode
import com.skywatch360.gcs.camera.ZoomDirection
import com.skywatch360.gcs.logging.LogLevel
import com.skywatch360.gcs.missions.IssueSeverity
import com.skywatch360.gcs.missions.MissionOpState
import com.skywatch360.gcs.settings.CameraProtocolType
import com.skywatch360.gcs.settings.EndpointConfig
import com.skywatch360.gcs.settings.EndpointProfile
import com.skywatch360.gcs.settings.FollowDirection
import com.skywatch360.gcs.ui.components.ActionButton
import com.skywatch360.gcs.ui.components.ConfirmDialog
import com.skywatch360.gcs.ui.components.GateList
import com.skywatch360.gcs.ui.components.KV
import com.skywatch360.gcs.ui.components.NumberField
import com.skywatch360.gcs.ui.components.Panel
import com.skywatch360.gcs.ui.components.SwitchRow
import com.skywatch360.gcs.ui.components.TextSetting
import com.skywatch360.gcs.ui.components.fmt
import com.skywatch360.gcs.ui.map.TacticalMap
import com.skywatch360.gcs.ui.theme.Sw
import com.skywatch360.gcs.camera.TrackSourceChoice
import com.skywatch360.gcs.camera.TrackPoint
import com.skywatch360.gcs.camera.trackingSummary
import com.skywatch360.gcs.ui.video.CameraGestureLayer
import com.skywatch360.gcs.vehicle.LinkHealth
import com.skywatch360.gcs.logging.isoUtc

/** MAP tab: full map plus a tap-to-plan mission editor. Heights come from SYSTEM → Mission planning. */
@Composable
fun MapScreen(snap: GcsSnapshot, vm: MainViewModel) {
    var planning by remember { mutableStateOf(true) }
    var confirmUpload by remember { mutableStateOf(false) }
    var confirmClear by remember { mutableStateOf(false) }
    val core = vm.core
    val wps = snap.plannedWaypoints
    val plan = snap.settings.missionPlan
    val errors = snap.plannedIssues.filter { it.severity == IssueSeverity.ERROR }
    val busy = snap.mission.op == MissionOpState.UPLOADING || snap.mission.op == MissionOpState.DOWNLOADING
    val linked = snap.health == LinkHealth.CONNECTED
    Row(Modifier.fillMaxSize().testTag("screen_map"), horizontalArrangement = Arrangement.spacedBy(6.dp)) {
        Box(Modifier.weight(1f).fillMaxHeight()) {
            TacticalMap(snap, Modifier.fillMaxSize(), onTap = if (planning) core::addPlannedWaypoint else null)
            if (planning) {
                Text(
                    "PLANNING: TAP MAP TO ADD WAYPOINT ${wps.size + 1}", color = Color.Black, fontSize = 11.sp,
                    modifier = Modifier.align(Alignment.TopStart).padding(8.dp).background(Sw.Accent, RoundedCornerShape(3.dp)).padding(horizontal = 6.dp, vertical = 2.dp),
                )
            }
        }
        Panel("Mission planner", Modifier.fillMaxHeight().fillMaxWidth(0.27f)) {
            Column(Modifier.verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                SwitchRow("Add waypoints by tapping the map", planning) { planning = it }
                KV("Take-off altitude", "%.0f m".format(plan.takeoffAltM))
                KV("Waypoint altitude", "%.0f m (all waypoints)".format(plan.waypointAltM))
                KV("Mission end", if (plan.endWithRtl) "RTL (return home)" else "hover at last waypoint")
                Text("Heights are set in SYSTEM → Mission planning.", color = Sw.TextDim, fontSize = 10.sp)
                var total = 0.0
                var prev = snap.vehicle.home
                wps.forEachIndexed { i, p ->
                    val leg = prev?.let { Geo.distanceM(it, p) }
                    leg?.let { total += it }
                    Text(
                        "WP %d  %.6f, %.6f  %s".format(i + 1, p.lat, p.lon, leg?.let { "+%.0f m".format(it) } ?: ""),
                        color = Sw.Text, fontSize = 11.sp, fontFamily = FontFamily.Monospace,
                    )
                    prev = p
                }
                if (wps.isEmpty()) Text("No waypoints yet — tap the map.", color = Sw.TextDim, fontSize = 11.sp)
                else KV("Route length", "%.0f m · %d waypoints".format(total, wps.size))
                Row(horizontalArrangement = Arrangement.spacedBy(4.dp)) {
                    ActionButton("UNDO LAST", Sw.Warn, wps.isNotEmpty(), Modifier.weight(1f)) { core.removeLastPlannedWaypoint() }
                    ActionButton("CLEAR", Sw.Critical, wps.isNotEmpty(), Modifier.weight(1f)) { confirmClear = true }
                }
                ActionButton("UPLOAD MISSION", Sw.Accent, linked && !busy && wps.isNotEmpty() && errors.isEmpty(), Modifier.fillMaxWidth().testTag("btn_plan_upload")) {
                    confirmUpload = true
                }
                Text(
                    when {
                        busy -> "${snap.mission.message} (${snap.mission.progress}/${snap.mission.total})"
                        !linked -> "Vehicle link not connected — upload disabled"
                        snap.vehicle.home == null -> "Home position unknown: waypoints are not fence-checked yet"
                        else -> snap.mission.message
                    },
                    color = if (snap.mission.op == MissionOpState.FAILED) Sw.Critical else Sw.TextDim, fontSize = 10.sp,
                )
                snap.plannedIssues.forEach { i ->
                    Text("${i.severity} ${i.seq?.let { "#$it " } ?: ""}${i.message}", color = if (i.severity == IssueSeverity.ERROR) Sw.Critical else Sw.Warn, fontSize = 10.sp)
                }
                Text("After upload: start with MISSION (AUTO) on HOME. ${snap.terrain.limitation}", color = Sw.TextDim, fontSize = 9.sp)
            }
        }
    }
    if (confirmUpload) {
        ConfirmDialog(
            "Upload planned mission?",
            "Replaces the mission on the flight controller: take-off to %.0f m, %d waypoint(s) at %.0f m%s. The result is shown when the vehicle sends MISSION_ACK."
                .format(plan.takeoffAltM, wps.size, plan.waypointAltM, if (plan.endWithRtl) ", then RTL" else ""),
            "UPLOAD", onConfirm = { confirmUpload = false; vm.uploadPlannedMission() }, onDismiss = { confirmUpload = false },
        )
    }
    if (confirmClear) {
        ConfirmDialog("Clear all planned waypoints?", "Only the plan on this screen is cleared; the mission on the vehicle is not changed.", "CLEAR",
            onConfirm = { confirmClear = false; core.clearPlannedWaypoints() }, onDismiss = { confirmClear = false }, dismissLabel = "NO")
    }
}

@Composable
fun PayloadScreen(snap: GcsSnapshot, vm: MainViewModel) {
    val cam = vm.core.camera
    val connected = snap.cameraLink.name == "CONNECTED"
    // The pad below always moves the gimbal: leave TRACK POINT/BOX selection mode from HOME.
    LaunchedEffect(Unit) { cam.armTracking(null) }
    Row(Modifier.fillMaxSize().testTag("screen_payload"), horizontalArrangement = Arrangement.spacedBy(6.dp)) {
        Panel("Camera control", Modifier.weight(1.1f).fillMaxHeight(), trailing = {
            Text(snap.cameraLink.label, fontSize = 10.sp, color = if (connected) Sw.Ok else Sw.Critical)
        }) {
            val g = snap.settings.gesture
            val ui = snap.cameraUi
            Column(Modifier.verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                    MiniStat("Authority", ui.authority.label, if (ui.authority == ControlAuthority.MANUAL) Sw.Warn else Sw.Text)
                    MiniStat("Zoom", if (snap.gimbal.reported) fmt(snap.gimbal.zoomLevel, 1, "x") else ui.requestedZoom?.let { "ZOOMING $it" } ?: "idle")
                    MiniStat("Last cmd", ui.lastCommand.substringBefore('(').ifBlank { "—" }, if (ui.lastCommandOk == false) Sw.Critical else Sw.Text)
                }
                // Gesture pad: same behaviour as dragging on the HOME video.
                Box(
                    Modifier.fillMaxWidth().height(190.dp).clip(RoundedCornerShape(6.dp))
                        .background(Sw.PanelRaised).border(1.dp, Sw.Accent.copy(alpha = 0.5f), RoundedCornerShape(6.dp)),
                    contentAlignment = Alignment.Center,
                ) {
                    Column(horizontalAlignment = Alignment.CenterHorizontally) {
                        Text("▲ TILT UP", color = Sw.TextDim, fontSize = 11.sp)
                        Text("◄ PAN LEFT      ✛      PAN RIGHT ►", color = Sw.TextDim, fontSize = 11.sp)
                        Text("▼ TILT DOWN", color = Sw.TextDim, fontSize = 11.sp)
                        Text("press & drag · release to stop", color = Sw.Accent, fontSize = 10.sp, modifier = Modifier.padding(top = 6.dp))
                    }
                    CameraGestureLayer(cam, Modifier.fillMaxSize().testTag("payload_pad"))
                }
                Row(horizontalArrangement = Arrangement.spacedBy(4.dp)) {
                    ActionButton("ZOOM +", Sw.Accent, connected, Modifier.weight(1f)) { cam.submitManual(CameraCommand.Zoom(ZoomDirection.IN)) }
                    ActionButton("ZOOM −", Sw.Accent, connected, Modifier.weight(1f)) { cam.submitManual(CameraCommand.Zoom(ZoomDirection.OUT)) }
                    ActionButton("ZOOM STOP", Sw.Warn, connected, Modifier.weight(1f)) { cam.zoomButton(null) }
                    ActionButton("STOP ALL", Sw.Critical, true, Modifier.weight(1f)) { cam.stopAll("operator STOP", operator = true) }
                }
                val tr = ui.tracking
                val (trk, trkOk) = trackingSummary(tr, snap.gimbal, connected, snap.nowMs)
                Text("CAMERA TRACKING", color = Sw.TextDim, fontSize = 10.sp)
                Text(trk, color = when (trkOk) { true -> Sw.Ok; false -> Sw.Critical; null -> Sw.Text }, fontSize = 12.sp, fontFamily = FontFamily.Monospace,
                    modifier = Modifier.testTag("payload_track_status"))
                Row(horizontalArrangement = Arrangement.spacedBy(4.dp)) {
                    TrackSourceChoice.entries.forEach { c ->
                        ActionButton("SRC ${c.label}", if (tr.sourceChoice == c) Sw.Ok else Sw.Accent, true, Modifier.weight(1f)) { cam.setTrackSource(c) }
                    }
                }
                Row(horizontalArrangement = Arrangement.spacedBy(4.dp)) {
                    ActionButton("TRACK CENTRE", Sw.Ok, connected && cam.supports(CameraCommand.TrackAt(TrackPoint(0, 0))), Modifier.weight(1f).testTag("btn_track_centre")) {
                        cam.startTrackingAt(0.5f, 0.5f)
                    }
                    ActionButton("STOP TRACK", Sw.Critical, connected, Modifier.weight(1f).testTag("btn_payload_track_stop")) { cam.stopTracking() }
                }
                Guide("Tracking", "Use TRACK POINT (tap the target) or TRACK BOX (drag a box round it) on the HOME video, or TRACK CENTRE here. " +
                    "SRC AUTO tracks on the main image the camera reports (EO or IR). Moving the gimbal by hand cancels tracking in the camera. " +
                    "The state shown is the camera's own report; if the camera reports nothing it says so.")
                Text("HOW TO CONTROL THE GIMBAL", color = Sw.TextDim, fontSize = 10.sp)
                val maxDragPx = (g.maxRateDps / g.panSensitivity + g.deadbandPx).toInt()
                Guide("Pan (left / right)", "Press anywhere on the pad (or the HOME video) and drag sideways. Speed grows with the distance from where you pressed: " +
                    "%.2f °/s per pixel, full speed %.0f °/s at about %d px. Hold the finger still to keep a constant speed.".format(g.panSensitivity, g.maxRateDps, maxDragPx))
                Guide("Tilt (up / down)", "Drag up to tilt up, down to tilt down" + if (g.invertTilt) " (INVERTED in SYSTEM settings)." else ". If the camera moves the other way, enable \"Invert tilt drag\" in SYSTEM.")
                Guide("Diagonal", "Drag diagonally to pan and tilt at the same time.")
                Guide("Stop", "Lift the finger: the gimbal stops immediately. It also stops if you switch screen, leave the app, a notification takes focus, or you press STOP ALL.")
                Guide("Small movements", "The first %.0f px of movement are ignored (dead band) and a short tap never moves the camera.".format(g.deadbandPx))
                Guide("Optical zoom", "Two fingers moving up = zoom in, down = zoom out; mouse wheel up/down; or ZOOM + / ZOOM − (keeps zooming until ZOOM STOP). On the HOME video, hold + / − and release to stop.")
                Guide("Authority", "While you operate, authority is MANUAL and automatic tracking commands are blocked for %.0f s after your last input.".format(g.manualHoldoffMs / 1000.0))
                Guide("Feedback", "The GCS polls the A10T status 5×/s. When the camera answers, pan/tilt, zoom, sensor and tracking state are the camera's own values; otherwise they show \"not reported\".")
            }
        }
        Panel("Camera functions", Modifier.weight(1f).fillMaxHeight()) {
            fun can(c: CameraCommand) = connected && cam.supports(c)
            @Composable
            fun Btn(label: String, cmd: CameraCommand, color: androidx.compose.ui.graphics.Color = Sw.Accent, m: Modifier) =
                ActionButton(label, color, can(cmd), m) { cam.submitManual(cmd) }
            Column(Modifier.verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                Text("VIDEO SOURCE / PALETTE", color = Sw.TextDim, fontSize = 10.sp)
                Text("EO = daylight camera. IR = thermal (white-hot: hot is white; black-hot: hot is black; pseudo: colour scale). " +
                    "A+B = picture-in-picture, A is the main image. Selected mode is highlighted green.", color = Sw.TextDim, fontSize = 10.sp)
                VideoMode.entries.chunked(2).forEach { pair ->
                    Row(horizontalArrangement = Arrangement.spacedBy(4.dp)) {
                        pair.forEach { m ->
                            val selected = snap.cameraUi.requestedVideoMode == m
                            Btn(m.label, CameraCommand.SetVideoMode(m), if (selected) Sw.Ok else Sw.Accent, Modifier.weight(1f))
                        }
                    }
                }
                Text("CAPTURE / ZOOM / GIMBAL", color = Sw.TextDim, fontSize = 10.sp)
                Text("PHOTO saves a still to the camera SD card. REC START/STOP records video on the camera (REC shows on the video overlay). " +
                    "D-ZOOM steps digital zoom once per press. HOME returns the gimbal to its forward position.", color = Sw.TextDim, fontSize = 10.sp)
                Row(horizontalArrangement = Arrangement.spacedBy(4.dp)) {
                    Btn("PHOTO", CameraCommand.TakePhoto, m = Modifier.weight(1f))
                    Btn("REC START", CameraCommand.Recording(true), Sw.Critical, Modifier.weight(1f))
                    Btn("REC STOP", CameraCommand.Recording(false), Sw.Warn, Modifier.weight(1f))
                }
                Row(horizontalArrangement = Arrangement.spacedBy(4.dp)) {
                    Btn("D-ZOOM +", CameraCommand.DigitalZoom(ZoomDirection.IN), m = Modifier.weight(1f))
                    Btn("D-ZOOM −", CameraCommand.DigitalZoom(ZoomDirection.OUT), m = Modifier.weight(1f))
                    Btn("HOME", CameraCommand.Center, m = Modifier.weight(1f))
                }
                Text("OVERLAY / TRACKING", color = Sw.TextDim, fontSize = 10.sp)
                Text("OSD = the camera's own text overlay in the video. AI OSD = the camera's detection overlay. STOP TRACK ends the camera's built-in tracking.",
                    color = Sw.TextDim, fontSize = 10.sp)
                Row(horizontalArrangement = Arrangement.spacedBy(4.dp)) {
                    Btn("OSD ON", CameraCommand.Osd(true), m = Modifier.weight(1f))
                    Btn("OSD OFF", CameraCommand.Osd(false), m = Modifier.weight(1f))
                    Btn("STOP TRACK", CameraCommand.StopTracking(), Sw.Warn, Modifier.weight(1f))
                }
                Row(horizontalArrangement = Arrangement.spacedBy(4.dp)) {
                    Btn("AI OSD ON", CameraCommand.AiOsd(true), m = Modifier.weight(1f))
                    Btn("AI OSD OFF", CameraCommand.AiOsd(false), m = Modifier.weight(1f))
                }
                Text(if (snap.gimbal.reported) "Status reported by the camera (polled 5×/s): angles, zoom, sensor, recording and tracking are confirmed values."
                    else "No status received from the camera: modes and recording show the last REQUESTED state.", color = Sw.TextDim, fontSize = 10.sp)
            }
        }
        Panel("Diagnostics", Modifier.weight(0.8f).fillMaxHeight()) {
            val e = snap.settings.endpoints
            KV("Endpoint", "${e.cameraHost}:${e.cameraPort} (TCP client)")
            KV("Protocol", snap.cameraProtocolName)
            KV("Link", snap.cameraLink.label, if (connected) Sw.Ok else Sw.Critical)
            KV("Last error", snap.cameraError.ifBlank { "—" })
            KV("Pan / tilt", if (snap.gimbal.reported) fmt(snap.gimbal.panDeg, 1) + " / " + fmt(snap.gimbal.tiltDeg, 1, "°") else "not reported")
            KV("Zoom", if (snap.gimbal.reported) fmt(snap.gimbal.zoomLevel, 1, "x") else "requested: ${snap.cameraUi.requestedZoom ?: "—"}")
            KV("Video mode", snap.gimbal.videoMode?.label ?: snap.cameraUi.requestedVideoMode?.let { "${it.label} (requested)" } ?: "—")
            KV("Authority", snap.cameraUi.authority.label)
            KV("Last command", snap.cameraUi.lastCommand.ifBlank { "—" })
            KV("Last ACK", snap.cameraUi.lastAck.ifBlank { "—" })
            KV("Frames from camera", "${snap.cameraFramesIn} (checksum-valid)")
            KV("Status feedback", if (snap.gimbal.reported) "receiving" else "not reported", if (snap.gimbal.reported) Sw.Ok else Sw.Warn)
            KV("Sensor (main)", snap.gimbal.sensorLabel ?: "not reported")
            KV("Tracking", "${snap.gimbal.tracking?.name ?: "not reported"} · request ${snap.cameraUi.tracking.request}")
            KV("Focus", "not available (no frame supplied)")
            KV("Video", "${snap.video.state} ${snap.video.message}")
        }
    }
}

@Composable
private fun MiniStat(label: String, value: String, color: androidx.compose.ui.graphics.Color = Sw.Text) {
    Column {
        Text(label.uppercase(), fontSize = 9.sp, color = Sw.TextDim)
        Text(value, fontSize = 11.sp, color = color, fontFamily = FontFamily.Monospace, maxLines = 1)
    }
}

@Composable
private fun Guide(title: String, body: String) {
    Column(Modifier.padding(vertical = 1.dp)) {
        Text("• $title", fontSize = 11.sp, color = Sw.Text)
        Text(body, fontSize = 10.sp, color = Sw.TextDim, modifier = Modifier.padding(start = 10.dp))
    }
}

@Composable
fun MissionScreen(snap: GcsSnapshot, vm: MainViewModel) {
    var confirmUpload by remember { mutableStateOf(false) }
    val m = snap.mission
    val busy = m.op == MissionOpState.DOWNLOADING || m.op == MissionOpState.UPLOADING
    val linked = snap.health == LinkHealth.CONNECTED
    val errors = snap.missionIssues.count { it.severity == IssueSeverity.ERROR }
    val picker = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri -> uri?.let(vm::importMission) }
    Row(Modifier.fillMaxSize().testTag("screen_mission"), horizontalArrangement = Arrangement.spacedBy(6.dp)) {
        Panel("Mission items", Modifier.weight(1.4f).fillMaxHeight()) {
            Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                ActionButton("IMPORT FILE", Sw.Accent, !busy, Modifier.weight(1f).testTag("btn_import")) { picker.launch(arrayOf("*/*")) }
                ActionButton("DOWNLOAD", Sw.Accent, linked && !busy, Modifier.weight(1f)) { vm.downloadMission() }
                ActionButton("UPLOAD", Sw.Warn, linked && !busy && m.items.isNotEmpty() && errors == 0, Modifier.weight(1f)) { confirmUpload = true }
            }
            Text("${m.op} · ${m.message}" + if (m.total > 0) " (${m.progress}/${m.total})" else "", color = if (m.op == MissionOpState.FAILED) Sw.Critical else Sw.TextDim, fontSize = 11.sp)
            LazyColumn {
                items(m.items) { it ->
                    val cur = snap.vehicle.missionCurrentSeq == it.seq
                    Text(
                        "%s%3d %-14s %11.7f %12.7f %7.1f m  f%d".format(if (cur) "▶" else " ", it.seq, it.label, it.lat, it.lon, it.alt, it.frame),
                        color = if (cur) Sw.Ok else Sw.Text, fontSize = 11.sp, fontFamily = FontFamily.Monospace,
                    )
                }
            }
        }
        Panel("Validation & progress", Modifier.weight(1f).fillMaxHeight()) {
            KV("Current item", snap.vehicle.missionCurrentSeq?.toString() ?: "—")
            KV("Items", "${m.items.size} (item 0 = home)")
            KV("Errors / warnings", "$errors / ${snap.missionIssues.size - errors}", if (errors > 0) Sw.Critical else Sw.Ok)
            KV("Source", when (m.source) { "" -> "—"; "vehicle" -> "downloaded from vehicle"; "uploaded" -> "on vehicle (upload accepted)"; else -> "${m.source} (NOT on vehicle yet)" },
                if (m.source.isNotEmpty() && m.source != "vehicle" && m.source != "uploaded") Sw.Warn else Sw.Text)
            Text("HOW TO UPLOAD A MISSION", color = Sw.TextDim, fontSize = 10.sp, modifier = Modifier.padding(top = 4.dp))
            Text(
                "1. Plan it in Mission Planner (Plan → Save WP File) or QGroundControl and copy the .waypoints file to this controller.\n" +
                    "2. IMPORT FILE and pick the file. Item 0 is home.\n" +
                    "3. Fix any red ERROR below (altitude above Max alt, waypoint outside the fence radius, bad coordinates). UPLOAD stays disabled until there are none.\n" +
                    "4. Vehicle link must be CONNECTED. Press UPLOAD → confirm. Wait for \"Upload accepted by vehicle\".\n" +
                    "5. Optional check: DOWNLOAD and compare. Start the mission with MISSION (AUTO) on HOME.",
                color = Sw.TextDim, fontSize = 10.sp,
            )
            LazyColumn {
                items(snap.missionIssues) { i ->
                    Text("${i.severity} ${i.seq?.let { "#$it " } ?: ""}${i.message}", color = if (i.severity == IssueSeverity.ERROR) Sw.Critical else Sw.Warn, fontSize = 11.sp)
                }
            }
        }
    }
    if (confirmUpload) {
        ConfirmDialog(
            "Upload mission?",
            "Replaces the mission on the flight controller with ${m.items.size} items. The result is reported when the vehicle sends MISSION_ACK.",
            "UPLOAD", onConfirm = { confirmUpload = false; vm.uploadMission() }, onDismiss = { confirmUpload = false },
        )
    }
}

@Composable
fun SystemScreen(snap: GcsSnapshot, vm: MainViewModel, onShare: (Intent) -> Unit) {
    var draft by remember(snap.settings) { mutableStateOf(snap.settings) }
    var confirmProfile by remember { mutableStateOf<EndpointProfile?>(null) }
    Row(Modifier.fillMaxSize().testTag("screen_system"), horizontalArrangement = Arrangement.spacedBy(6.dp)) {
        Panel("Configuration", Modifier.weight(2.6f).fillMaxHeight(), trailing = {
            ActionButton("APPLY SETTINGS", Sw.Ok, enabled = draft != snap.settings, modifier = Modifier.testTag("btn_apply")) { vm.updateSettings(draft) }
        }) {
          Row(horizontalArrangement = Arrangement.spacedBy(12.dp)) {
            // Left column: connection profile and endpoints.
            Column(Modifier.weight(1f).verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                Text("PROFILE", color = Sw.TextDim, fontSize = 11.sp)
                Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                    EndpointProfile.entries.forEach { p ->
                        ActionButton(p.name, if (p == EndpointProfile.SIMULATION) Sw.Sim else Sw.Warn, enabled = draft.profile != p, modifier = Modifier.weight(1f)) { confirmProfile = p }
                    }
                }
                NumberField(
                    if (draft.isSimulation) "MAVLink UDP port (simulator)" else "MAVLink UDP port (GCS listens)",
                    draft.mavUdpPort.toDouble(), Modifier.fillMaxWidth().testTag("set_mav_port"),
                ) { p -> if (p >= 1 && p <= 65535) draft = draft.withMavUdpPort(p.toInt()) }
                val v = snap.vehicle
                Text(
                    if (v.heartbeatSeen) "Vehicle detected from heartbeat: SYSID ${v.sysId} · COMPID ${v.compId} · ${snap.health.label}"
                    else "Vehicle SYSID / COMPID: detected automatically from the first valid vehicle HEARTBEAT (waiting…)",
                    color = if (snap.health == LinkHealth.CONNECTED) Sw.Ok else Sw.TextDim, fontSize = 11.sp, modifier = Modifier.testTag("detected_vehicle"),
                )
                Text("CAMERA / VIDEO · ${draft.profile}", color = Sw.TextDim, fontSize = 11.sp, modifier = Modifier.padding(top = 6.dp))
                CameraVideoEditor(draft.endpoints) { e -> draft = if (draft.isSimulation) draft.copy(simulation = e) else draft.copy(hardware = e) }
            }
            // Right column: flight, mission and operator settings.
            Column(Modifier.weight(1f).verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                Text("MISSION PLANNING (MAP tab)", color = Sw.TextDim, fontSize = 11.sp)
                Row(horizontalArrangement = Arrangement.spacedBy(4.dp)) {
                    NumberField("Take-off alt m", draft.missionPlan.takeoffAltM, Modifier.weight(1f).testTag("set_takeoff_alt")) { draft = draft.copy(missionPlan = draft.missionPlan.copy(takeoffAltM = it)) }
                    NumberField("Waypoint alt m", draft.missionPlan.waypointAltM, Modifier.weight(1f).testTag("set_wp_alt")) { draft = draft.copy(missionPlan = draft.missionPlan.copy(waypointAltM = it)) }
                }
                SwitchRow("End planned mission with RTL", draft.missionPlan.endWithRtl) { draft = draft.copy(missionPlan = draft.missionPlan.copy(endWithRtl = it)) }
                Text("SAFETY / FOLLOW", color = Sw.TextDim, fontSize = 11.sp)
                Row(horizontalArrangement = Arrangement.spacedBy(4.dp)) {
                    NumberField("Separation m", draft.follow.separationM, Modifier.weight(1f)) { draft = draft.copy(follow = draft.follow.copy(separationM = it)) }
                    NumberField("Follow alt m", draft.follow.altitudeRelM, Modifier.weight(1f)) { draft = draft.copy(follow = draft.follow.copy(altitudeRelM = it)) }
                    NumberField("Max speed m/s", draft.follow.maxSpeedMs, Modifier.weight(1f)) { draft = draft.copy(follow = draft.follow.copy(maxSpeedMs = it)) }
                }
                Row(horizontalArrangement = Arrangement.spacedBy(4.dp)) {
                    NumberField("Fence radius m", draft.safety.geofenceRadiusM, Modifier.weight(1f)) { draft = draft.copy(safety = draft.safety.copy(geofenceRadiusM = it)) }
                    NumberField("Max alt m", draft.safety.maxAltRelM, Modifier.weight(1f)) { draft = draft.copy(safety = draft.safety.copy(maxAltRelM = it)) }
                    NumberField("Min battery %", draft.safety.minBatteryPercent.toDouble(), Modifier.weight(1f)) { draft = draft.copy(safety = draft.safety.copy(minBatteryPercent = it.toInt())) }
                }
                Row(horizontalArrangement = Arrangement.spacedBy(4.dp)) {
                    NumberField("Fixed bearing °", draft.follow.fixedBearingDeg, Modifier.weight(1f)) { draft = draft.copy(follow = draft.follow.copy(fixedBearingDeg = it)) }
                    NumberField("Target max age ms", draft.target.maxAgeMs.toDouble(), Modifier.weight(1f)) { draft = draft.copy(target = draft.target.copy(maxAgeMs = it.toLong())) }
                    NumberField("Terrain clearance m", draft.safety.minTerrainClearanceM, Modifier.weight(1f)) { draft = draft.copy(safety = draft.safety.copy(minTerrainClearanceM = it)) }
                }
                SwitchRow("Follow from fixed bearing (else behind, along line of sight)", draft.follow.direction == FollowDirection.FIXED_BEARING) {
                    draft = draft.copy(follow = draft.follow.copy(direction = if (it) FollowDirection.FIXED_BEARING else FollowDirection.BEHIND_ALONG_LINE_OF_SIGHT))
                }
                SwitchRow("Require valid terrain for follow", draft.safety.requireTerrain) { draft = draft.copy(safety = draft.safety.copy(requireTerrain = it)) }
                Text("GESTURES / MAP", color = Sw.TextDim, fontSize = 11.sp)
                Row(horizontalArrangement = Arrangement.spacedBy(4.dp)) {
                    NumberField("Pan °/s per px", draft.gesture.panSensitivity, Modifier.weight(1f)) { draft = draft.copy(gesture = draft.gesture.copy(panSensitivity = it)) }
                    NumberField("Tilt °/s per px", draft.gesture.tiltSensitivity, Modifier.weight(1f)) { draft = draft.copy(gesture = draft.gesture.copy(tiltSensitivity = it)) }
                }
                SwitchRow("Invert tilt drag", draft.gesture.invertTilt) { draft = draft.copy(gesture = draft.gesture.copy(invertTilt = it)) }
                SwitchRow("Invert mouse wheel zoom", draft.gesture.invertWheel) { draft = draft.copy(gesture = draft.gesture.copy(invertWheel = it)) }
                SwitchRow("Tap on video starts camera tracking at that point (POINT)", draft.gesture.tapSelectsTarget) { draft = draft.copy(gesture = draft.gesture.copy(tapSelectsTarget = it)) }
                SwitchRow("Offline map tiles only", draft.mapOfflineOnly) { draft = draft.copy(mapOfflineOnly = it) }
                ActionButton("APPLY SETTINGS", Sw.Ok, enabled = draft != snap.settings, modifier = Modifier.fillMaxWidth()) { vm.updateSettings(draft) }
            }
          }
        }
        Panel("Logs · v${BuildConfig.VERSION_NAME}", Modifier.weight(0.55f).fillMaxHeight()) {
            Text("Events and commands are recorded to log files in the background (not shown live).", color = Sw.TextDim, fontSize = 11.sp)
            ActionButton("EXPORT", Sw.Accent, modifier = Modifier.fillMaxWidth().padding(top = 8.dp).testTag("btn_export_logs")) { vm.exportLogs(onShare) }
        }
    }
    confirmProfile?.let { p ->
        ConfirmDialog(
            "Switch to $p profile?",
            if (p == EndpointProfile.HARDWARE) "Connects to the HARDWARE endpoints. Commands will go to a real vehicle. Any active follow is stopped." else "Connects to the SIMULATION endpoints. Any active follow is stopped.",
            "SWITCH",
            onConfirm = { vm.updateSettings(snap.settings.copy(profile = p)); confirmProfile = null },
            onDismiss = { confirmProfile = null },
        )
    }
}

@Composable
private fun CameraVideoEditor(e: EndpointConfig, onChange: (EndpointConfig) -> Unit) {
    Row(horizontalArrangement = Arrangement.spacedBy(4.dp)) {
        TextSetting("Camera host", e.cameraHost, Modifier.weight(1.4f)) { onChange(e.copy(cameraHost = it.trim())) }
        NumberField("Camera TCP port", e.cameraPort.toDouble(), Modifier.weight(1f)) { onChange(e.copy(cameraPort = it.toInt())) }
    }
    TextSetting("Video URL (rtsp://, http://, testpattern://)", e.videoUrl, Modifier.fillMaxWidth()) { onChange(e.copy(videoUrl = it.trim())) }
    SwitchRow("RTSP over TCP (interleaved)", e.videoRtspTcp) { onChange(e.copy(videoRtspTcp = it)) }
    SwitchRow("Camera protocol: SKYSIM-CAM/1 simulation (off = Viewpro A10T)", e.cameraProtocol == CameraProtocolType.SIMULATION) {
        onChange(e.copy(cameraProtocol = if (it) CameraProtocolType.SIMULATION else CameraProtocolType.VIEWPRO_A10T))
    }
}
