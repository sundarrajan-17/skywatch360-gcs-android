package com.skywatch360.gcs.ui.map

import android.graphics.Color as AColor
import android.graphics.Paint
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.viewinterop.AndroidView
import androidx.core.content.ContextCompat
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.compose.LocalLifecycleOwner
import com.skywatch360.gcs.GcsSnapshot
import com.skywatch360.gcs.R
import com.skywatch360.gcs.core.LatLon
import com.skywatch360.gcs.ui.components.fmt
import com.skywatch360.gcs.ui.theme.Sw
import org.osmdroid.tileprovider.tilesource.ITileSource
import org.osmdroid.tileprovider.tilesource.TileSourceFactory
import org.osmdroid.util.GeoPoint
import org.osmdroid.views.CustomZoomButtonsController
import org.osmdroid.views.MapView
import org.osmdroid.events.MapEventsReceiver
import org.osmdroid.views.overlay.MapEventsOverlay
import org.osmdroid.views.overlay.Marker
import org.osmdroid.views.overlay.Polygon
import org.osmdroid.views.overlay.Polyline

val MAP_LAYERS: Map<String, ITileSource> = linkedMapOf(
    "Mapnik" to TileSourceFactory.MAPNIK,
    "OpenTopo" to TileSourceFactory.OpenTopo,
    "USGS Topo" to TileSourceFactory.USGS_TOPO,
    "USGS Sat" to TileSourceFactory.USGS_SAT,
)

private fun LatLon.geo() = GeoPoint(lat, lon)

private class MapOverlays(map: MapView) {
    val fence = Polygon(map).apply {
        fillPaint.color = AColor.argb(18, 245, 166, 35)
        outlinePaint.color = AColor.argb(200, 245, 166, 35)
        outlinePaint.strokeWidth = 3f
    }
    val route = Polyline(map).apply {
        outlinePaint.color = AColor.argb(220, 155, 240, 11)
        outlinePaint.strokeWidth = 4f
        outlinePaint.pathEffect = android.graphics.DashPathEffect(floatArrayOf(14f, 10f), 0f)
    }
    val sightLine = Polyline(map).apply {
        outlinePaint.color = AColor.argb(200, 255, 77, 79)
        outlinePaint.strokeWidth = 2f
        outlinePaint.style = Paint.Style.STROKE
    }
    val home = Marker(map).apply { title = "HOME"; setAnchor(Marker.ANCHOR_CENTER, Marker.ANCHOR_BOTTOM) }
    val target = Marker(map).apply { title = "TARGET"; setAnchor(Marker.ANCHOR_CENTER, Marker.ANCHOR_BOTTOM) }
    val followPoint = Marker(map).apply { title = "FOLLOW POINT"; setAnchor(Marker.ANCHOR_CENTER, Marker.ANCHOR_BOTTOM); alpha = 0.75f }
    val aircraft = Marker(map).apply {
        title = "AIRCRAFT"
        setAnchor(Marker.ANCHOR_CENTER, Marker.ANCHOR_CENTER)
        isFlat = true
        icon = ContextCompat.getDrawable(map.context, R.drawable.ic_aircraft)
    }
    val waypoints = mutableListOf<Marker>()
    val plannedRoute = Polyline(map).apply {
        outlinePaint.color = AColor.argb(240, 155, 240, 11)
        outlinePaint.strokeWidth = 5f
    }
    val planned = mutableListOf<Marker>()
    val flyTo = Marker(map).apply {
        title = "FLY TO"
        setAnchor(Marker.ANCHOR_CENTER, Marker.ANCHOR_CENTER)
        icon = numberedIcon(map.context, "F", AColor.rgb(245, 166, 35))
    }
}

/** Round badge with a short label, used for planned waypoints and the fly-to point. */
private fun numberedIcon(context: android.content.Context, label: String, color: Int): android.graphics.drawable.Drawable {
    val d = context.resources.displayMetrics.density
    val size = (26 * d).toInt()
    val bmp = android.graphics.Bitmap.createBitmap(size, size, android.graphics.Bitmap.Config.ARGB_8888)
    val c = android.graphics.Canvas(bmp)
    val p = Paint(Paint.ANTI_ALIAS_FLAG)
    p.color = color
    c.drawCircle(size / 2f, size / 2f, size / 2f - d, p)
    p.color = AColor.BLACK
    p.style = Paint.Style.STROKE
    p.strokeWidth = 1.5f * d
    c.drawCircle(size / 2f, size / 2f, size / 2f - d, p)
    p.style = Paint.Style.FILL
    p.textAlign = Paint.Align.CENTER
    p.textSize = 12 * d
    p.isFakeBoldText = true
    c.drawText(label, size / 2f, size / 2f - (p.descent() + p.ascent()) / 2, p)
    return android.graphics.drawable.BitmapDrawable(context.resources, bmp)
}

