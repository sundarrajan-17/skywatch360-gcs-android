package com.skywatch360.gcs.missions

import com.skywatch360.gcs.core.Geo
import com.skywatch360.gcs.core.LatLon
import com.skywatch360.gcs.logging.EventLog
import com.skywatch360.gcs.logging.LogCategory
import com.skywatch360.gcs.mavlink.MavCmd
import com.skywatch360.gcs.mavlink.MavFrameType
import com.skywatch360.gcs.mavlink.MavMessage
import com.skywatch360.gcs.mavlink.MissionAck
import com.skywatch360.gcs.mavlink.MissionCount
import com.skywatch360.gcs.mavlink.MissionItemInt
import com.skywatch360.gcs.mavlink.MissionRequest
import com.skywatch360.gcs.mavlink.MissionRequestInt
import com.skywatch360.gcs.mavlink.MissionRequestList
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withTimeoutOrNull

data class MissionItem(
    val seq: Int,
    val command: Int,
    val frame: Int,
    val lat: Double,
    val lon: Double,
    val alt: Double,
    val param1: Float = 0f,
    val param2: Float = 0f,
    val param3: Float = 0f,
    val param4: Float = 0f,
    val autocontinue: Boolean = true,
) {
    val isNav: Boolean get() = command in NAV_COMMANDS_WITH_POSITION
    val position: LatLon get() = LatLon(lat, lon)
    val label: String get() = MavCmd.name(command)

    fun toMessage(targetSystem: Int, targetComponent: Int) = MissionItemInt(
        param1, param2, param3, param4, (lat * 1e7).toInt(), (lon * 1e7).toInt(), alt.toFloat(), seq, command,
        targetSystem, targetComponent, frame, if (seq == 0) 1 else 0, if (autocontinue) 1 else 0,
    )

    companion object {
        val NAV_COMMANDS_WITH_POSITION = setOf(MavCmd.NAV_WAYPOINT, MavCmd.NAV_LOITER_UNLIM, MavCmd.NAV_LOITER_TIME, MavCmd.NAV_LAND, MavCmd.NAV_TAKEOFF)

        fun from(m: MissionItemInt) = MissionItem(
            m.seq, m.command, m.frame, m.x / 1e7, m.y / 1e7, m.z.toDouble(), m.param1, m.param2, m.param3, m.param4,
            m.autocontinue != 0,
        )
    }
}

enum class MissionOpState { IDLE, DOWNLOADING, UPLOADING, DONE, FAILED }

data class MissionStatus(
    val items: List<MissionItem> = emptyList(),
    val op: MissionOpState = MissionOpState.IDLE,
    val progress: Int = 0,
    val total: Int = 0,
    val message: String = "No mission loaded",
    val source: String = "",
)

/**
 * MAVLink mission micro-service (MISSION_ITEM_INT variant) for the main mission type.
 * ArduPilot stores the home position as item 0. Each step retries [retries] times before failing.
 */
class MissionProtocol(
    private val transmit: suspend (MavMessage) -> Boolean,
    private val log: EventLog,
    private val stepTimeoutMs: Long = 2500,
    private val retries: Int = 3,
) {
    private val inbox = Channel<MavMessage>(Channel.BUFFERED)
    private val mutex = Mutex()
    private val _status = MutableStateFlow(MissionStatus())
    val status: StateFlow<MissionStatus> = _status.asStateFlow()

    /** Feed mission messages from the target vehicle. */
    fun onMessage(msg: MavMessage) {
        if (msg is MissionCount || msg is MissionItemInt || msg is MissionAck || msg is MissionRequestInt || msg is MissionRequest) {
            inbox.trySend(msg)
        }
    }

    suspend fun download(sys: Int, comp: Int): Boolean = mutex.withLock {
        drain()
        _status.value = _status.value.copy(op = MissionOpState.DOWNLOADING, progress = 0, total = 0, message = "Requesting mission list")
        val count = request(MissionRequestList(sys, comp)) { it as? MissionCount }?.count
            ?: return fail("No MISSION_COUNT received")
        val items = ArrayList<MissionItem>(count)
        for (seq in 0 until count) {
            val item = request(MissionRequestInt(seq, sys, comp)) { (it as? MissionItemInt)?.takeIf { m -> m.seq == seq } }
                ?: return fail("Item $seq not received")
            items += MissionItem.from(item)
            _status.value = _status.value.copy(progress = seq + 1, total = count, message = "Downloading ${seq + 1}/$count")
        }
        transmit(MissionAck(sys, comp, MissionAck.MAV_MISSION_ACCEPTED))
        log.info(LogCategory.MISSION, "Mission downloaded: $count items")
        _status.value = MissionStatus(items, MissionOpState.DONE, count, count, "Downloaded $count items from vehicle", "vehicle")
        true
    }

    /** Loads a mission planned elsewhere (e.g. a .waypoints file). It is NOT on the vehicle until uploaded. */
    fun load(items: List<MissionItem>, source: String) {
        if (mutex.isLocked) return
        log.info(LogCategory.MISSION, "Mission loaded from $source: ${items.size} items (not yet uploaded)")
        _status.value = MissionStatus(items, MissionOpState.IDLE, 0, items.size, "Loaded ${items.size} items from $source — not on the vehicle until UPLOAD", source)
    }

    fun reportError(message: String) {
        log.warn(LogCategory.MISSION, message)
        _status.value = _status.value.copy(message = message)
    }

    suspend fun upload(sys: Int, comp: Int, items: List<MissionItem>): Boolean = mutex.withLock {
        drain()
        _status.value = _status.value.copy(op = MissionOpState.UPLOADING, progress = 0, total = items.size, message = "Sending count")
        var lastSent: MavMessage = MissionCount(items.size, sys, comp)
        transmit(lastSent)
        var misses = 0
        while (true) {
            val msg = withTimeoutOrNull(stepTimeoutMs) { inbox.receive() }
            if (msg == null) {
                if (++misses > retries) return fail("Vehicle stopped requesting items")
                transmit(lastSent)
                continue
            }
            misses = 0
            when (msg) {
                is MissionRequestInt, is MissionRequest -> {
                    val seq = if (msg is MissionRequestInt) msg.seq else (msg as MissionRequest).seq
                    val item = items.getOrNull(seq) ?: return fail("Vehicle requested invalid seq $seq")
                    lastSent = item.toMessage(sys, comp)
                    transmit(lastSent)
                    _status.value = _status.value.copy(progress = seq + 1, message = "Uploading ${seq + 1}/${items.size}")
                }
                is MissionAck -> {
                    return if (msg.type == MissionAck.MAV_MISSION_ACCEPTED) {
                        log.info(LogCategory.MISSION, "Mission upload accepted: ${items.size} items")
                        _status.value = MissionStatus(items, MissionOpState.DONE, items.size, items.size, "Upload accepted by vehicle", "uploaded")
                        true
                    } else {
                        fail("Upload rejected: MAV_MISSION_RESULT ${msg.type}")
                    }
                }
                else -> Unit
            }
        }
        @Suppress("UNREACHABLE_CODE")
        false
    }

    private suspend fun <T> request(out: MavMessage, match: (MavMessage) -> T?): T? {
        repeat(retries) {
            transmit(out)
            val got = withTimeoutOrNull(stepTimeoutMs) {
                var r: T? = null
                while (r == null) r = match(inbox.receive())
                r
            }
            if (got != null) return got
        }
        return null
    }

    private fun drain() {
        while (inbox.tryReceive().isSuccess) Unit
    }

    private fun fail(msg: String): Boolean {
        log.warn(LogCategory.MISSION, msg)
        _status.value = _status.value.copy(op = MissionOpState.FAILED, message = msg)
        return false
    }
}

