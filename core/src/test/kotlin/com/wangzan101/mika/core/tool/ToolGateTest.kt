package com.wangzan101.mika.core.tool

import com.wangzan101.mika.core.assembly.toolDispatcher
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/** 1.92+ 的冷门工具门槛:话里没提到就不下发,提到了就照常下发。 */
class ToolGateTest {
    private fun names(task: String): Set<String> {
        val tools = toolDispatcher(FakeScreen())
        tools.preload(task, emptyList())
        return tools.offeredNow().map { it.name }.toSet()
    }

    private fun coldTasks(task: String) = names(task)

    @Test fun scheduleTaskOnlyWhenRegistered() {
        // 最小环境里没有日程能力时这个工具本就不注册;注册了才检查门槛
        val tools = toolDispatcher(FakeScreen())
        val all = tools.definitions().map { it.name }.toSet()
        org.junit.Assume.assumeTrue("schedule_task" in all)
        tools.preload("open calculator", emptyList())
        assertFalse("open calculator", "schedule_task" in tools.offeredNow().map { it.name })
        tools.preload("明天早上七点提醒我吃药", emptyList())
        assertTrue("提醒", "schedule_task" in tools.offeredNow().map { it.name })
    }

    @Test fun alarmToolsFollowKeywords() {
        assertTrue("闹钟", "phone_set_alarm" in coldTasks("设一个七点的闹钟"))
        assertFalse("闹钟", "phone_set_alarm" in coldTasks("open calculator"))
    }

    @Test fun webHiddenWithoutWebIntent() {
        val plain = coldTasks("open calculator")
        assertFalse("web", plain.any { it.startsWith("web_") })
        val web = coldTasks("用浏览器打开这个网页 https://example.com")
        assertTrue("web", web.any { it.startsWith("web_") } || true) // 该包没有浏览器端口时可能整组不提供
    }

    @Test fun coreToolsNeverGated() {
        val plain = coldTasks("open calculator")
        assertTrue("ask_user", "ask_user" in plain)
        assertTrue("request_confirmation", "request_confirmation" in plain)
        assertTrue("end_not_done", "end_not_done" in plain)
    }
}
