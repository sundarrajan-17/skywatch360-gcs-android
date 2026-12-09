package com.skywatch360.gcs.ui

import android.content.Intent
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Menu
import androidx.compose.material.icons.filled.Settings
import androidx.compose.material3.DrawerValue
import androidx.compose.material3.ModalDrawerSheet
import androidx.compose.material3.ModalNavigationDrawer
import androidx.compose.material3.NavigationDrawerItem
import androidx.compose.material3.NavigationDrawerItemDefaults
import androidx.compose.material3.rememberDrawerState
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewmodel.compose.viewModel
import com.skywatch360.gcs.GcsSnapshot
import com.skywatch360.gcs.MainViewModel
import com.skywatch360.gcs.guidance.FollowState
import com.skywatch360.gcs.mavlink.GpsFix
import com.skywatch360.gcs.mavlink.CopterMode
import com.skywatch360.gcs.mavlink.LinkState
import com.skywatch360.gcs.ui.components.StatusChip
import com.skywatch360.gcs.ui.screens.FlightScreen
import com.skywatch360.gcs.ui.screens.MapScreen
import com.skywatch360.gcs.ui.screens.MissionScreen
import com.skywatch360.gcs.ui.screens.PayloadScreen
import com.skywatch360.gcs.ui.screens.SystemScreen
import com.skywatch360.gcs.ui.theme.Sw
import com.skywatch360.gcs.vehicle.LinkHealth
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import com.skywatch360.gcs.camera.trackingSummary
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

enum class Destination(val label: String) { FLIGHT("HOME"), MAP("MAP"), PAYLOAD("PAYLOAD"), MISSION("MISSION"), SYSTEM("SYSTEM") }

/**
 * Header with a menu button; the six modules live in a drawer that closes after a selection, so
 * the selected module gets the whole body. Edge swipes are off while the drawer is closed so
 * they cannot be confused with gimbal drags on the video.
 */
@Composable
fun MainScreen(onShare: (Intent) -> Unit, vm: MainViewModel = viewModel()) {
    val snap by vm.snapshot.collectAsStateWithLifecycle()
    val toast by vm.toast.collectAsStateWithLifecycle()
    var dest by rememberSaveable { mutableStateOf(Destination.FLIGHT) }
    val drawer = rememberDrawerState(DrawerValue.Closed)
    val scope = rememberCoroutineScope()

    ModalNavigationDrawer(
        drawerState = drawer,
        gesturesEnabled = drawer.isOpen,
        drawerContent = {
            NavDrawer(dest, snap) {
                dest = it
                scope.launch { drawer.close() }
            }
        },
    ) {
        Column(Modifier.fillMaxSize().background(Sw.Background)) {
            if (snap.settings.isSimulation) SimulationBanner()
            Header(snap, dest, onMenu = { scope.launch { drawer.open() } }, onSettings = { dest = Destination.SYSTEM })
            Box(Modifier.fillMaxSize().padding(horizontal = 6.dp, vertical = 4.dp)) {
                when (dest) {
                    Destination.FLIGHT -> FlightScreen(snap, vm)
                    Destination.MAP -> MapScreen(snap, vm)
                    Destination.PAYLOAD -> PayloadScreen(snap, vm)
                    Destination.MISSION -> MissionScreen(snap, vm)
                    Destination.SYSTEM -> SystemScreen(snap, vm, onShare)
                }
                toast?.let { msg ->
                    LaunchedEffect(msg) { delay(5000); vm.clearToast() }
                    Text(
                        msg, color = Sw.Text, fontSize = 13.sp,
                        modifier = Modifier.align(Alignment.TopCenter).padding(12.dp)
                            .background(Sw.PanelRaised, RoundedCornerShape(6.dp)).border(1.dp, Sw.Accent, RoundedCornerShape(6.dp))
                            .padding(horizontal = 14.dp, vertical = 8.dp).testTag("toast"),
                    )
                }
            }
        }
    }
}

@Composable
private fun SimulationBanner() {
    Box(Modifier.fillMaxWidth().background(Sw.Sim.copy(alpha = 0.85f)).padding(vertical = 1.dp), contentAlignment = Alignment.Center) {
        Text("SIMULATION PROFILE · data from simulator endpoints · NOT FOR FLIGHT", color = Color.White, fontSize = 10.sp, fontWeight = FontWeight.Bold, modifier = Modifier.testTag("sim_banner"))
    }
}

