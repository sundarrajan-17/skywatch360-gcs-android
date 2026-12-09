package com.skywatch360.gcs.ui.video

import androidx.annotation.OptIn
import androidx.compose.animation.core.LinearEasing
import androidx.compose.animation.core.RepeatMode
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.animation.core.tween
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.platform.testTag
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.drawscope.Stroke
import com.skywatch360.gcs.camera.TrackMethod
import com.skywatch360.gcs.camera.TrackRequest
import com.skywatch360.gcs.camera.TrackSourceChoice
import com.skywatch360.gcs.camera.TrackingStatus
import com.skywatch360.gcs.camera.VideoViewport
import com.skywatch360.gcs.camera.trackingSummary
import com.skywatch360.gcs.camera.StopTrackState
import com.skywatch360.gcs.camera.stopTrackOutcome
import com.skywatch360.gcs.cameraStreamIndicator
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.input.pointer.PointerEventType
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.input.pointer.positionChanged
import androidx.compose.ui.platform.LocalContext
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.compose.ui.platform.LocalWindowInfo
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.viewinterop.AndroidView
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.media3.common.MediaItem
import androidx.media3.common.PlaybackException
import androidx.media3.common.Player
import androidx.media3.common.util.UnstableApi
import androidx.media3.exoplayer.DefaultLoadControl
import androidx.media3.exoplayer.ExoPlayer
import androidx.media3.exoplayer.rtsp.RtspMediaSource
import androidx.media3.ui.AspectRatioFrameLayout
import androidx.media3.ui.PlayerView
import android.view.LayoutInflater
import com.skywatch360.gcs.R
import com.skywatch360.gcs.GcsSnapshot
import com.skywatch360.gcs.VideoState
import com.skywatch360.gcs.VideoStatus
import com.skywatch360.gcs.camera.CameraController
import com.skywatch360.gcs.camera.CameraLinkState
import com.skywatch360.gcs.camera.ControlAuthority
import com.skywatch360.gcs.camera.ZoomDirection
import com.skywatch360.gcs.ui.components.StatusDot
import com.skywatch360.gcs.ui.theme.Sw
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.delay

const val TEST_PATTERN_URL = "testpattern://"

@Composable
fun VideoPanel(
    snap: GcsSnapshot,
    camera: CameraController,
    onVideoStatus: (VideoStatus) -> Unit,
    modifier: Modifier = Modifier,
    /** Small picture-in-picture: gestures still work, overlay reduced to the essentials. */
    compact: Boolean = false,
) {
    val s = snap.settings
    val url = s.endpoints.videoUrl
    // Aspect ratio of the decoded picture (letterboxed in the panel); used to map touches to image coordinates.
    var aspect by remember { mutableFloatStateOf(16f / 9f) }
    Box(modifier.clip(RoundedCornerShape(6.dp)).background(Color.Black).border(1.dp, Sw.Border, RoundedCornerShape(6.dp))) {
        if (url.isBlank()) {
            NoVideoPlaceholder("No video URL configured")
            LaunchedEffect(Unit) { onVideoStatus(VideoStatus(VideoState.IDLE, "no URL")) }
        } else if (url.startsWith(TEST_PATTERN_URL)) {
            TestPattern()
            LaunchedEffect(Unit) { onVideoStatus(VideoStatus(VideoState.TEST_PATTERN, "generated", simulated = true)) }
        } else {
            ExoVideo(url, s.endpoints.videoRtspTcp, s.videoMinBufferMs, s.videoMaxBufferMs, s.videoConnectTimeoutMs, onVideoStatus) { aspect = it }
            if (!snap.video.ok) NoVideoPlaceholder("NO VIDEO · ${snap.video.state} ${snap.video.message}")
        }
        CameraGestureLayer(camera, Modifier.fillMaxSize(), videoAspect = aspect)
        VideoOverlay(snap, camera, compact)
    }
}

