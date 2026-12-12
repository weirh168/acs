package com.wangzan101.mika.macro

import com.wangzan101.mika.core.macro.Criteria
import com.wangzan101.mika.core.macro.CriteriaJudge
import com.wangzan101.mika.core.macro.CriteriaJudge.Verdict
import com.wangzan101.mika.core.macro.Observed
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Test

/**
 * 判据裁决：拿"该发生什么"对比"系统里实际是什么"。
 *
 * 这套逻辑决定任务算不算做完，所以每条都要钉死：
 * 证据齐 → Done；证据不符 → NotDone 并说清差在哪；读不到 → **Unknown，不是 Done**。
 */
class CriteriaJudgeTest {

    @Test
    fun alarmMatchesIsDone() {
        val r = CriteriaJudge.judge(
            Criteria.Alarm(hour = 7, minute = 30),
            Observed(alarmHour = 7, alarmMinute = 30),
        )
        assertEquals(Verdict.Done, r.verdict)
    }

    @Test
    fun alarmMismatchSaysWhatItFound() {
        val r = CriteriaJudge.judge(
            Criteria.Alarm(hour = 7, minute = 30),
            Observed(alarmHour = 6, alarmMinute = 0),
        )
        assertEquals(Verdict.NotDone, r.verdict)
        // 报错要能看懂"系统里现在是什么"
        org.junit.Assert.assertTrue(r.detail.contains("06:00"))
        org.junit.Assert.assertTrue(r.detail.contains("07:30"))
        assertNotNull(r.retryHint)
    }

    @Test
    fun noAlarmAtAllIsNotDone() {
        val r = CriteriaJudge.judge(Criteria.Alarm(7, 30), Observed())
        assertEquals(Verdict.NotDone, r.verdict)
    }

    @Test
    fun fileExistsAndBigEnough() {
        val r = CriteriaJudge.judge(
            Criteria.FileExists("/sdcard/a.md", minBytes = 100),
            Observed(fileExists = true, fileBytes = 1244),
        )
        assertEquals(Verdict.Done, r.verdict)
    }

    @Test
    fun emptyFileIsNotDone() {
        // 写了 0 字节等于没写，不能算完成
        val r = CriteriaJudge.judge(
            Criteria.FileExists("/sdcard/a.md"),
            Observed(fileExists = true, fileBytes = 0),
        )
        assertEquals(Verdict.NotDone, r.verdict)
    }

    @Test
    fun missingFileIsNotDone() {
        val r = CriteriaJudge.judge(
            Criteria.FileExists("/sdcard/none.md"),
            Observed(fileExists = false, fileBytes = 0),
        )
        assertEquals(Verdict.NotDone, r.verdict)
        org.junit.Assert.assertTrue(r.detail.contains("不存在"))
    }

    @Test
    fun unreadableProbeIsUnknownNotDone() {
        // 探针失败是最危险的情况：绝不能当成"做完了"
        val r = CriteriaJudge.judge(
            Criteria.FileExists("/sdcard/a.md"),
            Observed(readOk = false, readError = "没有权限"),
        )
        assertEquals(Verdict.Unknown, r.verdict)
        assertNotNull(r.detail)
    }

    @Test
    fun screenNodeUsesLenientMatching() {
        // 文案多了空格也要认（复用 MacroLabelMatcher）
        val r = CriteriaJudge.judge(
            Criteria.ScreenNode("发送"),
            Observed(screenTexts = listOf("发 送", "取消")),
        )
        assertEquals(Verdict.Done, r.verdict)
    }

    @Test
    fun screenNodeMissingListsWhatWasSeen() {
        val r = CriteriaJudge.judge(
            Criteria.ScreenNode("发布"),
            Observed(screenTexts = listOf("聊天", "通讯录")),
        )
        assertEquals(Verdict.NotDone, r.verdict)
        org.junit.Assert.assertTrue(r.detail.contains("聊天"))
    }

    @Test
    fun messageCriteriaChecksContent() {
        val done = CriteriaJudge.judge(
            Criteria.Message(target = "文件传输助手", text = "自检 1234"),
            Observed(screenTexts = listOf("自检 1234", "刚刚")),
        )
        assertEquals(Verdict.Done, done.verdict)

        val miss = CriteriaJudge.judge(
            Criteria.Message(target = "文件传输助手", text = "自检 9999"),
            Observed(screenTexts = listOf("你好")),
        )
        assertEquals(Verdict.NotDone, miss.verdict)
        assertNull(null)
    }
}
