package com.skywatch360.gcs.mavlink

import com.skywatch360.gcs.core.Clock
import com.skywatch360.gcs.logging.EventLog
import com.skywatch360.gcs.logging.LogCategory
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.withTimeoutOrNull
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.atomic.AtomicLong

enum class CommandOutcome(val final: Boolean) {
    REQUESTED(false),
    IN_PROGRESS(false),
    ACCEPTED(true),
    TEMPORARILY_REJECTED(true),
    DENIED(true),
    UNSUPPORTED(true),
    FAILED(true),
    CANCELLED(true),
    TIMEOUT(true),
    NOT_SENT(true),
    /** Message type has no acknowledgement in MAVLink (e.g. SET_POSITION_TARGET_GLOBAL_INT). */
    SENT_NO_ACK(true),
    ;

    companion object {
        fun fromMavResult(r: Int): CommandOutcome = when (r) {
            MavResult.ACCEPTED -> ACCEPTED
            MavResult.TEMPORARILY_REJECTED -> TEMPORARILY_REJECTED
            MavResult.DENIED -> DENIED
            MavResult.UNSUPPORTED -> UNSUPPORTED
            MavResult.FAILED -> FAILED
            MavResult.IN_PROGRESS -> IN_PROGRESS
            MavResult.CANCELLED -> CANCELLED
            else -> FAILED
        }
    }
}

data class CommandRecord(
    val id: Long,
    val label: String,
    val command: Int,
    val requestedAtMs: Long,
    val outcome: CommandOutcome,
    val attempts: Int,
    val detail: String = "",
)

/**
 * Sends COMMAND_LONG and waits for the matching COMMAND_ACK. A command is "requested" until an
 * ACK arrives; a button press is never reported as success. Only one instance of a given
 * command ID may be in flight (ACKs are matched by command ID per the MAVLink command protocol).
 */
class CommandManager(
    private val transmit: suspend (MavMessage) -> Boolean,
    private val clock: Clock,
    private val log: EventLog,
    private val ackTimeoutMs: Long = 1500,
    private val maxAttempts: Int = 3,
    private val historySize: Int = 50,
) {
    private val pending = ConcurrentHashMap<Int, CompletableDeferred<CommandAck>>()
    private val nextId = AtomicLong(1)
    private val _history = MutableStateFlow<List<CommandRecord>>(emptyList())
    val history: StateFlow<List<CommandRecord>> = _history.asStateFlow()

    fun isPending(command: Int) = pending.containsKey(command)

    suspend fun send(label: String, cmd: CommandLong): CommandRecord {
        val id = nextId.getAndIncrement()
        val started = clock.nowMs()
        val deferred = CompletableDeferred<CommandAck>()
        if (pending.putIfAbsent(cmd.command, deferred) != null) {
            return record(CommandRecord(id, label, cmd.command, started, CommandOutcome.NOT_SENT, 0, "same command already awaiting ACK"))
        }
        try {
            record(CommandRecord(id, label, cmd.command, started, CommandOutcome.REQUESTED, 0))
            log.info(LogCategory.COMMAND, "REQUEST $label (${MavCmd.name(cmd.command)}) -> ${cmd.targetSystem}/${cmd.targetComponent}")
            for (attempt in 1..maxAttempts) {
                if (!transmit(cmd.copy(confirmation = attempt - 1))) {
                    return record(CommandRecord(id, label, cmd.command, started, CommandOutcome.NOT_SENT, attempt, "no link / peer"))
                }
                val ack = withTimeoutOrNull(ackTimeoutMs) { deferred.await() }
                if (ack != null) {
                    val outcome = CommandOutcome.fromMavResult(ack.result)
                    log.info(LogCategory.COMMAND, "ACK $label: $outcome (attempt $attempt)")
                    return record(CommandRecord(id, label, cmd.command, started, outcome, attempt, "MAV_RESULT ${ack.result}"))
                }
                if (attempt < maxAttempts) log.warn(LogCategory.COMMAND, "No ACK for $label, retry ${attempt + 1}/$maxAttempts")
            }
            log.warn(LogCategory.COMMAND, "TIMEOUT $label after $maxAttempts attempts")
            return record(CommandRecord(id, label, cmd.command, started, CommandOutcome.TIMEOUT, maxAttempts, "no COMMAND_ACK"))
        } finally {
            pending.remove(cmd.command, deferred)
        }
    }

    /** Feed COMMAND_ACKs that came from the target vehicle. */
    fun onAck(ack: CommandAck) {
        pending[ack.command]?.complete(ack)
    }

    /** Records a fire-and-forget message so the operator sees it was only sent, not acknowledged. */
    fun recordUnacknowledged(label: String, command: Int, sent: Boolean): CommandRecord =
        record(
            CommandRecord(
                nextId.getAndIncrement(), label, command, clock.nowMs(),
                if (sent) CommandOutcome.SENT_NO_ACK else CommandOutcome.NOT_SENT, 1,
            ),
        )

    private fun record(r: CommandRecord): CommandRecord {
        synchronized(this) {
            val list = _history.value.filterNot { it.id == r.id } + r
            _history.value = list.takeLast(historySize)
        }
        return r
    }
}