@OptIn(UnstableApi::class)
@Composable
private fun ExoVideo(url: String, rtspTcp: Boolean, minBufferMs: Int, maxBufferMs: Int, timeoutMs: Long, onStatus: (VideoStatus) -> Unit, onAspect: (Float) -> Unit) {
    val aspectCb by rememberUpdatedState(onAspect)
    val context = LocalContext.current
    val status by rememberUpdatedState(onStatus)
    var retryTick by remember { mutableIntStateOf(0) }
    // Set once the player has actually rendered a picture; reset on error/retry.
    val frameRendered = remember(url, rtspTcp) { java.util.concurrent.atomic.AtomicBoolean(false) }
    val player = remember(url, rtspTcp) {
        val minB = minBufferMs.coerceAtLeast(100)
        val load = DefaultLoadControl.Builder()
            .setBufferDurationsMs(minB, maxBufferMs.coerceAtLeast(minB), minOf(100, minB), minOf(100, minB))
            .build()
        ExoPlayer.Builder(context).setLoadControl(load).build().apply {
            val item = MediaItem.fromUri(url)
            if (url.startsWith("rtsp://", ignoreCase = true)) {
                setMediaSource(RtspMediaSource.Factory().setForceUseRtpTcp(rtspTcp).setTimeoutMs(timeoutMs).createMediaSource(item))
            } else {
                setMediaItem(item)
            }
            playWhenReady = true
            status(VideoStatus(VideoState.CONNECTING, url))
            prepare()
        }
    }
    DisposableEffect(player) {
        val listener = object : Player.Listener {
            override fun onPlaybackStateChanged(playbackState: Int) {
                when (playbackState) {
                    Player.STATE_READY ->
                        if (frameRendered.get()) status(VideoStatus(VideoState.PLAYING, ""))
                        else status(VideoStatus(VideoState.CONNECTING, "stream opened, waiting for first frame"))
                    Player.STATE_BUFFERING -> status(VideoStatus(VideoState.BUFFERING, ""))
                    Player.STATE_ENDED -> { frameRendered.set(false); status(VideoStatus(VideoState.ERROR, "stream ended")); retryTick++ }
                    else -> Unit
                }
            }

            override fun onVideoSizeChanged(videoSize: androidx.media3.common.VideoSize) {
                if (videoSize.width > 0 && videoSize.height > 0) {
                    aspectCb(videoSize.width * videoSize.pixelWidthHeightRatio / videoSize.height)
                }
            }

            override fun onRenderedFirstFrame() {
                frameRendered.set(true)
                if (player.playbackState == Player.STATE_READY) status(VideoStatus(VideoState.PLAYING, ""))
            }

            override fun onPlayerError(error: PlaybackException) {
                frameRendered.set(false)
                status(VideoStatus(VideoState.ERROR, error.errorCodeName))
                retryTick++
            }
        }
        player.addListener(listener)
        onDispose {
            player.removeListener(listener)
            player.release()
        }
    }
    LaunchedEffect(retryTick) {
        if (retryTick > 0) {
            delay(3000)
            status(VideoStatus(VideoState.CONNECTING, "reconnecting (attempt $retryTick)"))
            player.seekToDefaultPosition()
            player.prepare()
        }
    }
    AndroidView(
        factory = { ctx ->
            (LayoutInflater.from(ctx).inflate(R.layout.video_player_view, null) as PlayerView).apply {
                useController = false
                resizeMode = AspectRatioFrameLayout.RESIZE_MODE_FIT
                this.player = player
            }
        },
        update = { it.player = player },
        modifier = Modifier.fillMaxSize(),
    )
}

/**
 * Direct camera manipulation on the video. Drag = pan/tilt rate, two-finger vertical drag or
 * mouse wheel = zoom. Every path out of a gesture (release, cancel, pause, focus loss, leaving
 * the screen) ends in a stop command.
 */
@Composable
fun CameraGestureLayer(camera: CameraController, modifier: Modifier = Modifier, videoAspect: Float? = null) {
    val lifecycle = LocalLifecycleOwner.current.lifecycle
    DisposableEffect(lifecycle, camera) {
        val obs = LifecycleEventObserver { _, e -> if (e == Lifecycle.Event.ON_PAUSE) camera.stopAll("app paused") }
        lifecycle.addObserver(obs)
        onDispose {
            lifecycle.removeObserver(obs)
            camera.stopAll("video panel closed")
        }
    }
    val focused = LocalWindowInfo.current.isWindowFocused
    LaunchedEffect(focused) { if (!focused) camera.stopAll("window focus lost") }

    val aspectNow by rememberUpdatedState(videoAspect)
    Box(
        modifier
            .onSizeChanged { sz ->
                // Only a real video surface defines image coordinates for tracking.
                aspectNow?.let { camera.viewport = VideoViewport(sz.width.toFloat(), sz.height.toFloat(), it) }
            }
            .pointerInput(camera) {
                awaitEachGesture {
                    val down = awaitFirstDown(requireUnconsumed = false)
                    aspectNow?.let { a -> camera.viewport = VideoViewport(size.width.toFloat(), size.height.toFloat(), a) }
                    camera.pointerDown(down.position.x, down.position.y)
                    try {
                        while (true) {
                            val event = awaitPointerEvent()
                            val pressed = event.changes.filter { it.pressed }
                            if (pressed.isEmpty()) {
                                val last = event.changes.firstOrNull()?.position ?: down.position
                                camera.pointerUp(last.x, last.y)
                                break
                            }
                            val cx = pressed.map { it.position.x }.average().toFloat()
                            val cy = pressed.map { it.position.y }.average().toFloat()
                            camera.pointerMove(pressed.size, cx, cy)
                            event.changes.forEach { if (it.positionChanged()) it.consume() }
                        }
                    } catch (e: CancellationException) {
                        camera.pointerCancel()
                        throw e
                    }
                }
            }
            .pointerInput(camera) {
                awaitPointerEventScope {
                    while (true) {
                        val e = awaitPointerEvent()
                        if (e.type == PointerEventType.Scroll) {
                            camera.wheel(e.changes.fold(0f) { acc, c -> acc + c.scrollDelta.y })
                            e.changes.forEach { it.consume() }
                        }
                    }
                }
            },
    )
}

