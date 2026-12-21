package com.wangzan101.mika.wechat

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class WeChatAnswerGateTest {
    @Test
    fun `还在响的时候照常代接`() {
        assertTrue(WeChatAnswerGate.shouldAnswer(0)) // MODE_NORMAL:来电响铃
        assertTrue(WeChatAnswerGate.shouldAnswer(1)) // MODE_RINGTONE
    }

    @Test
    fun `用户自己接了就不再顶上去`() {
        assertFalse(WeChatAnswerGate.shouldAnswer(3)) // MODE_IN_COMMUNICATION
        assertFalse(WeChatAnswerGate.shouldAnswer(2)) // MODE_IN_CALL
    }

    @Test
    fun `认不出通话页不影响代接`() {
        // 这台手机的微信用盲点接:通话页不暴露「接听」节点,不能因为没认出来就不接
        assertTrue(WeChatAnswerGate.shouldAnswer(0))
    }

    @Test
    fun `跳过原因写进日志`() {
        assertTrue(WeChatAnswerGate.skipReason(3).contains("already_in_call(mode=3)"))
    }
}
