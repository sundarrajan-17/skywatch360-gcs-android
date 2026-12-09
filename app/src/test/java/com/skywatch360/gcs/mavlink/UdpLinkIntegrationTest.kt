package com.skywatch360.gcs.mavlink

import com.skywatch360.gcs.logging.EventLog
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.async
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.net.DatagramPacket
import java.net.DatagramSocket
import java.net.InetAddress
import java.net.InetSocketAddress

/** Real loopback sockets: client mode, foreign-peer filtering and restart without duplicate loops. */
class UdpLinkIntegrationTest {
    private fun peerSocket() = DatagramSocket(InetSocketAddress(InetAddress.getLoopbackAddress(), 0)).apply { soTimeout = 3000 }

    @Test fun clientModeSendsAndReceives() = runBlocking {
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
        val sim = peerSocket()
        val link = UdpMavlinkLink(scope, EventLog()) { System.nanoTime() / 1_000_000 }
        try {
            link.start(UdpEndpoint(0, "127.0.0.1", sim.localPort, acceptAnyPeer = false))
            withTimeout(3000) { while (link.state.value != LinkState.LISTENING) delay(10) }
            val gcsEnc = MavlinkEncoder(255, 190)
            assertTrue(link.send(gcsEnc.encode(Heartbeat(0, MavType.GCS, MavAutopilot.INVALID, 0, 4))))
            val buf = ByteArray(300)
            val pkt = DatagramPacket(buf, buf.size)
            sim.receive(pkt)
            val got = mutableListOf<MavFrame>()
            MavlinkParser().feed(buf, pkt.length) { got += it }
            assertEquals(Heartbeat.ID, got.single().msgId)

            val vehicleEnc = MavlinkEncoder(1, 1)
            val frame = vehicleEnc.encode(Heartbeat(4, 2, MavAutopilot.ARDUPILOTMEGA, 0x81, 4))
            val received = scope.async { link.frames.first() }
            delay(50)
            sim.send(DatagramPacket(frame, frame.size, pkt.socketAddress))
            assertEquals(1, withTimeout(3000) { received.await() }.sysId)
        } finally {
            link.stop(); sim.close(); scope.cancel()
        }
    }

    @Test fun dropsDatagramsFromForeignPeer() = runBlocking {
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
        val sim = peerSocket()
        val link = UdpMavlinkLink(scope, EventLog()) { System.nanoTime() / 1_000_000 }
        try {
            // Configured peer is an address we never send from.
            link.start(UdpEndpoint(0, "127.0.0.2", 9, acceptAnyPeer = false))
            withTimeout(3000) { while (link.state.value != LinkState.LISTENING) delay(10) }
            val port = withTimeout(3000) { var p = 0; while (p == 0) { p = link.boundPort(); delay(10) }; p }
            val frame = MavlinkEncoder(1, 1).encode(Heartbeat(4, 2, 3, 0, 4))
            sim.send(DatagramPacket(frame, frame.size, InetSocketAddress(InetAddress.getLoopbackAddress(), port)))
            withTimeout(3000) { while (link.stats.value.droppedForeignPeer == 0L) delay(10) }
            assertEquals(0L, link.stats.value.packetsIn)
        } finally {
            link.stop(); sim.close(); scope.cancel()
        }
    }

    /** Regression (periodic STALE): a heartbeat split across two datagrams must still arrive. */
    @Test fun frameSplitAcrossDatagramsIsReassembled() = runBlocking {
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
        val sim = peerSocket()
        val link = UdpMavlinkLink(scope, EventLog()) { System.nanoTime() / 1_000_000 }
        try {
            link.start(UdpEndpoint(0, "127.0.0.1", sim.localPort, acceptAnyPeer = false))
            withTimeout(3000) { while (link.state.value != LinkState.LISTENING) delay(10) }
            val port = withTimeout(3000) { var p = 0; while (p == 0) { p = link.boundPort(); delay(10) }; p }
            val to = InetSocketAddress(InetAddress.getLoopbackAddress(), port)
            val hb = MavlinkEncoder(1, 1).encode(Heartbeat(4, 2, MavAutopilot.ARDUPILOTMEGA, 0x81, 4))
            val received = scope.async { link.frames.first() }
            delay(50)
            sim.send(DatagramPacket(hb, 0, 7, to))
            delay(30)
            sim.send(DatagramPacket(hb, 7, hb.size - 7, to))
            assertEquals(Heartbeat.ID, withTimeout(3000) { received.await() }.msgId)
            assertEquals(2L, link.stats.value.packetsIn)
            assertTrue(link.stats.value.parser.reassembled >= 1)
        } finally {
            link.stop(); sim.close(); scope.cancel()
        }
    }

    @Test fun restartKeepsSingleReceiver() = runBlocking {
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
        val link = UdpMavlinkLink(scope, EventLog()) { 0 }
        try {
            repeat(5) { link.start(UdpEndpoint(0, "127.0.0.1", 9, false)) }
            withTimeout(3000) { while (link.state.value != LinkState.LISTENING || link.activeReceivers() != 1) delay(10) }
            delay(1500) // cancelled loops have had time to exit; none may linger
            assertEquals(1, link.activeReceivers())
        } finally {
            link.stop(); scope.cancel()
        }
    }
}
