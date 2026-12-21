package com.wangzan101.mika.wechat

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class WeChatCallPrefsTest {
    private class FakeStore : WeChatPrefsStore {
        val map = mutableMapOf<String, Any>()

        override fun getString(key: String): String? = map[key] as? String

        override fun getBoolean(key: String, def: Boolean): Boolean = map[key] as? Boolean ?: def

        override fun putString(key: String, value: String) {
            map[key] = value
        }

        override fun putBoolean(key: String, value: Boolean) {
            map[key] = value
        }
    }

    @Test
    fun `默认自动代接是开的`() {
        assertTrue(WeChatCallPrefs(FakeStore()).autoAnswer)
    }

    @Test
    fun `关掉自动代接后能读回`() {
        val prefs = WeChatCallPrefs(FakeStore())
        prefs.autoAnswer = false
        assertFalse(prefs.autoAnswer)
    }

    @Test
    fun `默认立即代接`() {
        assertEquals(0, WeChatCallPrefs(FakeStore()).answerDelaySeconds)
    }

    @Test
    fun `代接延迟可选 0 2 5 10 秒`() {
        val prefs = WeChatCallPrefs(FakeStore())
        for (s in WeChatCallPrefs.DELAY_OPTIONS) {
            prefs.answerDelaySeconds = s
            assertEquals(s, prefs.answerDelaySeconds)
        }
    }

    @Test
    fun `不在选项里的延迟按立即处理`() {
        val prefs = WeChatCallPrefs(FakeStore())
        prefs.answerDelaySeconds = 7
        assertEquals(0, prefs.answerDelaySeconds)
        val store = FakeStore()
        store.map["answer_delay_seconds"] = "不是数字"
        assertEquals(0, WeChatCallPrefs(store).answerDelaySeconds)
    }

    @Test
    fun `默认播报方式是轻音`() {
        assertEquals(GreetingMode.SOFT, WeChatCallPrefs(FakeStore()).greetingMode)
    }

    @Test
    fun `播报方式可改成响亮或静默`() {
        val prefs = WeChatCallPrefs(FakeStore())
        prefs.greetingMode = GreetingMode.SILENT
        assertEquals(GreetingMode.SILENT, prefs.greetingMode)
        prefs.greetingMode = GreetingMode.LOUD
        assertEquals(GreetingMode.LOUD, prefs.greetingMode)
    }

    @Test
    fun `存坏的播报方式回落到轻音`() {
        val store = FakeStore()
        store.map["greeting_mode"] = "SUPER_LOUD"
        assertEquals(GreetingMode.SOFT, WeChatCallPrefs(store).greetingMode)
    }

    @Test
    fun `开场白留空回落默认文案`() {
        val prefs = WeChatCallPrefs(FakeStore())
        assertEquals(WeChatCallPrefs.DEFAULT_GREETING, prefs.greetingText)
        prefs.greetingText = "   "
        assertEquals(WeChatCallPrefs.DEFAULT_GREETING, prefs.greetingText)
    }

    @Test
    fun `开场白可以自定义并去掉首尾空白`() {
        val prefs = WeChatCallPrefs(FakeStore())
        prefs.greetingText = "  你好,我是机主的助理  "
        assertEquals("你好,我是机主的助理", prefs.greetingText)
    }

    @Test
    fun `接听成功一次后记住位置并能换算回像素`() {
        val prefs = WeChatCallPrefs(FakeStore())
        assertNull(prefs.learnedPoint)
        assertTrue(prefs.rememberAnswer(ScreenSize(1080, 2400), TapPoint(860, 2000)))
        val rel = prefs.learnedPoint!!
        val plan = WeChatAnswerPlan.candidates(ScreenSize(1200, 2600), rel, null)
        assertEquals(TapSource.LEARNED, plan.first().source)
    }

    @Test
    fun `越界的点不写进偏好`() {
        val prefs = WeChatCallPrefs(FakeStore())
        assertFalse(prefs.rememberAnswer(ScreenSize(1080, 2400), TapPoint(10, 10)))
        assertNull(prefs.learnedPoint)
    }

    @Test
    fun `存坏了的值按没学过处理`() {
        val store = FakeStore()
        store.map["answer_point"] = "0.9,0.1"
        assertNull(WeChatCallPrefs(store).learnedPoint)
        store.map["answer_point"] = "不是数字"
        assertNull(WeChatCallPrefs(store).learnedPoint)
    }
}
