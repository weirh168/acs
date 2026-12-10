package com.wangzan101.mika.calls

import com.wangzan101.mika.i18n.ChineseTexts
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test

/** 「能不能接」的唯一判据:每一道门都要有对应原因,顺序稳定。 */
class CallReadinessTest {
    /** 文案来自资源，断言写的是中文，所以先把界面文字固定成简体中文。 */
    @get:Rule val texts = ChineseTexts()
    private fun ready() = CallConfig(
        enabled = true,
        autoAnswer = true,
        audioVerified = true,
        credentialsConfigured = true,
        preset = CallPreset.ALL,
    )

    @Test
    fun configReasonCoversEveryGate() {
        assertEquals("AI 电话已关闭", CallReadiness.configReason(ready().copy(enabled = false)))
        assertEquals("自动接听未开启", CallReadiness.configReason(ready().copy(autoAnswer = false)))
        assertEquals("请先确认当前模式的双向通话音频", CallReadiness.configReason(ready().copy(audioVerified = false)))
        assertEquals(
            "还没有允许 AI 接的号码来源",
            CallReadiness.configReason(ready().copy(preset = CallPreset.LIST, allowedIncomingNumbers = emptySet())),
        )
        assertEquals("请先配置实时语音凭据", CallReadiness.configReason(ready().copy(credentialsConfigured = false)))
    }

    @Test
    fun pauseAndWindowAreReportedNotSwallowed() {
        val paused = ready().copy(autoAnswerPausedUntilMs = System.currentTimeMillis() + 60_000)
        assertEquals("自动接听已暂停", CallReadiness.configReason(paused))
    }

    @Test
    fun readyConfigHasNoReason() {
        assertNull(CallReadiness.configReason(ready()))
        assertTrue(CallReadiness.configReady(ready()))
    }
}