/**
 * @param onTap called with the tapped map position (single tap, not on a marker); null = taps do nothing.
 */
@Composable
fun TacticalMap(
    snap: GcsSnapshot,
    modifier: Modifier = Modifier,
    showLegend: Boolean = true,
    onTap: ((LatLon) -> Unit)? = null,
    /** Small picture-in-picture: compact controls so the map itself stays visible. */
    compact: Boolean = false,
) {
    val context = LocalContext.current
    val tapHandler by rememberUpdatedState(onTap)
    var recenter by remember { mutableStateOf(0) }
    var centeredOnce by remember { mutableStateOf(false) }
    var layer by remember { mutableStateOf(snap.settings.mapTileSource) }
    var menu by remember { mutableStateOf(false) }
    val mapView = remember {
        MapView(context).apply {
            setMultiTouchControls(true)
            zoomController.setVisibility(CustomZoomButtonsController.Visibility.NEVER)
            controller.setZoom(16.0)
            minZoomLevel = 3.0
            maxZoomLevel = 20.0
        }
    }
    val overlays = remember(mapView) {
        MapOverlays(mapView).also { o ->
            // Tap receiver sits at the bottom so markers still get their own taps first.
            mapView.overlays.add(MapEventsOverlay(object : MapEventsReceiver {
                override fun singleTapConfirmedHelper(p: GeoPoint): Boolean {
                    val h = tapHandler ?: return false
                    h(LatLon(p.latitude, p.longitude))
                    return true
                }
                override fun longPressHelper(p: GeoPoint): Boolean = false
            }))
            // osmdroid shapes swallow taps on themselves by default (the fence polygon would eat
            // every tap inside the fence); let them fall through to the tap receiver.
            o.fence.setOnClickListener { _, _, _ -> false }
            listOf(o.route, o.plannedRoute, o.sightLine).forEach { it.setOnClickListener { _, _, _ -> false } }
            mapView.overlays.addAll(listOf(o.fence, o.route, o.plannedRoute, o.sightLine, o.home, o.followPoint, o.target, o.flyTo, o.aircraft))
        }
    }
    val lifecycle = LocalLifecycleOwner.current.lifecycle
    DisposableEffect(lifecycle, mapView) {
        val obs = LifecycleEventObserver { _, e ->
            when (e) {
                Lifecycle.Event.ON_RESUME -> mapView.onResume()
                Lifecycle.Event.ON_PAUSE -> mapView.onPause()
                else -> Unit
            }
        }
        lifecycle.addObserver(obs)
        mapView.onResume()
        onDispose {
            lifecycle.removeObserver(obs)
            mapView.onPause()
            mapView.onDetach()
        }
    }
    val recenterKey = recenter
    Box(modifier.clip(RoundedCornerShape(6.dp)).border(1.dp, Sw.Border, RoundedCornerShape(6.dp))) {
        AndroidView(
            factory = { mapView },
            modifier = Modifier.fillMaxSize(),
            update = { mv ->
                val src = MAP_LAYERS[layer] ?: TileSourceFactory.MAPNIK
                if (mv.tileProvider.tileSource.name() != src.name()) mv.setTileSource(src)
                mv.setUseDataConnection(!snap.settings.mapOfflineOnly)
                updateOverlays(mv, overlays, snap)
                val focus = snap.vehicle.position ?: snap.vehicle.home ?: snap.target.lastValid?.position
                if (focus != null && (!centeredOnce || recenterKey > 0)) {
                    mv.controller.animateTo(focus.geo())
                    centeredOnce = true
                    if (recenterKey > 0) recenter = 0
                }
                mv.invalidate()
            },
        )
        Column(Modifier.align(Alignment.TopEnd).padding(if (compact) 3.dp else 6.dp), horizontalAlignment = Alignment.End, verticalArrangement = Arrangement.spacedBy(if (compact) 3.dp else 4.dp)) {
            Box {
                MapButton(if (compact) "LAYER" else "LAYER: $layer", compact) { menu = true }
                DropdownMenu(expanded = menu, onDismissRequest = { menu = false }) {
                    MAP_LAYERS.keys.forEach { k -> DropdownMenuItem(text = { Text(k) }, onClick = { layer = k; menu = false }) }
                }
            }
            MapButton(if (compact) "CENTER" else "RECENTER", compact) { recenter++ }
            Row(horizontalArrangement = Arrangement.spacedBy(if (compact) 3.dp else 4.dp)) {
                MapButton("−", compact) { mapView.controller.zoomOut() }
                MapButton("+", compact) { mapView.controller.zoomIn() }
            }
            if (snap.settings.mapOfflineOnly) Text("OFFLINE TILES ONLY", color = Sw.Warn, fontSize = 10.sp)
        }
        if (showLegend) MapInfo(snap, Modifier.align(Alignment.BottomStart).padding(if (compact) 3.dp else 6.dp), compact)
    }
}

