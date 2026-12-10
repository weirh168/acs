package com.wangzan101.mika.core.action

import com.wangzan101.mika.core.assembly.toolDispatcher
import com.wangzan101.mika.core.gate.ConfirmationGate
import com.wangzan101.mika.core.guard.OperationGuards
import com.wangzan101.mika.core.model.Part
import com.wangzan101.mika.core.record.RunEvent
import com.wangzan101.mika.core.record.RunSink
import com.wangzan101.mika.core.tool.FakeScreen
import com.wangzan101.mika.core.uistate.ActionResult
import com.wangzan101.mika.core.uistate.ScreenPort
import kotlinx.coroutines.test.runTest
import kotlinx.serialization.json.JsonPrimitive
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

/** 能收文字分享的屏:记下真的分享了几次。 */
private class SharePage : ScreenPort by FakeScreen() {
    val shared = mutableListOf<String>()
    override suspend fun shareText(packageName: String, text: String): ActionResult {
        shared += text
        return ActionResult.Ok(changed = true)
    }
}

/**
 * 写/对外动作按 opId 去重:窗口内的同参数重复调用直接复用上次结果,不重发。
 * 窗口按单调钟算(墙钟被校时拨回去时窗口不会跟着变长变短),这里换成自己的钟把窗口卡在边界上试。
 */
class ActionExecutorDedupeTest {
    private class Events : RunSink {
        val all = mutableListOf<RunEvent>()
        override fun event(e: RunEvent) { all += e }
    }

    private val args = """{"package":"com.chat","text":"会议纪要已更新"}"""
    private val seconds = 1_000_000_000L

    @Test fun duplicateWithinTheWindowIsReusedInsteadOfSentAgain() = runTest {
        val screen = SharePage()
        val events = Events()
        var clock = 0L
        val executor = ActionExecutor(
            toolDispatcher(screen), OperationGuards(), ConfirmationGate(), gate = {},
            recorder = ActionRecorder(events), autonomous = true, monotonicNanos = { clock },
        )
        suspend fun share(id: String) = executor.run(Part.ToolCall(id, "phone_share_text", args), Origin.Model(1))

        share("c1")
        assertEquals(listOf("会议纪要已更新"), screen.shared)
        clock += 119 * seconds
        val second = share("c2") as ActionOutcome.Ran
        assertEquals("窗口内不再分享一次", listOf("会议纪要已更新"), screen.shared)
        assertEquals(JsonPrimitive(true), second.content["duplicate_suppressed"])
        // 复用的那次不算执行一次:没有执行记录
        assertEquals(listOf("c1"), events.all.filterIsInstance<RunEvent.ToolResult>().map { it.callId })

        clock += 1 * seconds
        val third = share("c3") as ActionOutcome.Ran
        assertEquals("窗口过了照常做", listOf("会议纪要已更新", "会议纪要已更新"), screen.shared)
        assertNull(third.content["duplicate_suppressed"])
        assertEquals(listOf("c1", "c3"), events.all.filterIsInstance<RunEvent.ToolResult>().map { it.callId })
    }
}
