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
    fun earlierExistingAlarmMakesItUnknownNotFailed() {
        // 真机踩过：明天 08:22 已存在，再设 09:45 —— 安卓只暴露"最近那个"，
        // 所以我们**看不到** 09:45。这是读不到，不是没做到，必须判 Unknown。
        val r = CriteriaJudge.judge(
            Criteria.Alarm(hour = 9, minute = 45),
            Observed(alarmHour = 8, alarmMinute = 22),
        )
        assertEquals(Verdict.Unknown, r.verdict)
        assertNotNull(r.retryHint)
    }

    @Test
    fun alarmMismatchSaysWhatItFound() {
        // 系统的下一个闹钟比目标**晚**：说明目标根本没建上 → NotDone
        val r = CriteriaJudge.judge(
            Criteria.Alarm(hour = 7, minute = 30),
            Observed(alarmHour = 9, alarmMinute = 0),
        )
        assertEquals(Verdict.NotDone, r.verdict)
        // 报错要能看懂"系统里现在是什么"
        org.junit.Assert.assertTrue(r.detail.contains("09:00"))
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
    fun fileHashMatchesPrefix() {
        val r = CriteriaJudge.judge(
            Criteria.FileHash("/sdcard/a.md", "9f86d081884c7d65"),
            Observed(fileExists = true, fileBytes = 12, fileSha256 = "9f86d081884c7d659a2feaa0c55ad015a3bf4f1b"),
        )
        assertEquals(Verdict.Done, r.verdict)
    }

    @Test
    fun staleFileIsCaughtByHash() {
        // 旧文件还在、大小也对，只有指纹能拆穿它
        val r = CriteriaJudge.judge(
            Criteria.FileHash("/sdcard/report.md", "9f86d081884c7d65"),
            Observed(fileExists = true, fileBytes = 4096, fileSha256 = "aaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaa"),
        )
        assertEquals(Verdict.NotDone, r.verdict)
    }

    @Test
    fun unreadableHashIsUnknown() {
        val r = CriteriaJudge.judge(
            Criteria.FileHash("/sdcard/a.md", "9f86d081884c7d65"),
            Observed(fileExists = true, fileBytes = 10, fileSha256 = null),
        )
        assertEquals(Verdict.Unknown, r.verdict)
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
