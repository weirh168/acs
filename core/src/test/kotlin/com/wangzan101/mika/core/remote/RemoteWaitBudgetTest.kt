package com.wangzan101.mika.core.remote

import com.wangzan101.mika.core.agent.TaskState
import com.wangzan101.mika.core.mcp.FakeRemoteTasks
import kotlinx.coroutines.async
import kotlinx.coroutines.delay
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * 长等待不再无限占连接:一次占住连接有上限,同时占住的条数有配额;
 * 拿不到配额的 wait 立刻把当前状态交回去,由客户端再问。
 */
class RemoteWaitBudgetTest {
    private val tasks = FakeRemoteTasks()

    @Test fun oneWaitIsCappedAtTenSecondsWhateverTheClientAsks() {
        assertEquals(1_000L, RemoteTaskService.serverHoldMs(1))
        assertEquals(10_000L, RemoteTaskService.serverHoldMs(10))
        assertEquals(10_000L, RemoteTaskService.serverHoldMs(RemoteTaskService.MAX_WAIT_S))
    }

    @Test fun waitsBeyondTheQuotaReturnTheCurrentStateImmediately() = runBlocking {
        val gate = WaitGate(permits = 1)
        val service = RemoteTaskService(tasks, pollMs = 20, waits = gate)
        val task = service.start("wait")
        tasks.set(task.id, TaskState.Running(1, "working"))

        val holding = async { service.wait(task.id, 1) }
        // 等第一个 wait 真的拿到配额;拿不到就不该继续往下断言。
        val deadline = System.nanoTime() + 2_000_000_000L
        while (gate.available != 0 && System.nanoTime() < deadline) delay(5)
        assertEquals("the first wait must hold the only permit", 0, gate.available)

        val started = System.nanoTime()
        val denied = service.wait(task.id, RemoteTaskService.MAX_WAIT_S)
        val elapsedMs = (System.nanoTime() - started) / 1_000_000L
        assertFalse(denied.changed)
        assertEquals(RemoteStatus.RUNNING, RemoteStatus.of(denied.task.state))
        assertTrue("a wait without a permit must not hold the connection (${elapsedMs}ms)", elapsedMs < 500)

        val first = holding.await()
        assertFalse(first.changed)
        assertEquals(RemoteStatus.RUNNING, RemoteStatus.of(first.task.state))
        assertEquals("the permit must come back after the bounded wait", 1, gate.available)
    }

    @Test fun theQuotaLeavesMostConnectionsForEverythingElse() {
        val gate = WaitGate()
        assertEquals(WaitGate.DEFAULT_PERMITS, gate.available)
        assertTrue("16 connections must never all be held by waits", WaitGate.DEFAULT_PERMITS * 2 < 16)
        assertTrue((1..WaitGate.DEFAULT_PERMITS).all { gate.tryAcquire() })
        assertEquals(0, gate.available)
        assertFalse(gate.tryAcquire())
        repeat(WaitGate.DEFAULT_PERMITS) { gate.release() }
        assertEquals(WaitGate.DEFAULT_PERMITS, gate.available)
    }
}
