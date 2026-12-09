package com.skywatch360.gcs.mavlink

import java.nio.ByteBuffer
import java.nio.ByteOrder

/** CRC-16/MCRF4XX ("X.25") as used by MAVLink. */
object MavlinkCrc {
    const val INIT = 0xFFFF

    fun accumulate(byte: Int, crc: Int): Int {
        var tmp = (byte and 0xFF) xor (crc and 0xFF)
        tmp = (tmp xor (tmp shl 4)) and 0xFF
        return ((crc ushr 8) xor (tmp shl 8) xor (tmp shl 3) xor (tmp ushr 4)) and 0xFFFF
    }

    fun compute(bytes: ByteArray, offset: Int = 0, length: Int = bytes.size - offset, init: Int = INIT): Int {
        var crc = init
        for (i in offset until offset + length) crc = accumulate(bytes[i].toInt(), crc)
        return crc
    }
}

class MavFrame(
    val version: Int,
    val seq: Int,
    val sysId: Int,
    val compId: Int,
    val msgId: Int,
    val payload: ByteArray,
    val signed: Boolean,
)

/** Little-endian sequential reader that zero-pads truncated MAVLink 2 payloads to [fullLength]. */
class PayloadReader(payload: ByteArray, fullLength: Int) {
    private val buf: ByteBuffer = ByteBuffer.wrap(payload.copyOf(maxOf(fullLength, payload.size))).order(ByteOrder.LITTLE_ENDIAN)

    fun u8(): Int = buf.get().toInt() and 0xFF
    fun i8(): Int = buf.get().toInt()
    fun u16(): Int = buf.short.toInt() and 0xFFFF
    fun i16(): Int = buf.short.toInt()
    fun u32(): Long = buf.int.toLong() and 0xFFFFFFFFL
    fun i32(): Int = buf.int
    fun u64(): Long = buf.long
    fun f32(): Float = buf.float
    fun chars(n: Int): String {
        val raw = ByteArray(n).also { buf.get(it) }
        val end = raw.indexOf(0).let { if (it < 0) n else it }
        return String(raw, 0, end, Charsets.US_ASCII)
    }
}

class PayloadWriter(length: Int) {
    private val buf: ByteBuffer = ByteBuffer.allocate(length).order(ByteOrder.LITTLE_ENDIAN)

    fun u8(v: Int) = apply { buf.put(v.toByte()) }
    fun u16(v: Int) = apply { buf.putShort(v.toShort()) }
    fun u32(v: Long) = apply { buf.putInt(v.toInt()) }
    fun i32(v: Int) = apply { buf.putInt(v) }
    fun u64(v: Long) = apply { buf.putLong(v) }
    fun f32(v: Float) = apply { buf.putFloat(v) }
    fun chars(s: String, n: Int) = apply {
        val b = s.toByteArray(Charsets.US_ASCII)
        for (i in 0 until n) buf.put(if (i < b.size) b[i] else 0)
    }

    fun bytes(): ByteArray = buf.array()
}

data class ParserStats(
    val framesOk: Long = 0,
    val crcErrors: Long = 0,
    val unknownMessages: Long = 0,
    val droppedBytes: Long = 0,
    /** Frames completed from bytes carried over from an earlier datagram/read (split frames). */
    val reassembled: Long = 0,
)

/**
 * Streaming MAVLink v1/v2 parser. Frames whose message ID is not in [MavMessages] are
 * skipped and counted: their CRC cannot be checked without CRC_EXTRA, so a skip is only taken
 * when the next frame start lines up (or the buffer ends there). On a CRC failure the parser
 * advances one byte and resynchronises.
 *
 * Partial frames are kept between [feed] calls: serial-to-UDP bridges and radio modems cut the
 * byte stream at arbitrary points, so one MAVLink frame may arrive in two datagrams.
 */
class MavlinkParser {
    private var buf = ByteArray(4096)
    private var len = 0
    var stats = ParserStats()
        private set

