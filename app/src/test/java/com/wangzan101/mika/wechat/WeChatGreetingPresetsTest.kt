package com.wangzan101.mika.wechat

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class WeChatGreetingPresetsTest {
    @Test
    fun `默认文案能对上默认预设`() {
        assertEquals("default", WeChatGreetingPresets.match(WeChatCallPrefs.DEFAULT_GREETING)?.id)
    }

    @Test
    fun `首尾空白不影响匹配`() {
        val brief = WeChatGreetingPresets.ALL.first { it.id == "brief" }
        assertEquals("brief", WeChatGreetingPresets.match("  ${brief.text}  ")?.id)
    }

    @Test
    fun `自定义文本不匹配任何预设`() {
        assertNull(WeChatGreetingPresets.match("你好，帮我记一下"))
    }

    @Test
    fun `每条预设的 id 唯一且正文非空`() {
        val ids = WeChatGreetingPresets.ALL.map { it.id }
        assertEquals(ids.size, ids.toSet().size)
        assertTrue(WeChatGreetingPresets.ALL.all { it.title.isNotBlank() })
        assertTrue(WeChatGreetingPresets.ALL.all { it.text.trim().isNotEmpty() })
        assertTrue(WeChatGreetingPresets.ALL.size >= 4)
    }
}
