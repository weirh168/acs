package com.wangzan101.mika.core.action

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/** 风控严格的 App(微信/支付宝/小红书/抖音)规则写死:不读设置、不能放宽。 */
class StrictPacingTest {
    @org.junit.Before fun enablePacing() { PacingBudget.enforceWithoutStorage = true; PacingBudget.reset() }
    @org.junit.After fun disablePacing() { PacingBudget.reset(); PacingBudget.enforceWithoutStorage = false }

    private val apps = listOf("com.tencent.mm", "com.eg.android.AlipayGphone", "com.xingin.xhs", "com.ss.android.ugc.aweme")

    @Test fun theseAppsAreStrict() {
        apps.forEach { assertTrue(it, PacingBudget.isStrict(it)) }
        assertTrue(!PacingBudget.isStrict("com.android.settings"))
    }

    @Test fun strictDailyOutwardIsOne() {
        apps.forEach { pkg ->
            PacingBudget.reset()
            val now = 50_000_000L
            assertTrue(PacingBudget.acquire(pkg, PacingBudget.Kind.OUTWARD, now) is PacingBudget.Verdict.Ok)
            val second = PacingBudget.acquire(pkg, PacingBudget.Kind.OUTWARD, now + 120_000L)
            assertTrue(pkg, second is PacingBudget.Verdict.Deny)
        }
    }

    @Test fun strictWaitHasHumanFloor() {
        PacingBudget.reset()
        val pkg = "com.tencent.mm"
        val now = 60_000_000L
        PacingBudget.acquire(pkg, PacingBudget.Kind.WRITE, now)
        val second = PacingBudget.acquire(pkg, PacingBudget.Kind.WRITE, now)
        assertTrue(second is PacingBudget.Verdict.Wait)
        assertTrue((second as PacingBudget.Verdict.Wait).ms >= 1_500L)
    }

    @Test fun strictRiskCooldownAtLeastFourHours() {
        PacingBudget.reset()
        val now = 70_000_000L
        PacingBudget.onRisk("com.xingin.xhs", now)
        assertTrue(PacingBudget.cooldownLeftMs("com.xingin.xhs", now) >= 4 * 3_600_000L - 1_000L)
    }

    @Test fun strictFactorNeverRecoversPastCap() {
        PacingBudget.reset()
        val pkg = "com.eg.android.AlipayGphone"
        var now = 80_000_000L
        repeat(40) {
            now += 61_000L
            PacingBudget.onSuccess(pkg, now)
        }
        assertTrue(PacingBudget.factor(pkg) <= 0.6)
    }

    @Test fun strictTypingIsSlowerAndSmallerGroups() {
        val text = "你好世界这是测试"
        val strict = HumanRhythm.typingChunks(text, strict = true)
        assertEquals(text, strict.joinToString(""))
        assertTrue(strict.all { it.length <= 2 })
        repeat(100) {
            val d = HumanRhythm.typingDelayMs(strict = true)
            assertTrue(d >= 150L)
        }
    }
}