    fun feed(data: ByteArray, count: Int = data.size, onFrame: (MavFrame) -> Unit) {
        val carried = len
        ensureCapacity(len + count)
        System.arraycopy(data, 0, buf, len, count)
        len += count
        var pos = 0
        while (true) {
            while (pos < len && !isStx(buf[pos])) {
                pos++; stats = stats.copy(droppedBytes = stats.droppedBytes + 1)
            }
            if (len - pos < 3) break
            val v2 = (buf[pos].toInt() and 0xFF) == STX_V2
            val payloadLen = buf[pos + 1].toInt() and 0xFF
            val headerLen = if (v2) 10 else 6
            val signed = v2 && (buf[pos + 2].toInt() and 0x01) != 0
            val total = headerLen + payloadLen + 2 + if (signed) 13 else 0
            if (len - pos < total) break
            val msgId: Int
            val seq: Int
            val sys: Int
            val comp: Int
            if (v2) {
                seq = u(pos + 4); sys = u(pos + 5); comp = u(pos + 6)
                msgId = u(pos + 7) or (u(pos + 8) shl 8) or (u(pos + 9) shl 16)
            } else {
                seq = u(pos + 2); sys = u(pos + 3); comp = u(pos + 4); msgId = u(pos + 5)
            }
            val spec = MavMessages.spec(msgId)
            if (spec == null) {
                val next = pos + total
                if (next < len && !isStx(buf[next])) {
                    // Probably a false start byte inside other data: do not skip a whole "frame".
                    stats = stats.copy(droppedBytes = stats.droppedBytes + 1)
                    pos += 1
                    continue
                }
                stats = stats.copy(unknownMessages = stats.unknownMessages + 1)
                pos += total
                continue
            }
            var crc = MavlinkCrc.compute(buf, pos + 1, headerLen - 1 + payloadLen)
            crc = MavlinkCrc.accumulate(spec.crcExtra, crc)
            val got = u(pos + headerLen + payloadLen) or (u(pos + headerLen + payloadLen + 1) shl 8)
            if (crc != got) {
                stats = stats.copy(crcErrors = stats.crcErrors + 1)
                pos += 1
                continue
            }
            val payload = buf.copyOfRange(pos + headerLen, pos + headerLen + payloadLen)
            stats = stats.copy(framesOk = stats.framesOk + 1, reassembled = stats.reassembled + if (pos < carried) 1 else 0)
            pos += total
            onFrame(MavFrame(if (v2) 2 else 1, seq, sys, comp, msgId, payload, signed))
        }
        System.arraycopy(buf, pos, buf, 0, len - pos)
        len -= pos
    }

    fun reset() {
        len = 0
    }

    fun resetStats() {
        stats = ParserStats()
    }

    private fun u(i: Int) = buf[i].toInt() and 0xFF
    private fun isStx(b: Byte) = (b.toInt() and 0xFF).let { it == STX_V2 || it == STX_V1 }
    private fun ensureCapacity(n: Int) {
        if (n > buf.size) buf = buf.copyOf(maxOf(n, buf.size * 2))
    }

    companion object {
        const val STX_V2 = 0xFD
        const val STX_V1 = 0xFE
    }
}

/** Encodes MAVLink 2 frames (unsigned) with trailing-zero payload truncation. */
class MavlinkEncoder(@Volatile var sysId: Int, @Volatile var compId: Int) {
    private var seq = 0

    @Synchronized
    fun encode(msg: MavMessage): ByteArray {
        val spec = requireNotNull(MavMessages.spec(msg.msgId)) { "No spec for message ${msg.msgId}" }
        val full = msg.toPayload()
        var n = full.size
        while (n > 1 && full[n - 1].toInt() == 0) n--
        val frame = ByteArray(10 + n + 2)
        frame[0] = MavlinkParser.STX_V2.toByte()
        frame[1] = n.toByte()
        frame[2] = 0
        frame[3] = 0
        frame[4] = seq.toByte()
        frame[5] = sysId.toByte()
        frame[6] = compId.toByte()
        frame[7] = (msg.msgId and 0xFF).toByte()
        frame[8] = ((msg.msgId shr 8) and 0xFF).toByte()
        frame[9] = ((msg.msgId shr 16) and 0xFF).toByte()
        System.arraycopy(full, 0, frame, 10, n)
        var crc = MavlinkCrc.compute(frame, 1, 9 + n)
        crc = MavlinkCrc.accumulate(spec.crcExtra, crc)
        frame[10 + n] = (crc and 0xFF).toByte()
        frame[11 + n] = ((crc shr 8) and 0xFF).toByte()
        seq = (seq + 1) and 0xFF
        return frame
    }
}
