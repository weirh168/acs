package com.wangzan101.mika.core.action

import org.junit.Assert.assertTrue
import org.junit.Test

class PacingBudgetCooldownTest {
    @org.junit.Before fun enablePacing() { PacingBudget.enforceWithoutStorage = true; PacingBudget.reset() }
    @org.junit.After fun disablePacing() { PacingBudget.reset(); PacingBudget.enforceWithoutStorage = false }

    // 用非严格 App 验证通用冷却档位(1h→4h);严格 App 的 4h/24h 在 StrictPacingTest 里
    private val pkg = "com.example.demo"

    @Test fun riskTriggersCooldownAndDenies() {
        PacingBudget.reset()
        val now = 10_000_000L
        PacingBudget.onRisk(pkg, now)
        val v = PacingBudget.acquire(pkg, PacingBudget.Kind.WRITE, now + 1_000L)
        assertTrue(v is PacingBudget.Verdict.Deny)
        assertTrue((v as PacingBudget.Verdict.Deny).reason.contains("冷却"))
    }

    @Test fun cooldownEscalatesOneHourThenFour() {
        PacingBudget.reset()
        val now = 20_000_000L
        PacingBudget.onRisk(pkg, now)
        assertTrue(PacingBudget.cooldownLeftMs(pkg, now) in 3_000_000L..3_600_000L)
        PacingBudget.onRisk(pkg, now)
        assertTrue(PacingBudget.cooldownLeftMs(pkg, now) in 14_000_000L..14_400_000L)
    }

    @Test fun freqHalvesRateFactor() {
        PacingBudget.reset()
        val now = 30_000_000L
        PacingBudget.onError(pkg, RateErrors.Kind.FREQ, now)
        assertTrue(PacingBudget.factor(pkg) <= 0.5)
        PacingBudget.onError(pkg, RateErrors.Kind.FREQ, now)
        assertTrue(PacingBudget.factor(pkg) <= 0.25)
    }

    @Test fun badHealthSwitchesToReadOnly() {
        PacingBudget.reset()
        val now = 40_000_000L
        repeat(6) { PacingBudget.onError(pkg, RateErrors.Kind.QUOTA, now) }
        val v = PacingBudget.acquire(pkg, PacingBudget.Kind.WRITE, now)
        assertTrue(v is PacingBudget.Verdict.Deny)
    }
}
