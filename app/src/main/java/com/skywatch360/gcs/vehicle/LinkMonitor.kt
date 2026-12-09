package com.skywatch360.gcs.vehicle

import com.skywatch360.gcs.logging.EventLog
import com.skywatch360.gcs.logging.LogCategory
import com.skywatch360.gcs.mavlink.LinkStats

/** Rates over the last diagnostics window, for the UI. */
data class LinkRates(val packetsPerS: Double = 0.0, val framesPerS: Double = 0.0, val heartbeatsPerS: Double = 0.0)

/**
 * MAVLink link diagnostics: heartbeat gaps, health transitions (with outage and recovery time)
 * and a periodic reception summary. It only observes and logs; it never changes link health.
 */
class LinkMonitor(
    private val log: EventLog,
    private val windowMs: Long = 10_000,
    private val gapWarnMs: Long = 1_800,
) {
    private var lastHbMs = 0L
    private var statsAtLastHb: LinkStats? = null
    private var health: LinkHealth? = null
    private var leftConnectedMs = 0L
    private var windowStartMs = 0L
    private var windowBase = LinkStats()
    private var hbInWindow = 0
    var rates = LinkRates()
        private set

    /** Called for every heartbeat accepted from the configured vehicle. */
    fun onVehicleHeartbeat(nowMs: Long, stats: LinkStats) {
        hbInWindow++
        val prev = statsAtLastHb
        if (lastHbMs != 0L && prev != null) {
            val gap = nowMs - lastHbMs
            if (gap > gapWarnMs) {
                log.warn(
                    LogCategory.MAVLINK,
                    "Heartbeat gap ${gap} ms: during gap ${stats.packetsIn - prev.packetsIn} datagrams, " +
                        "${stats.parser.framesOk - prev.parser.framesOk} frames, ${stats.parser.crcErrors - prev.parser.crcErrors} CRC errors, " +
                        "${stats.parser.droppedBytes - prev.parser.droppedBytes} dropped bytes, ${stats.parser.reassembled - prev.parser.reassembled} reassembled",
                )
            }
        }
        lastHbMs = nowMs
        statsAtLastHb = stats
    }

    /** Called at the GCS tick rate with the current health and counters. */
    fun onTick(nowMs: Long, h: LinkHealth, v: VehicleState, stats: LinkStats) {
        val old = health
        if (old != null && old != h) {
            val hbAge = if (v.lastHeartbeatMs == 0L) "never" else "${nowMs - v.lastHeartbeatMs} ms"
            val rxAge = if (stats.lastRxMs == 0L) "never" else "${nowMs - stats.lastRxMs} ms"
            when {
                old == LinkHealth.CONNECTED -> {
                    leftConnectedMs = nowMs
                    log.warn(LogCategory.MAVLINK, "Link $old -> $h: last vehicle heartbeat $hbAge ago, last datagram $rxAge ago, " +
                        "rx ${stats.packetsIn} pkts, CRC errors ${stats.parser.crcErrors}, receive errors ${stats.receiveErrors}")
                }
                h == LinkHealth.CONNECTED && leftConnectedMs != 0L ->
                    log.info(LogCategory.MAVLINK, "Link $old -> CONNECTED: recovered after ${nowMs - leftConnectedMs} ms")
                else -> log.info(LogCategory.MAVLINK, "Link $old -> $h (last heartbeat $hbAge ago, last datagram $rxAge ago)")
            }
        }
        health = h

        if (windowStartMs == 0L) {
            windowStartMs = nowMs
            windowBase = stats
            hbInWindow = 0
        } else if (nowMs - windowStartMs >= windowMs) {
            val s = (nowMs - windowStartMs) / 1000.0
            val pkts = stats.packetsIn - windowBase.packetsIn
            val frames = stats.parser.framesOk - windowBase.parser.framesOk
            rates = LinkRates(pkts / s, frames / s, hbInWindow / s)
            if (pkts > 0 || h != LinkHealth.NO_LINK) {
                log.debug(
                    LogCategory.MAVLINK,
                    "Rx %.1f pkt/s, %.1f frames/s, %d heartbeats in %.0f s; CRC err %d, dropped bytes %d, reassembled %d, unknown %d, foreign %d, rx errors %d"
                        .format(
                            rates.packetsPerS, rates.framesPerS, hbInWindow, s,
                            stats.parser.crcErrors - windowBase.parser.crcErrors, stats.parser.droppedBytes - windowBase.parser.droppedBytes,
                            stats.parser.reassembled - windowBase.parser.reassembled, stats.parser.unknownMessages - windowBase.parser.unknownMessages,
                            stats.droppedForeignPeer - windowBase.droppedForeignPeer, stats.receiveErrors - windowBase.receiveErrors,
                        ),
                )
            }
            windowStartMs = nowMs
            windowBase = stats
            hbInWindow = 0
        }
    }

    /** Link restarted (new endpoint): counters start again from zero. */
    fun reset() {
        lastHbMs = 0
        statsAtLastHb = null
        windowStartMs = 0
        hbInWindow = 0
    }
}
