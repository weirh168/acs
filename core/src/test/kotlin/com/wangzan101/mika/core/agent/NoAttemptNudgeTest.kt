package com.wangzan101.mika.core.agent

import com.wangzan101.mika.core.assembly.toolDispatcher
import com.wangzan101.mika.core.model.ModelReply
import com.wangzan101.mika.core.model.Part
import com.wangzan101.mika.core.model.StopReason
import com.wangzan101.mika.core.testing.FakeChatModel
import com.wangzan101.mika.core.testing.button
import com.wangzan101.mika.core.testing.Screen
import com.wangzan101.mika.core.testing.ScriptedScreen
import com.wangzan101.mika.core.tool.FakeScreen
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/** 1/2:只读屏不算动手;动作失败后不允许直接文字收尾。 */
@OptIn(ExperimentalCoroutinesApi::class)
class NoAttemptNudgeTest {
    private fun reply(vararg calls: Part.ToolCall) = ModelReply(calls.toList(), StopReason.ToolUse, null)
    private fun call(name: String, args: String = "{}") = Part.ToolCall("c" + System.nanoTime(), name, args)

    @Test fun readingOnlyDoesNotCountAsDoing() = runTest {
        val screen = FakeScreen()
        val m = FakeModel(
            reply(call("phone_observe")),
            com.wangzan101.mika.core.testing.answerReply("已经打开了"),
            reply(call("phone_launch_app", "{\"package\":\"com.android.settings\"}")),
            com.wangzan101.mika.core.testing.answerReply("打开了"),
        )
        val loop = AgentLoop(m, toolDispatcher(screen), "BASE")
        val end = loop.run("打开设置")
        // 第一次文字回答必须被退回(没有真的动手),之后才允许收尾
        assertEquals(4, m.requests.size)
        assertTrue(end is TaskState.Succeeded)
    }

    @Test fun failedActionCannotCloseWithText() = runTest {
        val screen = FakeScreen()
        val m = FakeModel(
            reply(call("phone_observe")),
            reply(call("phone_tap", "{}")),
            com.wangzan101.mika.core.testing.answerReply("点不了"),
            com.wangzan101.mika.core.testing.answerReply("我做不到"),
        )
        val loop = AgentLoop(m, toolDispatcher(screen), "BASE")
        loop.run("打开这个按钮")
        // 失败后第一次文字回答被退回(历史里带失败提示),第二次才允许收尾
                val nudged = m.requests.any { req ->
            req.flatMap { it.parts }.any { p ->
                (p is Part.Text && "上一个动作失败了" in p.text) || (p is Part.ToolResult && "上一个动作失败了" in p.content)
            }
        }
        assertTrue("failure nudge missing", nudged)
        assertTrue(m.requests.size >= 3)
    }
}