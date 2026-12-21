package com.wangzan101.mika.core.tool

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class AppConfirmationTest {
    private fun token(createdAtMs: Long, scope: String = "task") = AppConfirmation(
        nonce = "n",
        packageName = "com.tencent.mm",
        verb = "send",
        argsJson = "{}",
        scope = scope,
        createdAtMs = createdAtMs,
    )

    @Test fun expiresAfterThirtySeconds() {
        val t = token(1_000L)
        assertFalse(t.isExpired(30_999L))
        assertFalse(t.isExpired(31_000L))
        assertTrue(t.isExpired(31_001L))
    }

    @Test fun bindsPackageActionArgsAndScope() {
        val t = token(1_000L)
        assertTrue(t.matches("com.tencent.mm", "send", "{}", "task", 2_000L))
        assertFalse(t.matches("com.xingin.xhs", "send", "{}", "task", 2_000L))
        assertFalse(t.matches("com.tencent.mm", "pay", "{}", "task", 2_000L))
        assertFalse(t.matches("com.tencent.mm", "send", "{\"x\":1}", "task", 2_000L))
        assertFalse(t.matches("com.tencent.mm", "send", "{}", "other", 2_000L))
        assertFalse(t.matches("com.tencent.mm", "send", "{}", "task", 31_001L))
    }

    @Test fun crossTaskScopeIsolation() {
        val t = token(1_000L)
        assertFalse(t.matches("com.tencent.mm", "send", "{}", "task-b", 2_000L))
    }

    @Test fun concurrentTokensAreIndependent() {
        val a = token(1_000L, "task-a")
        val b = token(1_000L, "task-a")
        assertTrue(a.matches("com.tencent.mm", "send", "{}", "task-a", 2_000L))
        assertTrue(b.matches("com.tencent.mm", "send", "{}", "task-a", 2_000L))
        assertFalse(a.matches("com.tencent.mm", "send", "{}", "task-b", 2_000L))
    }
}
