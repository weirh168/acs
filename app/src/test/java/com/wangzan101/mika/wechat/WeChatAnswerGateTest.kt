package com.wangzan101.mika.wechat

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class WeChatAnswerGateTest {
    @Test
    fun `页面还在且没接通时继续代接`() {
        assertTrue(WeChatAnswerGate.shouldAnswer(0, pagePresent = true))
        assertTrue(WeChatAnswerGate.shouldAnswer(1, pagePresent = true)) // MODE_RINGTONE
    }

    @Test
    fun `用户自己接了就不再顶上去`() {
        assertFalse(WeChatAnswerGate.shouldAnswer(3, pagePresent = true)) // MODE_IN_COMMUNICATION
        assertFalse(WeChatAnswerGate.shouldAnswer(2, pagePresent = true)) // MODE_IN_CALL
    }

    @Test
    fun `通话页没了就不点`() {
        assertFalse(WeChatAnswerGate.shouldAnswer(0, pagePresent = false))
        assertFalse(WeChatAnswerGate.shouldAnswer(3, pagePresent = false))
    }

    @Test
    fun `跳过原因能区分两种情况`() {
        assertTrue(WeChatAnswerGate.skipReason(0, false).contains("no_call_page"))
        assertTrue(WeChatAnswerGate.skipReason(3, true).contains("already_in_call"))
    }
}
