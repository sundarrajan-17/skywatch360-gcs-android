package com.skywatch360.gcs.mavlink

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Regression for the periodic STALE link: serial-to-UDP bridges cut the MAVLink byte stream into
 * fixed-size datagrams, so frames are split across datagrams. The parser must keep the partial
 * frame between feeds (it used to be reset after every datagram, losing the split frame).
 */
class ParserReassemblyTest {
    private val enc = MavlinkEncoder(1, 1)
    private fun stream(n: Int): ByteArray = (0 until n).map {
        if (it % 3 == 0) enc.encode(Heartbeat(4, 2, MavAutopilot.ARDUPILOTMEGA, 0x81, 4))
        else enc.encode(GlobalPositionInt(it.toLong(), 473977000, 85456000, 500000, 20000, 10, 0, 0, 9000))
    }.reduce { a, b -> a + b }

    @Test fun frameSplitAtEveryPossibleByteIsStillDecoded() {
        val hb = enc.encode(Heartbeat(4, 2, MavAutopilot.ARDUPILOTMEGA, 0x81, 4))
        for (cut in 1 until hb.size) {
            val p = MavlinkParser()
            val got = mutableListOf<MavFrame>()
            p.feed(hb.copyOfRange(0, cut)) { got += it }
            assertTrue("no frame before the rest arrives (cut $cut)", got.isEmpty())
            p.feed(hb.copyOfRange(cut, hb.size)) { got += it }
            assertEquals("cut $cut", Heartbeat.ID, got.single().msgId)
        }
    }

    @Test fun bridgeChunkedStreamLosesNoFrames() {
        val data = stream(300)
        for (chunk in listOf(17, 64, 100, 128, 251)) {
            val p = MavlinkParser()
            var frames = 0
            var hbs = 0
            var i = 0
            while (i < data.size) {
                val n = minOf(chunk, data.size - i)
                p.feed(data.copyOfRange(i, i + n)) { frames++; if (it.msgId == Heartbeat.ID) hbs++ }
                i += n
            }
            assertEquals("chunk $chunk", 300, frames)
            assertEquals("chunk $chunk", 100, hbs)
            assertEquals("chunk $chunk", 0L, p.stats.crcErrors)
            assertTrue("chunk $chunk counts reassembled frames", p.stats.reassembled > 0)
        }
    }

    @Test fun garbageAndFalseStartBytesDelayButDoNotLoseFrames() {
        val hb = enc.encode(Heartbeat(4, 2, MavAutopilot.ARDUPILOTMEGA, 0x81, 4))
        val p = MavlinkParser()
        var frames = 0
        // 0xFD 0x7F looks like a v2 header announcing 127 payload bytes: the parser must wait for
        // that many bytes, reject the CRC and resync one byte later without losing real frames.
        p.feed(byteArrayOf(0x01, 0xFD.toByte(), 0x7F) + hb.copyOfRange(0, 5)) { frames++ }
        p.feed(hb.copyOfRange(5, hb.size) + byteArrayOf(0x33) + hb) { frames++ }
        repeat(8) { p.feed(hb) { frames++ } } // following live traffic
        assertEquals(10, frames)
        assertTrue(p.stats.crcErrors + p.stats.droppedBytes + p.stats.unknownMessages >= 1)
    }
}