/**
 * Only two things are drawn over the live picture: the camera stream indicator and TRACK STOP.
 * The camera's own OSD (burnt into the RTSP picture) is untouched.
 */
@Composable
private fun VideoOverlay(snap: GcsSnapshot, camera: CameraController, compact: Boolean) {
    val (camLabel, camOk) = cameraStreamIndicator(snap.video, snap.nowMs)
    val (stopState, stopText) = stopTrackOutcome(snap.cameraUi.tracking, snap.gimbal, snap.cameraConnected, snap.nowMs)
    Box(Modifier.fillMaxSize().padding(if (compact) 4.dp else 8.dp)) {
        Row(
            Modifier.align(Alignment.TopStart).background(Color(0x99000000), RoundedCornerShape(4.dp)).padding(horizontal = 6.dp, vertical = 2.dp).testTag("cam_status"),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            StatusDot(if (camOk) Sw.Ok else if (snap.video.state == VideoState.TEST_PATTERN) Sw.Sim else Sw.Critical)
            Text(" $camLabel", color = if (camOk) Sw.Ok else if (snap.video.state == VideoState.TEST_PATTERN) Sw.Sim else Sw.Critical,
                fontSize = if (compact) 10.sp else 12.sp, fontWeight = FontWeight.Bold, fontFamily = FontFamily.Monospace)
        }
        if (compact) return@Box
        Column(Modifier.align(Alignment.TopEnd), horizontalAlignment = Alignment.End) {
            ChipButton(
                if (stopState.busy) "STOPPING…" else "TRACK STOP", Sw.Critical, false,
                enabled = !stopState.busy, tag = "btn_track_stop",
            ) { camera.stopTracking() }
            if (stopText.isNotBlank()) {
                val c = when (stopState) {
                    StopTrackState.CONFIRMED -> Sw.Ok
                    StopTrackState.PENDING -> Sw.Text
                    StopTrackState.NO_FEEDBACK, StopTrackState.NOT_CONFIRMED -> Sw.Warn
                    else -> Sw.Critical
                }
                Text(stopText, color = c, fontSize = 11.sp, fontFamily = FontFamily.Monospace,
                    modifier = Modifier.padding(top = 2.dp).background(Color(0x99000000), RoundedCornerShape(3.dp)).padding(horizontal = 4.dp).testTag("track_stop_result"))
            }
        }
    }
}

@Composable
private fun ChipButton(label: String, color: Color, selected: Boolean, enabled: Boolean, tag: String, onClick: () -> Unit) {
    val c = if (enabled) color else Sw.TextDim
    Box(
        Modifier
            .height(30.dp)
            .clip(RoundedCornerShape(5.dp))
            .background(if (selected) c.copy(alpha = 0.85f) else Color.Black.copy(alpha = 0.6f))
            .border(1.dp, c, RoundedCornerShape(5.dp))
            .clickable(enabled = enabled, onClick = onClick)
            .padding(horizontal = 8.dp)
            .testTag(tag),
        contentAlignment = Alignment.Center,
    ) {
        Text(label, color = if (selected) Color.Black else c, fontWeight = FontWeight.Bold, fontSize = 11.sp, maxLines = 1)
    }
}

@Composable
private fun NoVideoPlaceholder(message: String) {
    Box(Modifier.fillMaxSize().background(Color(0xFF05070C)), contentAlignment = Alignment.Center) {
        Text(message, color = Sw.Warn, fontSize = 13.sp, fontFamily = FontFamily.Monospace)
    }
}

/** Generated test pattern for simulation; labelled as simulated in the overlay. */
@Composable
private fun TestPattern() {
    val t = rememberInfiniteTransition(label = "pattern")
    val phase by t.animateFloat(0f, 1f, infiniteRepeatable(tween(4000, easing = LinearEasing), RepeatMode.Restart), label = "phase")
    val bars = listOf(Color(0xFFC0C0C0), Color(0xFFC0C000), Color(0xFF00C0C0), Color(0xFF00C000), Color(0xFFC000C0), Color(0xFFC00000), Color(0xFF0000C0))
    Canvas(Modifier.fillMaxSize()) {
        val w = size.width / bars.size
        bars.forEachIndexed { i, c -> drawRect(c.copy(alpha = 0.35f), Offset(i * w, 0f), androidx.compose.ui.geometry.Size(w, size.height)) }
        val x = phase * size.width
        drawRect(Color.White.copy(alpha = 0.25f), Offset(x, 0f), androidx.compose.ui.geometry.Size(6f, size.height))
    }
    Box(Modifier.fillMaxSize(), contentAlignment = Alignment.TopCenter) {
        Text("SIMULATED TEST PATTERN", color = Sw.Sim, fontSize = 12.sp, modifier = Modifier.padding(top = 6.dp), fontWeight = FontWeight.Bold)
    }
}
