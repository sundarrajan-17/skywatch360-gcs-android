package com.skywatch360.gcs.camera

import com.skywatch360.gcs.logging.EventLog
import com.skywatch360.gcs.logging.LogCategory
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.channels.BufferOverflow
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharedFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import java.io.OutputStream
import java.net.InetSocketAddress
import java.net.Socket
import java.net.SocketTimeoutException

enum class CameraLinkState(val label: String) {
    DISABLED("DISABLED"),
    CONNECTING("CONNECTING"),
    CONNECTED("CONNECTED"),
    DISCONNECTED("DISCONNECTED"),
    PROTOCOL_UNAVAILABLE("PROTOCOL NOT IMPLEMENTED"),
}

/** Camera/gimbal command channel. */
interface ViewproCameraClient {
    val protocol: CameraProtocol
    val state: StateFlow<CameraLinkState>
    val status: StateFlow<GimbalStatus>
    val events: SharedFlow<CameraEvent>
    val lastError: StateFlow<String>
    fun connect(host: String, port: Int)
    fun disconnect()
    suspend fun send(cmd: CameraCommand): Boolean
}

/**
 * TCP client (GCS is the client, camera the server) with automatic reconnect. Before an
 * intentional disconnect it sends StopMotion/ZoomStop: closing a socket is not assumed to stop
 * the gimbal.
 */
class TcpCameraClient(
    override val protocol: CameraProtocol,
    private val scope: CoroutineScope,
    private val log: EventLog,
    private val nowMs: () -> Long,
    private val connectTimeoutMs: Int = 3000,
) : ViewproCameraClient {
    private val _state = MutableStateFlow(CameraLinkState.DISABLED)
    override val state: StateFlow<CameraLinkState> = _state.asStateFlow()
    private val _status = MutableStateFlow(GimbalStatus())
    override val status: StateFlow<GimbalStatus> = _status.asStateFlow()
    private val _events = MutableSharedFlow<CameraEvent>(extraBufferCapacity = 64, onBufferOverflow = BufferOverflow.DROP_OLDEST)
    override val events: SharedFlow<CameraEvent> = _events
    private val _lastError = MutableStateFlow("")
    override val lastError: StateFlow<String> = _lastError.asStateFlow()
    private val _framesIn = MutableStateFlow(0L)
    /** Checksum-valid frames received from the camera, status frames included (diagnostics). */
    val framesIn: StateFlow<Long> = _framesIn.asStateFlow()

    private val writeLock = Mutex()
    @Volatile private var socket: Socket? = null
    @Volatile private var output: OutputStream? = null
    private var job: Job? = null

    @Synchronized
    override fun connect(host: String, port: Int) {
        job?.cancel()
        closeSocket()
        if (!protocol.implemented) {
            _state.value = CameraLinkState.PROTOCOL_UNAVAILABLE
            _lastError.value = "${protocol.name}: protocol adapter not implemented; refusing to send unverified frames"
            log.warn(LogCategory.CAMERA, _lastError.value)
            return
        }
        job = scope.launch(Dispatchers.IO) {
            var backoff = 1000L
            while (isActive) {
                var poller: Job? = null
                _state.value = CameraLinkState.CONNECTING
                try {
                    val s = Socket().apply {
                        tcpNoDelay = true
                        soTimeout = 1000
                        connect(InetSocketAddress(host, port), connectTimeoutMs)
                    }
                    socket = s
                    output = s.getOutputStream()
                    protocol.reset()
                    _state.value = CameraLinkState.CONNECTED
                    _lastError.value = ""
                    log.info(LogCategory.CAMERA, "Camera TCP connected $host:$port (${protocol.name})")
                    backoff = 1000L
                    if (protocol.capabilities.statusFeedback) {
                        // The camera reports angles, zoom, sensor and tracker state only when asked.
                        poller = launch {
                            while (isActive) {
                                send(CameraCommand.RequestStatus)
                                delay(STATUS_POLL_MS)
                                val st = _status.value
                                if (st.reported && nowMs() - st.updatedMs > STATUS_STALE_MS) _status.value = st.copy(reported = false)
                            }
                        }
                    }
                    val input = s.getInputStream()
                    val buf = ByteArray(1024)
                    while (isActive) {
                        val n = try {
                            input.read(buf)
                        } catch (_: SocketTimeoutException) {
                            continue
                        }
                        if (n < 0) throw java.io.IOException("camera closed connection")
                        for (ev in protocol.decode(buf, n, nowMs())) {
                            if (ev is CameraEvent.Status) _status.value = ev.status
                            if (ev is CameraEvent.Malformed) log.warn(LogCategory.CAMERA, "Malformed camera data: ${ev.raw.take(80)}")
                            if (ev is CameraEvent.Frame || ev is CameraEvent.Status) _framesIn.value++
                            _events.tryEmit(ev)
                        }
                    }
                } catch (e: Exception) {
                    if (!isActive) break
                    _lastError.value = e.message ?: e.javaClass.simpleName
                    log.warn(LogCategory.CAMERA, "Camera link lost: ${_lastError.value}; retry in ${backoff} ms")
                } finally {
                    poller?.cancel()
                    closeSocket()
                }
                _state.value = CameraLinkState.DISCONNECTED
                _status.value = _status.value.copy(reported = false)
                delay(backoff)
                backoff = (backoff * 2).coerceAtMost(8000)
            }
        }
    }

    override fun disconnect() {
        scope.launch {
            if (_state.value == CameraLinkState.CONNECTED) {
                send(CameraCommand.StopMotion)
                send(CameraCommand.ZoomStop)
            }
            synchronized(this@TcpCameraClient) {
                job?.cancel()
                job = null
                closeSocket()
                _state.value = CameraLinkState.DISABLED
            }
        }
    }

    override suspend fun send(cmd: CameraCommand): Boolean {
        if (!protocol.capabilities.supports(cmd)) {
            log.warn(LogCategory.CAMERA, "Unsupported camera command rejected: $cmd")
            return false
        }
        val bytes = protocol.encode(cmd) ?: return false
        val out = output ?: return false
        return withContext(Dispatchers.IO) {
            writeLock.withLock {
                try {
                    out.write(bytes)
                    out.flush()
                    true
                } catch (e: Exception) {
                    _lastError.value = "send failed: ${e.message}"
                    closeSocket()
                    false
                }
            }
        }
    }

    private companion object {
        const val STATUS_POLL_MS = 200L
        const val STATUS_STALE_MS = 2000L
    }

    private fun closeSocket() {
        runCatching { socket?.close() }
        socket = null
        output = null
    }
}
