package com.wangzan101.mika.core.action

import com.wangzan101.mika.core.assembly.toolDispatcher
import com.wangzan101.mika.core.testing.button
import com.wangzan101.mika.core.testing.field
import com.wangzan101.mika.core.tool.FakeScreen
import com.wangzan101.mika.core.uistate.ActionResult
import com.wangzan101.mika.core.uistate.ScreenPort
import com.wangzan101.mika.core.uistate.ScreenSnapshot
import com.wangzan101.mika.core.uistate.interfaces
import kotlinx.coroutines.test.runTest
import org.junit.Test

/** 临时诊断:按描述指目标那一步还认不认。 */
class ScratchDescribedDiagTest {
    private class Shop : ScreenPort by FakeScreen() {
        val calls = mutableListOf<String>()
        private var reads = 0
        private val shown = listOf(
            button("@e1", "登录", y = 100), button("@e2", "关注", y = 300), button("@e3", "关注", y = 400),
            button("@e4", "删除", y = 500), field("@e5", "搜索商品", y = 700).copy(placeholder = "搜索商品"),
            button("@e6", "提交订单", y = 900),
        )
        override suspend fun snapshot() = ScreenSnapshot("s${++reads}", "com.shop", shown, 1080, 2400)
        override suspend fun peek() = ScreenSnapshot("peek", "com.shop", shown, 1080, 2400)
        override suspend fun tapRef(ref: String, snapshotId: String) = ActionResult.Ok(changed = true).also { calls += "tap $ref" }
    }

    @Test fun diag() = runTest {
        val screen = Shop()
        val d = toolDispatcher(screen)
        val tool = d.declared("phone_tap")
        val described = d.interfaces.described(tool, kotlinx.serialization.json.Json.parseToJsonElement("""{"element":"删除"}""").let { it as kotlinx.serialization.json.JsonObject })
        val resolved = described as? com.wangzan101.mika.core.uistate.Described.Resolved
        val screen2 = Shop()
        val e1 = ActionExecutor(toolDispatcher(screen2), com.wangzan101.mika.core.guard.OperationGuards(), com.wangzan101.mika.core.gate.ConfirmationGate(), gate = {}, recorder = ActionRecorder(object : com.wangzan101.mika.core.record.RunSink { override fun event(e: com.wangzan101.mika.core.record.RunEvent) {} }))
        val first = e1.run(com.wangzan101.mika.core.model.Part.ToolCall("c", "phone_tap", """{"element":"提交订单"}"""), Origin.Model(1))
        val e2 = ActionExecutor(toolDispatcher(screen2), com.wangzan101.mika.core.guard.OperationGuards(), com.wangzan101.mika.core.gate.ConfirmationGate(), gate = {}, recorder = ActionRecorder(object : com.wangzan101.mika.core.record.RunSink { override fun event(e: com.wangzan101.mika.core.record.RunEvent) {} }))
        val second = e2.run(com.wangzan101.mika.core.model.Part.ToolCall("c", "phone_tap", """{"element":"删除"}"""), Origin.Model(1))
        org.junit.Assert.fail("resolvedArgs=${resolved?.args} first=${first::class.simpleName} second=${second::class.simpleName} secondContent=${(second as? ActionOutcome.Ran)?.content} calls=${screen2.calls}")
    }
}
