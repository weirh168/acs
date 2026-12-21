package com.wangzan101.mika.macro

import com.wangzan101.mika.core.macro.MacroLabelMatcher
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * 控件文案的宽松匹配。
 *
 * 失败样本里最常见的一类：流程没变，**按钮的写法变了**。
 * 放宽到"忽略空白/全角/大小写"，但只做**完全相等**——
 * 一旦放宽成相似匹配，「发送」就会撞上「发送图片」，点错地方比找不到更糟。
 */
class MacroLabelMatcherTest {

    @Test
    fun exactSameStillMatches() {
        assertTrue(MacroLabelMatcher.same("发送", "发送"))
    }

    @Test
    fun whitespaceInsideLabelIsIgnored() {
        // App 把「发送」写成「发 送」是最常见的一种改版
        assertTrue(MacroLabelMatcher.same("发送", "发 送"))
        assertTrue(MacroLabelMatcher.same("Hold to talk", "Hold  to  talk"))
    }

    @Test
    fun fullWidthIsFolded() {
        assertTrue(MacroLabelMatcher.same("ABC", "ＡＢＣ"))
        assertTrue(MacroLabelMatcher.same("发送", "发　送")) // 全角空格
    }

    @Test
    fun caseIsIgnored() {
        assertTrue(MacroLabelMatcher.same("Send", "SEND"))
    }

    @Test
    fun differentWordsDoNotMatch() {
        // 宁可找不到、让用户确认，也不能把「发送」匹配成「发送图片」
        assertFalse(MacroLabelMatcher.same("发送", "发送图片"))
        assertFalse(MacroLabelMatcher.same("删除", "删除全部"))
    }

    @Test
    fun blankNeverMatches() {
        assertFalse(MacroLabelMatcher.same("", "发送"))
        assertFalse(MacroLabelMatcher.same("发送", null))
        assertFalse(MacroLabelMatcher.same("   ", "   "))
    }

    @Test
    fun variantsKeepOriginalFirst() {
        val v = MacroLabelMatcher.variants("发 送")
        assertEquals("发 送", v.first())
        assertTrue(v.contains("发送"))
    }
}
