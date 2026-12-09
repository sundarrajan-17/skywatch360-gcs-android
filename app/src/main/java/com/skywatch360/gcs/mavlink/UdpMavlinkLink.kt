package com.skywatch360.gcs.mavlink

import com.skywatch360.gcs.logging.EventLog
import com.skywatch360.gcs.logging.LogCategory
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.channels.BufferOverflow
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharedFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.net.DatagramPacket
import java.net.DatagramSocket
import java.net.InetAddress
import java.net.InetSocketAddress
import java.net.SocketTimeoutException

/**
 * @param localPort UDP port to bind (0 = ephemeral, typical when [remoteHost] is set).
 * @param remoteHost fixed peer. Blank = "server" mode: reply to whoever last sent a valid frame.
 * @param acceptAnyPeer when false and [remoteHost] is set, datagrams from other addresses are dropped.
 */
data class UdpEndpoint(
    val localPort: Int,
    val remoteHost: String,
    val remotePort: Int,
    val acceptAnyPeer: Boolean,
)

enum class LinkState { STOPPED, OPENING, LISTENING, RECEIVING, ERROR }

data class LinkStats(
    val packetsIn: Long = 0,
    val packetsOut: Long = 0,
    val droppedForeignPeer: Long = 0,
    val sendErrors: Long = 0,
    val receiveErrors: Long = 0,
    val lastRxMs: Long = 0,
    val peer: String = "",
    val parser: ParserStats = ParserStats(),
    val lastError: String = "",
)

/**
 * MAVLink over UDP. Exactly one receive loop exists at any time: [start] cancels and closes the
 * previous loop and socket before opening a new one. "RECEIVING" only means datagrams arrive;
 * vehicle presence is decided from heartbeats by the vehicle repository.
 */
