package com.wangzan101.mika.core.agent

import com.wangzan101.mika.core.model.Message
import com.wangzan101.mika.core.model.ModelReply
import com.wangzan101.mika.core.model.Part
import com.wangzan101.mika.core.model.Role
import com.wangzan101.mika.core.model.StopReason
import com.wangzan101.mika.core.tool.FakeScreen
import com.wangzan101.mika.core.uistate.ActionResult
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import com.wangzan101.mika.core.assembly.toolDispatcher

/** 能看图的主模型:动作后自动附图;历史里的画面在裁剪线之前换成可回看的占位。 */
class AgentLoopFrameTest {
    /**
     * 每次动一下屏上就多一行。本例只想测"画面怎么留",屏一直不变会让"连续几次没效果就收尾"
     * 的守卫先收尾,请求数就对不上了。
     */
    private class ChangingScreen : com.wangzan101.mika.core.uistate.ScreenPort by FakeScreen() {
        private var steps = 0
        private fun read() = com.wangzan101.mika.core.uistate.ScreenSnapshot(
            "cs$steps", "com.x",
            (0..steps).map {
                com.wangzan101.mika.core.uistate.UiElement(
                    "@e$it", "button", "行 $it", 100, 100 + it * 20, listOf(0, it * 20, 999, it * 20 + 19), null, true, false, false,
                )
            },
            1080, 2400,
        )
        override suspend fun snapshot() = read()
        override suspend fun peek() = read()
        override suspend fun tapXY(x: Int, y: Int): ActionResult { steps++; return ActionResult.Ok(changed = true) }
        override suspend fun back(): ActionResult { steps++; return ActionResult.Ok(changed = true) }
    }

    private var seq = 0
    private fun call(name: String, args: String = "{}") = Part.ToolCall("f${++seq}", name, args)
    private fun tools(c: Part.ToolCall) = ModelReply(listOf(c), StopReason.ToolUse, null)
    private fun finish() = com.wangzan101.mika.core.testing.answerReply("done")
    private fun images(msgs: List<Message>) = msgs.flatMap { it.parts }.filterIsInstance<Part.Image>()

    @Test fun actionResultFollowedByFrameAndSentFramesAreKeptInOrder() = runTest {
        val tap = call("phone_tap", """{"x":500,"y":500}""")
        val m = FakeModel(tools(call("phone_observe")), tools(tap), *(1..5).map { tools(call("phone_tap", """{"x":${it * 100},"y":300}""")) }.toTypedArray(), finish())
        AgentLoop(m, toolDispatcher(ChangingScreen(), visionEnabled = true), "BASE").run("t")
        val msgs = m.requests[2]
        val at = msgs.indexOfFirst { it.parts.any { p -> p is Part.ToolResult && p.callId == tap.id } }
        assertEquals(Role.Tool, msgs[at].role)
        // 图紧跟在工具结果后面,用和 observe 一样的用户消息(各家接口的调用/结果配对不受影响)
        val frame = msgs[at + 1]
        assertEquals(Role.User, frame.role)
        val img = frame.parts.filterIsInstance<Part.Image>().single()
        assertEquals(2, img.screenshotId)
        assertTrue("\"screenshotId\":2" in (msgs[at].parts.single() as Part.ToolResult).content)
        // 发过的画面不再换成占位:裁剪线越过前 5 次往返之后,那几张也原样留着(请求的开头不变,缓存照样命中)
        assertEquals(listOf<Int?>(1, 2), images(msgs).map { it.screenshotId })
        assertEquals((1..6).toList(), images(m.requests[6]).map { it.screenshotId })
        val seventh = m.requests[7]
        assertEquals((1..7).toList(), images(seventh).map { it.screenshotId })
        assertTrue(seventh.none { msg -> msg.parts.any { it is Part.Text && it.text.startsWith(HistoryPruner.olderImage(0).substringBefore(";")) } })
    }

    @Test fun textOnlyMainGetsNoFrames() = runTest {
        val m = FakeModel(tools(call("phone_observe")), tools(call("phone_tap", """{"x":500,"y":500}""")), finish())
        AgentLoop(m, toolDispatcher(FakeScreen()), "BASE").run("t")
        assertTrue("images in requests: ${m.requests.map { images(it).map(Part.Image::screenshotId) }}", m.requests.all { images(it).isEmpty() })
        assertEquals(5, m.requests[2].withoutRuntime().size)
    }

    @Test fun adaptiveVisionDoesNotSendReadableScreenImagesToModel() = runTest {
        val m = FakeModel(tools(call("phone_observe")), tools(call("phone_back")), finish())
        AgentLoop(m, toolDispatcher(FakeScreen(), visionEnabled = true, adaptiveVision = true, inlineScreen = true), "BASE").run("t")
        assertTrue(m.requests.all { images(it).isEmpty() })
        assertTrue(m.requests[2].any { message -> message.parts.any { part ->
            part is Part.ToolResult && "\"screen\"" in part.content
        } })
    }

    /**
     * 批量收尾的画面:以前这批做完会在结果后面附一帧,现在不附了(单步动作仍附)。
     * 这里先钉住现状,免得"悄悄变了没人知道";是回归还是有意改由下一次评审定(见 commit 说明)。
     */
    @Test fun batchEndAttachesNoFrameForNow() = runTest {
        val batch = call("do_steps", """{"steps":[{"tool":"phone_back","args":{}},{"tool":"phone_back","args":{}}]}""")
        val m = FakeModel(tools(batch), finish())
        AgentLoop(m, toolDispatcher(ChangingScreen(), visionEnabled = true), "BASE", flags = SpeedFlags(batchSteps = true)).run("t")
        val msgs = m.requests[1]
        val at = msgs.indexOfFirst { it.parts.any { p -> p is Part.ToolResult && p.callId == batch.id } }
        assertTrue("这批的结果应当在历史里", at >= 0)
        assertEquals("批量收尾现在不附图", 0, images(msgs).size)
    }

    @Test fun adaptiveBatchExecutesTwoActionsInOneModelRoundWithoutImages() = runTest {
        val screen = FakeScreen().apply { result = com.wangzan101.mika.core.uistate.ActionResult.Ok(changed = true) }
        val batch = call("do_steps", """{"steps":[{"tool":"phone_back","args":{}},{"tool":"phone_back","args":{}}]}""")
        val m = FakeModel(tools(batch), finish())
        AgentLoop(m, toolDispatcher(screen, visionEnabled = true, adaptiveVision = true, inlineScreen = true), "BASE",
            flags = SpeedFlags(batchSteps = true, inlineScreen = true, adaptiveVision = true)).run("t")
        assertEquals(2, m.requests.size)
        assertEquals(listOf("back", "back"), screen.calls)
        assertTrue("images in requests: ${m.requests.map { images(it).map(Part.Image::screenshotId) }}", m.requests.all { images(it).isEmpty() })
    }
}
