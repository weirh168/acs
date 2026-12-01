package com.wangzan101.mika.core.action

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class RiskWatchTest {
    @Test fun detectsVerificationAndRateWords() {
        assertEquals("验证码", RiskWatch.hit("请输入验证码以继续"))
        assertEquals("操作频繁", RiskWatch.hit("操作频繁，请稍后再试"))
        assertEquals("账号异常", RiskWatch.hit("账号异常，请重新登录"))
    }

    @Test fun ignoresNormalScreens() {
        assertNull(RiskWatch.hit("设置 WLAN 蓝牙 移动网络"))
    }
}

class PacingBudgetTest {
    @org.junit.Before fun enablePacing() { PacingBudget.enforceWithoutStorage = true; PacingBudget.reset() }
    @org.junit.After fun disablePacing() { PacingBudget.reset(); PacingBudget.enforceWithoutStorage = false }

    @Test fun readIsAlwaysAllowed() {
        PacingBudget.reset()
        assertEquals(PacingBudget.Verdict.Ok, PacingBudget.acquire("com.tencent.mm", PacingBudget.Kind.READ, 1_000_000L))
    }

    @Test fun burstThenWaitWithJitter() {
        PacingBudget.reset()
        val pkg = "com.tencent.mm"
        assertTrue(PacingBudget.acquire(pkg, PacingBudget.Kind.WRITE, 1_000_000L) is PacingBudget.Verdict.Ok)
        // 微信 burst=2:第二次仍可,第三次要等
        PacingBudget.acquire(pkg, PacingBudget.Kind.WRITE, 1_000_001L)
        val third = PacingBudget.acquire(pkg, PacingBudget.Kind.WRITE, 1_000_002L)
        assertTrue(third is PacingBudget.Verdict.Wait)
        val ms = (third as PacingBudget.Verdict.Wait).ms
        assertTrue("等待应有抖动且不超过 3 分钟", ms in 400L..180_000L)
    }

    @Test fun dailyOutwardQuotaDenies() {
        PacingBudget.reset()
        val pkg = "com.eg.android.AlipayGphone"
        var denied = false
        var t = 2_000_000L
        repeat(6) {
            t += 60_000L
            if (PacingBudget.acquire(pkg, PacingBudget.Kind.OUTWARD, t) is PacingBudget.Verdict.Deny) denied = true
        }
        assertTrue("支付宝对外动作每日上限应触发 Deny", denied)
    }
}