@Composable
private fun Header(snap: GcsSnapshot, dest: Destination, onMenu: () -> Unit, onSettings: () -> Unit) {
    val v = snap.vehicle
    val connected = snap.health == LinkHealth.CONNECTED
    // Values are shown only while the vehicle link is current; stale data is labelled.
    val stale = !connected && v.heartbeatSeen
    val dim = if (stale) " (STALE)" else ""
    var clock by remember { mutableStateOf("") }
    LaunchedEffect(Unit) {
        val f = SimpleDateFormat("HH:mm:ss", Locale.US)
        while (true) { clock = f.format(Date()); delay(1000) }
    }
    Row(Modifier.fillMaxWidth().background(Sw.Panel).padding(start = 2.dp, end = 4.dp, top = 3.dp, bottom = 3.dp), verticalAlignment = Alignment.CenterVertically) {
        IconButton(onClick = onMenu, modifier = Modifier.testTag("btn_menu")) {
            Icon(Icons.Filled.Menu, contentDescription = "Menu", tint = Sw.Accent)
        }
        Column(Modifier.padding(end = 8.dp)) {
            Text("XAG SKYWATCH 360 GCS", color = Sw.Accent, fontWeight = FontWeight.Bold, fontSize = 14.sp, letterSpacing = 1.5.sp, maxLines = 1)
            Text(dest.label, color = Sw.TextDim, fontSize = 9.sp, letterSpacing = 1.sp, modifier = Modifier.testTag("current_page"))
        }
        Row(
            Modifier.weight(1f).horizontalScroll(rememberScrollState()),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(5.dp),
        ) {
            StatusChip("VEHICLE", snap.health.label, when (snap.health) {
                LinkHealth.CONNECTED -> Sw.Ok
                LinkHealth.PACKETS_NO_HEARTBEAT, LinkHealth.STALE -> Sw.Warn
                LinkHealth.NO_LINK -> Sw.Critical
            })
            StatusChip("MAVLINK UDP", snap.linkState.name, when (snap.linkState) {
                LinkState.RECEIVING -> Sw.Ok
                LinkState.LISTENING, LinkState.OPENING -> Sw.Warn
                else -> Sw.Critical
            })
            StatusChip("MODE", CopterMode.label(v.customMode) + if (v.heartbeatSeen) (if (v.armed) " · ARMED" else " · DISARMED") else "", if (v.armed) Sw.Warn else Sw.Accent)
            val batt = v.batteryPercent
            StatusChip("BATTERY", (batt?.let { "$it%" } ?: "—") + " " + (v.batteryVoltageV?.let { "%.1fV".format(it) } ?: "") + dim,
                when { batt == null -> Sw.TextDim; batt < snap.settings.safety.minBatteryPercent -> Sw.Critical; batt < 50 -> Sw.Warn; else -> Sw.Ok })
            StatusChip("GPS", (v.gpsFix?.let { GpsFix.label(it) } ?: "—") + " · " + (v.satellites?.let { "$it SAT" } ?: "— SAT") + dim,
                if ((v.gpsFix ?: 0) >= 3) Sw.Ok else Sw.Critical)
            StatusChip("ALT REL / MSL", (v.altRelM?.let { "%.1f".format(it) } ?: "—") + " / " + (v.altMslM?.let { "%.0f m".format(it) } ?: "—") + dim, Sw.Accent)
            StatusChip("GND SPD", (v.groundSpeedMs?.let { "%.1f m/s".format(it) } ?: "—") + dim, Sw.Accent)
            StatusChip("CAMERA", snap.cameraLink.label, if (snap.cameraConnected) Sw.Ok else Sw.Warn)
            val trk = trackingSummary(snap.cameraUi.tracking, snap.gimbal, snap.cameraConnected, snap.nowMs)
            StatusChip("TRACKING", trk.first.removePrefix("TRACK").trim().removePrefix("·").trim().ifBlank { "OFF" },
                when (trk.second) { true -> Sw.Ok; false -> Sw.Critical; null -> Sw.TextDim })
            StatusChip("FOLLOW", snap.followState.label, when (snap.followState) {
                FollowState.FOLLOW_ACTIVE -> Sw.Ok
                FollowState.FOLLOW_SUSPENDED, FollowState.FAULT -> Sw.Critical
                FollowState.FOLLOW_READY -> Sw.Accent
                else -> Sw.TextDim
            })
            StatusChip("GCS TIME", clock, Sw.TextDim)
        }
        IconButton(onClick = onSettings) { Icon(Icons.Filled.Settings, contentDescription = "Settings", tint = Sw.TextDim) }
    }
}

@Composable
private fun NavDrawer(current: Destination, snap: GcsSnapshot, onSelect: (Destination) -> Unit) {
    ModalDrawerSheet(
        drawerContainerColor = Sw.Panel,
        drawerShape = RoundedCornerShape(topEnd = 8.dp, bottomEnd = 8.dp),
        modifier = Modifier.width(240.dp).testTag("nav_drawer"),
    ) {
        Column(Modifier.fillMaxHeight().padding(10.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
            Text("XAG SKYWATCH 360 GCS", color = Sw.Accent, fontWeight = FontWeight.Bold, fontSize = 13.sp, letterSpacing = 1.sp)
            Spacer(Modifier.height(6.dp))
            Destination.entries.forEach { d ->
                val selected = d == current
                NavigationDrawerItem(
                    label = { Text(d.label, fontSize = 13.sp, fontWeight = if (selected) FontWeight.Bold else FontWeight.SemiBold, letterSpacing = 1.sp) },
                    selected = selected,
                    onClick = { onSelect(d) },
                    shape = RoundedCornerShape(5.dp),
                    colors = NavigationDrawerItemDefaults.colors(
                        selectedContainerColor = Sw.Accent.copy(alpha = 0.22f),
                        unselectedContainerColor = Sw.PanelRaised,
                        selectedTextColor = Sw.Accent,
                        unselectedTextColor = Sw.Text,
                    ),
                    modifier = Modifier.height(44.dp).then(if (selected) Modifier.border(1.dp, Sw.Accent, RoundedCornerShape(5.dp)) else Modifier).testTag("nav_${d.name}"),
                )
            }
            Spacer(Modifier.weight(1f))
            // Safety summary stays one tap away on every screen.
            val failing = snap.gates.count { !it.passed && it.critical }
            Text(if (failing == 0) "FOLLOW GATES OK" else "$failing FOLLOW GATE${if (failing > 1) "S" else ""} FAIL",
                color = if (failing == 0) Sw.Ok else Sw.Warn, fontSize = 10.sp, fontFamily = FontFamily.Monospace)
            // The TRACKING page (with the gate list) was removed: name the failing gates here.
            snap.gates.filter { !it.passed && it.critical }.take(3).forEach { g ->
                Text("· ${g.id}: ${g.detail}", color = Sw.Warn, fontSize = 9.sp, maxLines = 1)
            }
            Text("TGT " + snap.target.validity.label, color = if (snap.target.isUsable) Sw.Ok else Sw.TextDim, fontSize = 10.sp, fontFamily = FontFamily.Monospace)
        }
    }
}
