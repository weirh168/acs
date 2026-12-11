package com.wangzan101.mika.voice

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * 对话记录 → 文档 的纯逻辑。
 *
 * 这些判据决定"整理出来的文档里到底有没有内容"，比 UI 更值得钉死：
 * 空段、重复段、单个说话人、原文等于译文，这四种在真机上都会出现。
 */
class InterpretDocTest {

    private fun seg(src: String, dst: String, sp: Int? = null) = Triple(src, dst, sp)

    @Test
    fun skipsSegmentsWhereBothSidesAreBlank() {
        val lines = InterpretDoc.lines(listOf(seg("", ""), seg("  ", "  "), seg("hello", "你好")))
        assertEquals(listOf("hello → 你好"), lines)
    }

    @Test
    fun keepsSourceWhenTranslationIsMissing() {
        // 断网/还没译完时只有原文，不能把这句话丢掉
        assertEquals(listOf("hello"), InterpretDoc.lines(listOf(seg("hello", ""))))
    }

    @Test
    fun collapsesWhenSourceEqualsTranslation() {
        // 同语种（中→中）时两边一样，写成「A → A」是噪音
        assertEquals(listOf("你好"), InterpretDoc.lines(listOf(seg("你好", "你好"))))
    }

    @Test
    fun omitsSpeakerLabelWhenOnlyOneSpeaker() {
        val lines = InterpretDoc.lines(listOf(seg("hi", "你好", 1), seg("bye", "再见", 1)))
        assertEquals(listOf("hi → 你好", "bye → 再见"), lines)
    }

    @Test
    fun addsSpeakerLabelWhenSeveralSpeakers() {
        val lines = InterpretDoc.lines(listOf(seg("hi", "你好", 1), seg("bye", "再见", 2)))
        assertEquals(listOf("说话人 1：hi → 你好", "说话人 2：bye → 再见"), lines)
    }

    @Test
    fun speakerZeroCountsAsUnknown() {
        val lines = InterpretDoc.lines(listOf(seg("hi", "你好", 0), seg("bye", "再见", 2)))
        assertTrue("0 号不是真说话人", lines[0].startsWith("hi"))
    }

    @Test
    fun trimsSurroundingWhitespace() {
        assertEquals(listOf("hi → 你好"), InterpretDoc.lines(listOf(seg("  hi ", " 你好  "))))
    }

    @Test
    fun promptIsEmptyForBlankTranscript() {
        assertEquals("", InterpretDoc.prompt("   "))
        assertEquals("", InterpretDoc.prompt(""))
    }

    @Test
    fun promptCarriesTheTranscriptAndTheFourRequirements() {
        val p = InterpretDoc.prompt("hi → 你好")
        assertTrue(p.contains("hi → 你好"))
        assertTrue(p.contains("摘要"))
        assertTrue(p.contains("待办"))
        assertTrue(p.contains("原话摘录"))
        assertTrue("要能让模型知道该落文件", p.contains("Markdown"))
    }

    @Test
    fun markdownFileHasHeaderAndEveryLine() {
        val md = InterpretDoc.markdownFile("20261211-1830", "en", listOf("a → b", "c → d"))
        assertTrue(md.contains("# 同传记录 20261211-1830"))
        assertTrue(md.contains("en"))
        assertTrue(md.contains("段数：2"))
        assertTrue(md.contains("a → b"))
        assertTrue(md.contains("c → d"))
    }
}
