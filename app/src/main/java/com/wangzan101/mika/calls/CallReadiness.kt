package com.wangzan101.mika.calls

/**
 * 「现在能不能自动接听」的唯一判据(纯配置层)。
 *
 * 背景:以前这件事被分散在四处各算一遍——
 * [CallPolicy.callerAllowed](看号码)、`CallRuntime.autoAnswerBlocker`(看音频/来源/助手)、
 * [CallStandbyPolicy.optedIn](看待命)、`MikaInCallService`(裸读 prefs);
 * 于是界面显示"待命中"、自愈判 false、真正接听时又被静默拒,用户对"到底接不接"没有可信信号。
 *
 * 这里只判断**配置/用户选择**这一层(不涉及运行时:助手是否连着、通知是否就绪、音频通道是否可用)。
 * 运行时那层放在 `CallRuntime.prerequisite` 里,两层的结论都通过 [reason] 汇总。
 */
internal object CallReadiness {
    /**
     * 配置层不就绪的原因;null = 配置上可以接(还要再过运行时那道门)。
     *
     * @param nowMs 判断接听时段与"临时暂停"用的时钟(测试可注入)。
     */
    fun configReason(config: CallConfig, nowMs: Long = System.currentTimeMillis()): String? = when {
        !config.enabled -> "AI 电话已关闭"
        !config.autoAnswer -> "自动接听未开启"
        // 音频没实测过就接:对方说什么 AI 都听不见、AI 说话对方也听不到——宁可先不接
        !config.audioVerified -> "请先确认当前模式的双向通话音频"
        !CallPolicy.inActiveWindow(config, nowMs) -> "当前不在接听时段"
        CallPolicy.autoAnswerPauseRemainingMs(config, nowMs) > 0L -> "自动接听已暂停"
        // 没有可接的号码来源等于"接也接不到谁"
        !CallPolicy.answersSomeCallers(config) -> "还没有允许 AI 接的号码来源"
        !config.credentialsConfigured -> "请先配置实时语音凭据"
        else -> null
    }

    /** 配置层是否就绪(不代替运行时检查)。 */
    fun configReady(config: CallConfig, nowMs: Long = System.currentTimeMillis()): Boolean =
        configReason(config, nowMs) == null
}
