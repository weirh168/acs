package com.wangzan101.mika.wechat

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class WeChatCallRulesTest {
    private fun facts(
        title: String = "",
        text: String = "",
        call: Boolean = false,
        fullScreen: Boolean = false,
    ) = WeChatNotificationFacts(title, text, call, fullScreen)

    @Test
    fun `来电正文是通话中时判为来电`() {
        assertEquals(WeChatCallSignal.CALL, WeChatCallRules.classify(facts("老婆", "语音通话中")))
        assertEquals(WeChatCallSignal.CALL, WeChatCallRules.classify(facts("老板", "视频通话中")))
    }

    @Test
    fun `邀请类文案也判为来电`() {
        assertEquals(WeChatCallSignal.CALL, WeChatCallRules.classify(facts("张三", "邀请你视频通话")))
        assertEquals(WeChatCallSignal.CALL, WeChatCallRules.classify(facts("", "通话邀请")))
    }

    @Test
    fun `消息汇总与聊天里提到通话都判为消息`() {
        assertEquals(WeChatCallSignal.MESSAGE, WeChatCallRules.classify(facts("老婆", "[2条]老婆: [语音通话]")))
        assertEquals(WeChatCallSignal.MESSAGE, WeChatCallRules.classify(facts("老王", "晚上语音通话？")))
        assertEquals(WeChatCallSignal.MESSAGE, WeChatCallRules.classify(facts("老王", "刚才那个通话挺好的")))
    }

    @Test
    fun `系统标记为通话或带全屏意图时直接认`() {
        assertEquals(WeChatCallSignal.CALL, WeChatCallRules.classify(facts("微信", "", call = true)))
        assertEquals(WeChatCallSignal.CALL, WeChatCallRules.classify(facts("微信", "", fullScreen = true)))
    }

    @Test
    fun `普通消息忽略`() {
        assertEquals(WeChatCallSignal.IGNORE, WeChatCallRules.classify(facts("老王", "在吗")))
        assertEquals(WeChatCallSignal.IGNORE, WeChatCallRules.classify(facts()))
    }

    @Test
    fun `通话页判据认类名和接听挂断文字`() {
        assertTrue(WeChatCallRules.looksCallPage("com.tencent.mm.plugin.voip.ui.VideoActivity", ""))
        assertTrue(WeChatCallRules.looksCallPage("android.widget.FrameLayout", "接听 挂断"))
        assertFalse(WeChatCallRules.looksCallPage("com.tencent.mm.ui.LauncherUI", "文件传输助手"))
    }
}