/** Re-runs validation only when the mission status object changes. */
class MissionIssuesHolder {
    private var key: MissionStatus? = null
    private var cached: List<ValidationIssue> = emptyList()

    @Synchronized
    fun get(status: MissionStatus, compute: (MissionStatus) -> List<ValidationIssue>): List<ValidationIssue> {
        if (key !== status) {
            key = status
            cached = if (status.items.isEmpty()) emptyList() else compute(status)
        }
        return cached
    }
}

enum class IssueSeverity { ERROR, WARNING }

data class ValidationIssue(val seq: Int?, val severity: IssueSeverity, val message: String)

object MissionValidator {
    fun validate(items: List<MissionItem>, home: LatLon?, fenceRadiusM: Double, maxAltRelM: Double): List<ValidationIssue> {
        val issues = mutableListOf<ValidationIssue>()
        if (items.isEmpty()) return listOf(ValidationIssue(null, IssueSeverity.ERROR, "Mission is empty"))
        if (items.size == 1) issues += ValidationIssue(null, IssueSeverity.WARNING, "Mission contains only the home item")
        items.forEachIndexed { i, it ->
            if (it.seq != i) issues += ValidationIssue(it.seq, IssueSeverity.ERROR, "Sequence gap: expected $i")
        }
        for (it in items.drop(1)) {
            if (!it.isNav) continue
            val needsPosition = !(it.command == MavCmd.NAV_TAKEOFF || it.command == MavCmd.NAV_LAND) || it.lat != 0.0 || it.lon != 0.0
            if (needsPosition && !it.position.isValid) {
                issues += ValidationIssue(it.seq, IssueSeverity.ERROR, "Invalid coordinates ${it.lat}, ${it.lon}")
                continue
            }
            if (it.frame == MavFrameType.GLOBAL_RELATIVE_ALT || it.frame == MavFrameType.GLOBAL_RELATIVE_ALT_INT) {
                if (it.alt > maxAltRelM) issues += ValidationIssue(it.seq, IssueSeverity.ERROR, "Altitude ${it.alt} m exceeds limit $maxAltRelM m")
                if (it.alt <= 0 && it.command != MavCmd.NAV_LAND) issues += ValidationIssue(it.seq, IssueSeverity.WARNING, "Altitude ${it.alt} m at or below home")
            } else {
                issues += ValidationIssue(it.seq, IssueSeverity.WARNING, "Frame ${it.frame} is not relative-altitude; altitude limit not checked")
            }
            if (home != null && it.position.isValid) {
                val d = Geo.distanceM(home, it.position)
                if (d > fenceRadiusM) issues += ValidationIssue(it.seq, IssueSeverity.ERROR, "Waypoint %.0f m from home exceeds fence %.0f m".format(d, fenceRadiusM))
            }
        }
        if (home == null) issues += ValidationIssue(null, IssueSeverity.WARNING, "Home position unknown; fence distance not checked")
        return issues
    }
}
