package com.skywatch360.gcs.mavlink

import com.skywatch360.gcs.logging.EventLog
import kotlinx.coroutines.async
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Test

class CommandManagerTest {
    private val cmd = CommandLong(1, 1, MavCmd.DO_SET_MODE, param1 = 1f, param2 = 6f)

    @Test fun acceptedAckCompletesCommand() = runTest {
        val sent = mutableListOf<MavMessage>()
        val m = CommandManager({ sent += it; true }, { testScheduler.currentTime }, EventLog())
        launch { delay(200); m.onAck(CommandAck(MavCmd.DO_SET_MODE, MavResult.ACCEPTED)) }
        val r = m.send("RTL", cmd)
        assertEquals(CommandOutcome.ACCEPTED, r.outcome)
        assertEquals(1, sent.size)
        assertEquals(CommandOutcome.ACCEPTED, m.history.value.last().outcome)
    }

    @Test fun deniedAckIsReported() = runTest {
        val m = CommandManager({ true }, { testScheduler.currentTime }, EventLog())
        launch { delay(50); m.onAck(CommandAck(MavCmd.DO_SET_MODE, MavResult.DENIED)) }
        assertEquals(CommandOutcome.DENIED, m.send("RTL", cmd).outcome)
    }

    @Test fun retriesWithIncrementingConfirmationThenTimesOut() = runTest {
        val sent = mutableListOf<CommandLong>()
        val m = CommandManager({ sent += it as CommandLong; true }, { testScheduler.currentTime }, EventLog(), ackTimeoutMs = 1000, maxAttempts = 3)
        val r = m.send("RTL", cmd)
        assertEquals(CommandOutcome.TIMEOUT, r.outcome)
        assertEquals(listOf(0, 1, 2), sent.map { it.confirmation })
    }

    @Test fun duplicatePendingCommandIsNotSent() = runTest {
        var count = 0
        val m = CommandManager({ count++; true }, { testScheduler.currentTime }, EventLog(), ackTimeoutMs = 1000, maxAttempts = 1)
        val first = async { m.send("A", cmd) }
        delay(10)
        val second = m.send("B", cmd)
        assertEquals(CommandOutcome.NOT_SENT, second.outcome)
        m.onAck(CommandAck(MavCmd.DO_SET_MODE, MavResult.ACCEPTED))
        assertEquals(CommandOutcome.ACCEPTED, first.await().outcome)
        assertEquals(1, count)
    }

    @Test fun noLinkIsNotSent() = runTest {
        val m = CommandManager({ false }, { testScheduler.currentTime }, EventLog())
        assertEquals(CommandOutcome.NOT_SENT, m.send("RTL", cmd).outcome)
    }

    @Test fun ackForDifferentCommandIsIgnored() = runTest {
        val m = CommandManager({ true }, { testScheduler.currentTime }, EventLog(), ackTimeoutMs = 500, maxAttempts = 1)
        launch { delay(100); m.onAck(CommandAck(MavCmd.DO_CHANGE_SPEED, MavResult.ACCEPTED)) }
        assertEquals(CommandOutcome.TIMEOUT, m.send("RTL", cmd).outcome)
    }
}
