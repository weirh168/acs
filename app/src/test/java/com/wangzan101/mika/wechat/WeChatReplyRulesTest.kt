package com.wangzan101.mika.wechat

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class WeChatReplyRulesTest {
  private val whitelist = setOf("老婆", "老王")

  @Test
  fun `白名单好友的普通私聊才回复`() {
    assertTrue(WeChatReplyRules.shouldReply("老婆", "在吗", false, false, whitelist))
    assertTrue(WeChatReplyRules.shouldReply("老王", "晚上语音通话？", false, false, whitelist))
  }

  @Test
  fun `不在白名单不回复`() {
    assertFalse(WeChatReplyRules.shouldReply("陌生人", "在吗", false, false, whitelist))
    assertFalse(WeChatReplyRules.shouldReply("老婆", "在吗", false, false, emptySet()))
  }

  @Test
  fun `消息汇总和媒体提醒不回复`() {
    assertFalse(WeChatReplyRules.shouldReply("老婆", "[2条]老婆: [语音通话]", false, false, whitelist))
    assertFalse(WeChatReplyRules.shouldReply("老婆", "[图片]", false, false, whitelist))
    assertFalse(WeChatReplyRules.shouldReply("老婆", "[语音]", false, false, whitelist))
  }

  @Test
  fun `来电和视频来电不进入私聊回复`() {
    assertFalse(WeChatReplyRules.shouldReply("老婆", "语音通话中", false, false, whitelist))
    assertFalse(WeChatReplyRules.shouldReply("老婆", "视频通话中", false, false, whitelist))
    assertFalse(WeChatReplyRules.shouldReply("老婆", "邀请你视频通话", false, false, whitelist))
    assertFalse(WeChatReplyRules.shouldReply("老婆", "", true, true, whitelist))
  }

  @Test
  fun `群聊标题不在白名单时不回复`() {
    assertFalse(WeChatReplyRules.shouldReply("家庭群", "张三: 在吗", false, false, whitelist))
  }
}