private fun updateOverlays(mv: MapView, o: MapOverlays, snap: GcsSnapshot) {
    val v = snap.vehicle
    val ft = snap.flyTo
    o.flyTo.isEnabled = ft != null
    ft?.let { o.flyTo.position = it.position.geo(); o.flyTo.snippet = "%.0f m".format(it.altRelM) }

    val pw = snap.plannedWaypoints
    o.plannedRoute.isEnabled = pw.isNotEmpty()
    o.plannedRoute.setPoints(listOfNotNull(v.home?.geo()) + pw.map { it.geo() })
    if (o.planned.size != pw.size || o.planned.zip(pw).any { (m, p) -> m.position.latitude != p.lat || m.position.longitude != p.lon }) {
        mv.overlays.removeAll(o.planned.toSet())
        o.planned.clear()
        pw.forEachIndexed { i, p ->
            o.planned += Marker(mv).apply {
                position = p.geo()
                title = "PLAN WP ${i + 1}"
                snippet = "alt %.0f m".format(snap.settings.missionPlan.waypointAltM)
                setAnchor(Marker.ANCHOR_CENTER, Marker.ANCHOR_CENTER)
                icon = numberedIcon(mv.context, "${i + 1}", AColor.rgb(155, 240, 11))
            }
        }
        mv.overlays.addAll(o.planned)
    }
    o.aircraft.isEnabled = v.position != null
    v.position?.let { o.aircraft.position = it.geo() }
    // osmdroid rotates markers counter-clockwise; heading is clockwise from north.
    o.aircraft.rotation = -(v.headingDeg ?: 0.0).toFloat()

    o.home.isEnabled = v.home != null
    v.home?.let { o.home.position = it.geo() }
    o.fence.isEnabled = v.home != null
    v.home?.let { o.fence.points = Polygon.pointsAsCircle(it.geo(), snap.settings.safety.geofenceRadiusM) }

    val tgt = snap.target.lastValid
    o.target.isEnabled = tgt != null
    tgt?.let {
        o.target.position = it.position.geo()
        o.target.snippet = snap.target.validity.label
        o.target.alpha = if (snap.target.isUsable) 1f else 0.4f
    }
    val fp = snap.followPoint
    o.followPoint.isEnabled = fp != null
    fp?.let { o.followPoint.position = it.position.geo() }

    o.sightLine.isEnabled = tgt != null && v.position != null
    if (tgt != null && v.position != null) o.sightLine.setPoints(listOf(v.position.geo(), tgt.position.geo()))

    val nav = snap.mission.items.drop(1).filter { it.isNav && it.position.isValid }
    o.route.isEnabled = nav.size >= 1
    o.route.setPoints(listOfNotNull(v.home?.geo()) + nav.map { it.position.geo() })
    if (o.waypoints.size != nav.size || o.waypoints.zip(nav).any { (m, w) -> m.position.latitude != w.lat || m.position.longitude != w.lon }) {
        mv.overlays.removeAll(o.waypoints.toSet())
        o.waypoints.clear()
        nav.forEach { w ->
            o.waypoints += Marker(mv).apply {
                position = w.position.geo()
                title = "WP ${w.seq} ${w.label}"
                snippet = "alt %.0f m".format(w.alt)
                setAnchor(Marker.ANCHOR_CENTER, Marker.ANCHOR_BOTTOM)
                alpha = 0.8f
            }
        }
        mv.overlays.addAll(1, o.waypoints)
    }
}

@Composable
private fun MapButton(label: String, compact: Boolean = false, onClick: () -> Unit) {
    if (compact) {
        Box(
            Modifier.clip(RoundedCornerShape(4.dp)).background(Sw.Panel.copy(alpha = 0.9f)).border(1.dp, Sw.Border, RoundedCornerShape(4.dp))
                .clickable(onClick = onClick).padding(horizontal = 7.dp, vertical = 4.dp),
            contentAlignment = Alignment.Center,
        ) { Text(label, color = Sw.Text, fontSize = 10.sp) }
        return
    }
    TextButton(
        onClick = onClick,
        modifier = Modifier.clip(RoundedCornerShape(4.dp)).background(Sw.Panel.copy(alpha = 0.9f)).border(1.dp, Sw.Border, RoundedCornerShape(4.dp)),
    ) { Text(label, color = Sw.Text, fontSize = 11.sp) }
}

@Composable
private fun MapInfo(snap: GcsSnapshot, modifier: Modifier, compact: Boolean = false) {
    Column(modifier.widthIn(max = 300.dp).background(Color.Black.copy(alpha = 0.65f), RoundedCornerShape(4.dp)).padding(if (compact) 3.dp else 6.dp)) {
        Text((if (compact) "TGT DIST " else "TARGET DISTANCE ") + fmt(snap.targetDistanceM, 0, " m"), color = Sw.Text, fontSize = if (compact) 10.sp else 12.sp, fontFamily = FontFamily.Monospace)
    }
}