class UdpMavlinkLink(
    private val scope: CoroutineScope,
    private val log: EventLog,
    private val nowMs: () -> Long,
) {
    private val _state = MutableStateFlow(LinkState.STOPPED)
    val state: StateFlow<LinkState> = _state.asStateFlow()
    private val _stats = MutableStateFlow(LinkStats())
    val stats: StateFlow<LinkStats> = _stats.asStateFlow()
    private val _frames = MutableSharedFlow<MavFrame>(extraBufferCapacity = 512, onBufferOverflow = BufferOverflow.DROP_OLDEST)
    val frames: SharedFlow<MavFrame> = _frames

    @Volatile private var socket: DatagramSocket? = null
    @Volatile private var peer: InetSocketAddress? = null
    private var job: Job? = null

    @Synchronized
    fun start(endpoint: UdpEndpoint) {
        stop()
        _stats.value = LinkStats()
        job = scope.launch(Dispatchers.IO) {
            while (isActive) {
                _state.value = LinkState.OPENING
                val s = try {
                    DatagramSocket(null).apply {
                        reuseAddress = true
                        soTimeout = 500
                        bind(InetSocketAddress(endpoint.localPort))
                    }
                } catch (e: Exception) {
                    fail("UDP bind ${endpoint.localPort} failed: ${e.message}")
                    delay(2000)
                    continue
                }
                socket = s
                val fixedPeer = endpoint.remoteHost.takeIf { it.isNotBlank() }?.let {
                    try {
                        InetSocketAddress(InetAddress.getByName(it), endpoint.remotePort)
                    } catch (e: Exception) {
                        fail("Cannot resolve ${endpoint.remoteHost}: ${e.message}")
                        null
                    }
                }
                peer = fixedPeer
                _state.value = LinkState.LISTENING
                log.info(LogCategory.MAVLINK, "UDP open local=${s.localPort} remote=${fixedPeer ?: "learn-from-first-packet"}")
                receiveLoop(s, endpoint, fixedPeer)
                s.close()
                if (isActive) delay(1000)
            }
        }
    }

    /**
     * In server mode, which received frames may set the reply address. Default: any frame. The
     * core restricts it to the detected vehicle, so another MAVLink system on the network cannot
     * redirect the GCS's commands.
     */
    @Volatile var peerFilter: (MavFrame) -> Boolean = { true }

    /** Local UDP port currently bound, 0 if none. */
    fun boundPort(): Int = socket?.localPort ?: 0

    /** Number of running receive loops (diagnostics/tests; must never exceed 1). */
    fun activeReceivers(): Int = receivers.get()

    private val receivers = java.util.concurrent.atomic.AtomicInteger(0)

    private suspend fun receiveLoop(s: DatagramSocket, endpoint: UdpEndpoint, fixedPeer: InetSocketAddress?) {
        receivers.incrementAndGet()
        try {
            receiveLoopInner(s, endpoint, fixedPeer)
        } finally {
            receivers.decrementAndGet()
        }
    }

    private suspend fun receiveLoopInner(s: DatagramSocket, endpoint: UdpEndpoint, fixedPeer: InetSocketAddress?) {
        // One stream parser per sender: a frame split across two datagrams from the same source is
        // reassembled; datagrams from different sources never mix their bytes.
        val parsers = LinkedHashMap<InetSocketAddress, MavlinkParser>()
        val buf = ByteArray(2048)
        val packet = DatagramPacket(buf, buf.size)
        while (currentCoroutineContext().isActive && !s.isClosed && socket === s) {
            try {
                packet.length = buf.size
                s.receive(packet)
            } catch (_: SocketTimeoutException) {
                continue
            } catch (e: Exception) {
                if (socket === s) {
                    _stats.value = _stats.value.copy(receiveErrors = _stats.value.receiveErrors + 1)
                    fail("UDP receive error: ${e.message}")
                }
                return
            }
            val from = InetSocketAddress(packet.address, packet.port)
            if (fixedPeer != null && !endpoint.acceptAnyPeer && packet.address != fixedPeer.address) {
                _stats.value = _stats.value.copy(droppedForeignPeer = _stats.value.droppedForeignPeer + 1)
                continue
            }
            val parser = parsers.getOrPut(from) {
                if (parsers.size >= MAX_SOURCES) parsers.remove(parsers.keys.first())
                MavlinkParser()
            }
            var gotFrame = false
            parser.feed(buf, packet.length) { frame ->
                if (!gotFrame && fixedPeer == null && peerFilter(frame)) gotFrame = true
                _frames.tryEmit(frame)
            }
            if (gotFrame && fixedPeer == null && peer != from) {
                peer = from
                log.info(LogCategory.MAVLINK, "UDP peer learned: $from")
            }
            _state.value = LinkState.RECEIVING
            _stats.value = _stats.value.copy(
                packetsIn = _stats.value.packetsIn + 1,
                lastRxMs = nowMs(),
                peer = (peer ?: from).toString(),
                parser = parser.stats.let { p ->
                    val prev = _stats.value.parser
                    ParserStats(
                        prev.framesOk + p.framesOk, prev.crcErrors + p.crcErrors,
                        prev.unknownMessages + p.unknownMessages, prev.droppedBytes + p.droppedBytes,
                        prev.reassembled + p.reassembled,
                    )
                },
            )
            parser.resetStats()
        }
    }

    /** Returns false if there is no socket or no known peer yet. Never blocks the caller's thread. */
    suspend fun send(bytes: ByteArray): Boolean = withContext(Dispatchers.IO) {
        val s = socket ?: return@withContext false
        val p = peer ?: return@withContext false
        try {
            s.send(DatagramPacket(bytes, bytes.size, p))
            _stats.value = _stats.value.copy(packetsOut = _stats.value.packetsOut + 1)
            true
        } catch (e: Exception) {
            _stats.value = _stats.value.copy(sendErrors = _stats.value.sendErrors + 1, lastError = e.message ?: "send")
            false
        }
    }

    @Synchronized
    fun stop() {
        job?.cancel()
        job = null
        socket?.close()
        socket = null
        peer = null
        _state.value = LinkState.STOPPED
    }

    private companion object {
        const val MAX_SOURCES = 8
    }

    private fun fail(msg: String) {
        _state.value = LinkState.ERROR
        _stats.value = _stats.value.copy(lastError = msg)
        log.warn(LogCategory.MAVLINK, msg)
    }
}
