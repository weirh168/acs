package com.wangzan101.mika.calls

import com.wangzan101.mika.calls.CallAutoAnswerGate.Block
import com.wangzan101.mika.calls.CallAutoAnswerGate.Readiness
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * 「现在会不会自动接听」的判据。
 *
 * 这套逻辑决定界面上那条红条要不要出现，所以两头都要钉死：
 * 该报的必须报（别让用户以为在待命），不该报的别乱报（关了总开关是自己的选择）。
 */
class CallAutoAnswerGateTest {

    private fun ready(
        manualReady: Boolean = true,
        shellConnected: Boolean = true,
        audioReady: Boolean = true,
        notificationsAvailable: Boolean = true,
        standbyRunning: Boolean = true,
        autoAnswerReady: Boolean = true,
    ) = Readiness(manualReady, shellConnected, audioReady, notificationsAvailable, standbyRunning, autoAnswerReady)

    private fun config(enabled: Boolean = true, autoAnswer: Boolean = true, creds: Boolean = true) =
        CallConfig(enabled = enabled, autoAnswer = autoAnswer, credentialsConfigured = creds)

    @Test
    fun allGatesOpenMeansItWillAnswer() {
        assertTrue(CallAutoAnswerGate.willAnswer(config(), ready()))
        assertFalse(CallAutoAnswerGate.shouldWarn(config(), ready()))
    }

    @Test
    fun helperNotConnectedIsTheBlockedCaseWeHit() {
        // 真机上遇到的那次：配置全绿，但内置助手没连上 → 一个电话都不会接
        val r = ready(shellConnected = false, autoAnswerReady = false)
        assertEquals(Block.HELPER, CallAutoAnswerGate.blockOf(config(), r))
        assertTrue(CallAutoAnswerGate.shouldWarn(config(), r))
    }

    @Test
    fun audioNotVerifiedBlocksBeforeHelperCheck() {
        // 顺序：伴侣 → 助手 → 音频
        val r = ready(shellConnected = false, audioReady = false, autoAnswerReady = false)
        assertEquals(Block.HELPER, CallAutoAnswerGate.blockOf(config(), r))
        val r2 = ready(audioReady = false, autoAnswerReady = false)
        assertEquals(Block.AUDIO, CallAutoAnswerGate.blockOf(config(), r2))
    }

    @Test
    fun companionPermissionLostIsReportedFirst() {
        val r = ready(manualReady = false, autoAnswerReady = false)
        assertEquals(Block.COMPANION, CallAutoAnswerGate.blockOf(config(), r))
    }

    @Test
    fun disabledByUserDoesNotWarn() {
        // 用户自己关的总开关，不该弹红条
        val r = ready(autoAnswerReady = false)
        assertFalse(CallAutoAnswerGate.shouldWarn(config(enabled = false), r))
        assertFalse(CallAutoAnswerGate.shouldWarn(config(autoAnswer = false), r))
    }

    @Test
    fun credentialsMissingIsReported() {
        val r = ready()
        assertEquals(Block.CREDENTIALS, CallAutoAnswerGate.blockOf(config(creds = false), r))
    }

    @Test
    fun standbyNotRunningIsReported() {
        val r = ready(standbyRunning = false, autoAnswerReady = false)
        assertEquals(Block.STANDBY, CallAutoAnswerGate.blockOf(config(), r))
    }

    @Test
    fun audioModeSwitchesToTheOtherRoute() {
        // 建音频通道失败时要能换一条路重试一次
        assertEquals(CallAudioMode.REDIRECT, CallAudioMode.DIRECT.other())
        assertEquals(CallAudioMode.DIRECT, CallAudioMode.REDIRECT.other())
        // 换两次回到原地（只重试一次，不会来回弹）
        assertEquals(CallAudioMode.DIRECT, CallAudioMode.DIRECT.other().other())
    }

    @Test
    fun helperHealPolicyOnlyRetriesWhenUseful() {
        val now = 1_000_000L
        // 助手在跑：不动（别把正常连接打断）
        assertEquals(CallStability.HelperAction.NONE,
            CallStability.helperAction(CallStability.HelperState(paired = true, running = true), now))
        // 没配对：重连是无效动作
        assertEquals(CallStability.HelperAction.NONE,
            CallStability.helperAction(CallStability.HelperState(paired = false, running = false), now))
        // 配过对、没在跑、没试过 → 该试
        assertEquals(CallStability.HelperAction.RETRY,
            CallStability.helperAction(CallStability.HelperState(paired = true, running = false), now))
        // 刚试过（冷却期内）→ 不再试
        assertEquals(CallStability.HelperAction.NONE,
            CallStability.helperAction(
                CallStability.HelperState(paired = true, running = false, lastRetryAtMs = now - 30_000L), now))
        // 冷却过了 → 再试
        assertEquals(CallStability.HelperAction.RETRY,
            CallStability.helperAction(
                CallStability.HelperState(paired = true, running = false, lastRetryAtMs = now - 61_000L), now))
    }

    @Test
    fun standbyHealPolicyRespectsUserAndThrottles() {
        fun act(auth: Boolean = true, userDisabled: Boolean = false, enabled: Boolean = true,
                autoAnswer: Boolean = true, since: Long = 60_000L) =
            CallStability.standbyAction(auth, userDisabled, enabled, autoAnswer, since)

        // 该重启的情况
        assertEquals(CallStability.StandbyAction.RESTART, act())
        // 用户亲手关掉：绝不重启（"我明明关了它还在跑"）
        assertEquals(CallStability.StandbyAction.NONE, act(userDisabled = true))
        // 总开关/自动接听关着：不重启
        assertEquals(CallStability.StandbyAction.NONE, act(enabled = false))
        assertEquals(CallStability.StandbyAction.NONE, act(autoAnswer = false))
        // 没授权后台待命：不重启（重启也会被系统挡）
        assertEquals(CallStability.StandbyAction.NONE, act(auth = false))
        // 10 秒内刚重启过：不立刻重启，退成 30 秒急救巡检
        assertEquals(CallStability.StandbyAction.THROTTLE, act(since = 5_000L))
        // 过 10 秒：可以再立刻重启
        assertEquals(CallStability.StandbyAction.RESTART, act(since = 11_000L))
    }

    @Test
    fun unknownBlockerStillWarns() {
        // 各标志都说就绪但总判据说不能接：也要报，用 OTHER 兜底说明原因
        val r = ready(autoAnswerReady = false)
        assertEquals(Block.OTHER, CallAutoAnswerGate.blockOf(config(), r))
        assertTrue(CallAutoAnswerGate.shouldWarn(config(), r))
    }
}
