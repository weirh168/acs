package com.wangzan101.mika.macro

import com.wangzan101.mika.core.macro.SideEffectGate
import com.wangzan101.mika.core.macro.SideEffectGate.Verdict
import org.junit.Assert.assertEquals
import org.junit.Test

/**
 * 副作用动作的裁决。
 *
 * 这套判错的代价不对称：
 * - 把失败判成成功 → 用户以为发出去了，实际没有（最坏）
 * - 把成功判成不确定 → 用户多点一次，最多重复
 *
 * 所以每条规则都朝"宁可说没确认，也不说成了"的方向偏。
 */
class SideEffectGateTest {

    @Test
    fun negativeSignalVetoesPositiveEvidence() {
        // 气泡在、旁边还有「发送失败」——这就是典型翻车，不能算成功
        val v = SideEffectGate.judge(
            SideEffectGate.Signals(
                expectedTarget = "老王",
                candidates = listOf("老王"),
                screenTexts = listOf("老王", "已发送", "发送失败，点击重发"),
            ),
        )
        assertEquals(Verdict.FAILED, v)
    }

    @Test
    fun wrongTargetStopsEvenWithGoodSignals() {
        val v = SideEffectGate.judge(
            SideEffectGate.Signals(
                expectedTarget = "老王",
                candidates = listOf("老李"),
                screenTexts = listOf("已发送", "已读"),
            ),
        )
        assertEquals(Verdict.WRONG_TARGET, v)
    }

    @Test
    fun duplicateCandidatesAreAmbiguousAndRefused() {
        // 两个同名会话：分不清就不能发
        val v = SideEffectGate.judge(
            SideEffectGate.Signals(
                expectedTarget = "老王",
                candidates = listOf("老王", "老王"),
                screenTexts = listOf("已发送"),
            ),
        )
        assertEquals(Verdict.WRONG_TARGET, v)
    }

    @Test
    fun pendingIsNotDone() {
        val v = SideEffectGate.judge(
            SideEffectGate.Signals(
                expectedTarget = "老王",
                candidates = listOf("老王"),
                screenTexts = listOf("发送中…"),
            ),
        )
        assertEquals(Verdict.PENDING, v)
    }

    @Test
    fun positiveSignalConfirms() {
        val v = SideEffectGate.judge(
            SideEffectGate.Signals(
                expectedTarget = "老王",
                candidates = listOf("老王"),
                screenTexts = listOf("已读", "刚刚"),
            ),
        )
        assertEquals(Verdict.DONE, v)
    }

    @Test
    fun hardEvidenceWinsOverScreen() {
        // 接口/文件这类硬证据比屏幕可信：屏幕可能被刷掉
        val v = SideEffectGate.judge(
            SideEffectGate.Signals(
                expectedTarget = "作品标题A",
                candidates = emptyList(),
                screenTexts = emptyList(),
                hardEvidence = listOf("works/12345 已存在，desc=作品标题A"),
            ),
        )
        assertEquals(Verdict.DONE, v)
    }

    @Test
    fun nothingSeenIsNotSuccess() {
        val v = SideEffectGate.judge(
            SideEffectGate.Signals(
                expectedTarget = "老王",
                candidates = listOf("老王"),
                screenTexts = listOf("你好", "在吗"),
            ),
        )
        assertEquals(Verdict.UNVERIFIED, v)
    }

    @Test
    fun englishNegativesAlsoVeto() {
        val v = SideEffectGate.judge(
            SideEffectGate.Signals(
                expectedTarget = "Bob",
                candidates = listOf("Bob"),
                screenTexts = listOf("Sent", "Failed to send"),
            ),
        )
        assertEquals(Verdict.FAILED, v)
    }
}
