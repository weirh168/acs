package com.wangzan101.mika.macro

import com.wangzan101.mika.core.macro.MacroOutcome
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * 回放终局校验。
 *
 * 这套判断错了，两种后果都很糟：
 * - 太松 → 又回到"33 步全部成功，结果打开的是发布页"，人还以为做完了
 * - 太紧 → 正常回放被误判失败，用户不敢用
 *
 * 所以把边界钉死：什么叫"到了"、什么叫"没到"、什么叫"没有指纹"。
 */
class MacroOutcomeTest {

    @Test
    fun noRecordedLabelsMeansUnknown() {
        // 旧录像没有终局指纹：不能判失败，否则老宏全部报废
        val r = MacroOutcome.compare(emptyList(), listOf("发布", "标题"))
        assertEquals(MacroOutcome.Verdict.UNKNOWN, r.verdict)
    }

    @Test
    fun matchingScreenPasses() {
        val r = MacroOutcome.compare(
            listOf("发送", "取消", "图片"),
            listOf("发送", "取消", "图片", "语音"),
        )
        assertEquals(MacroOutcome.Verdict.PASS, r.verdict)
        assertEquals(3, r.matched.size)
    }

    @Test
    fun completelyDifferentScreenFails() {
        // 录制时是聊天页，回放跑完停在「发布」编辑页——就是注释里那起事故
        val r = MacroOutcome.compare(
            listOf("发送", "表情", "按住 说话"),
            listOf("发布", "标题", "添加图片"),
        )
        assertEquals(MacroOutcome.Verdict.FAIL, r.verdict)
        assertTrue(r.missing.contains("发送"))
    }

    @Test
    fun singleHitIsWeakNotPass() {
        // 只对上一个词，多半是同 App 的相似页面：放行但要留痕
        val r = MacroOutcome.compare(
            listOf("发送", "表情", "相册"),
            listOf("发送", "设置", "通用"),
        )
        assertEquals(MacroOutcome.Verdict.WEAK, r.verdict)
    }

    @Test
    fun noiseIsDroppedBeforeComparing() {
        // 时间、纯数字这类每屏都变，算进指纹只会误报
        val norm = MacroOutcome.normalize(listOf("12:30", "99+", "  发送  ", "发送", "", "这是一段很长的正文超过十二个字就不该当指纹"))
        assertEquals(listOf("发送"), norm)
    }

    @Test
    fun whitespaceInLabelsIsCollapsed() {
        // 某 App 把「发送」写成「发 送」，归一化后应该能对上
        val r = MacroOutcome.compare(listOf("发 送", "取消"), listOf("发  送", "取消", "图片"))
        assertEquals(MacroOutcome.Verdict.PASS, r.verdict)
    }

    @Test
    fun cjkLabelsCountAsText() {
        // CJK 不是 isLetter 的可靠场景，单独钉一条
        assertEquals(listOf("确定"), MacroOutcome.normalize(listOf("确定")))
        assertEquals(emptyList<String>(), MacroOutcome.normalize(listOf("123", "!!!")))
    }

    @Test
    fun labelCountIsCapped() {
        val many = (1..30).map { "标签$it" }
        assertEquals(MacroOutcome.MAX_LABELS, MacroOutcome.normalize(many).size)
    }
}
