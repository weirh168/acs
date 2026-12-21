package com.wangzan101.mika.macro

import com.wangzan101.mika.core.macro.ForegroundGuard
import com.wangzan101.mika.core.macro.ForegroundGuard.Verdict
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * 动手前的"前台校验"。
 *
 * 起因：真机上点长按删短信时前台被切走，那一下落在了别的 App 上。
 * 这类事故的共同点是——**不在正确界面上，却继续点**。
 * 所以判定必须保守：读不到、不是目标、是系统弹窗，都要停。
 */
class ForegroundGuardTest {

    @Test
    fun samePackageIsOk() {
        val c = ForegroundGuard.check("com.hihonor.mms", "com.hihonor.mms")
        assertTrue(c.canAct)
        assertEquals("", c.reason())
    }

    @Test
    fun otherAppIsRejected() {
        val c = ForegroundGuard.check("com.hihonor.mms", "com.tencent.mm")
        assertFalse(c.canAct)
        assertEquals(Verdict.WrongApp, c.verdict)
        assertTrue(c.reason().contains("com.tencent.mm"))
    }

    @Test
    fun nullForegroundIsUnknownNotOk() {
        // 读不到前台时绝不能默认"可以动手"
        val c = ForegroundGuard.check("com.hihonor.mms", null)
        assertFalse(c.canAct)
        assertEquals(Verdict.Unknown, c.verdict)
    }

    @Test
    fun blankForegroundIsUnknown() {
        assertFalse(ForegroundGuard.check("com.hihonor.mms", "   ").canAct)
    }

    @Test
    fun systemDialogsAreRecognised() {
        // 实测的那个权限框：后台启动时弹的
        assertTrue(ForegroundGuard.isSystemOverlay("com.hihonor.android.internal.app"))
        assertTrue(ForegroundGuard.isSystemOverlay("com.android.systemui"))
        assertFalse(ForegroundGuard.isSystemOverlay("com.hihonor.mms"))
        assertFalse(ForegroundGuard.isSystemOverlay(null))
    }

    @Test
    fun clonePackageIsNotTheSameApp() {
        // 分身是另一个包名/用户，不能当成同一个目标放过去
        val c = ForegroundGuard.check("com.tencent.mm", "com.tencent.mm.clone")
        assertFalse(c.canAct)
    }
}
