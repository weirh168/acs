package com.wangzan101.mika.calls

import com.wangzan101.mika.R

/**
 * 「现在到底会不会自动接听」——接听页顶部那条红条靠它决定。
 *
 * 为什么要有它：`autoAnswerReady` 是好几道门合起来的结论(伴侣权限、内置助手、音频实测、
 * 通知、凭据、待命服务)。以前界面只在「伴侣权限被收回」时提示，其它门没过时
 * 页面照样显示待命中，来电话却一个都不接——用户对"到底接不接"没有可信信号。
 *
 * 这里按**修复顺序**返回第一个卡住的环节，让提示能直接说"卡在哪一步"。
 * 纯函数：只吃配置与运行时状态，不碰系统 API，方便单测。
 */
internal object CallAutoAnswerGate {

    enum class Block {
        /** 门都开了，会接。 */
        NONE,

        /** 总开关关着。 */
        DISABLED,

        /** 总开关开着但"自动接听"关着。 */
        AUTO_OFF,

        /** 伴侣(InCallService)权限被系统收回。 */
        COMPANION,

        /** 内置助手(shell)没连上——最常见的一个。 */
        HELPER,

        /** 通话音频没实测通过：接了也听不见。 */
        AUDIO,

        /** 通知权限没给：来电时起不来。 */
        NOTIFICATIONS,

        /** 语音凭据没配或没连通。 */
        CREDENTIALS,

        /** 后台待命服务没跑。 */
        STANDBY,

        /** 其它(时段外/暂停/没有可接来源)，用 blockedReason 说明。 */
        OTHER,
    }

    /**
     * 返回第一个卡住的环节。`state` 用 `CallRuntimeState` 里那几个就绪标志。
     */
    fun blockOf(config: CallConfig, ready: Readiness): Block = when {
        !config.enabled -> Block.DISABLED
        !config.autoAnswer -> Block.AUTO_OFF
        !ready.manualReady -> Block.COMPANION
        !ready.shellConnected -> Block.HELPER
        !ready.audioReady -> Block.AUDIO
        !ready.notificationsAvailable -> Block.NOTIFICATIONS
        !config.credentialsConfigured -> Block.CREDENTIALS
        !ready.standbyRunning -> Block.STANDBY
        else -> if (ready.autoAnswerReady) Block.NONE else Block.OTHER
    }

    /** 门都开着的判定（给界面用）。 */
    fun willAnswer(config: CallConfig, ready: Readiness): Boolean = blockOf(config, ready) == Block.NONE

    /**
     * 只挑出界面要显示的时刻：总开关与自动接听都开着，但某道门没过。
     * 关掉总开关时不该弹红条（那是用户自己的选择）。
     */
    fun shouldWarn(config: CallConfig, ready: Readiness): Boolean {
        if (!config.enabled || !config.autoAnswer) return false
        val block = blockOf(config, ready)
        return block != Block.NONE
    }

    /** 红条正文的资源 id；配 `reason` 一起显示更具体。 */
    fun messageRes(block: Block): Int = when (block) {
        Block.COMPANION -> R.string.calls_guard_companion
        Block.HELPER -> R.string.calls_notice_helper
        Block.AUDIO -> R.string.calls_notice_audio
        Block.NOTIFICATIONS -> R.string.calls_notice_notifications
        Block.CREDENTIALS -> R.string.calls_notice_credentials
        Block.STANDBY -> R.string.calls_notice_standby
        else -> R.string.calls_notice_other
    }

    /** 判据用的最小就绪快照（从 CallRuntimeState 拷出来，便于测试与解耦）。 */
    data class Readiness(
        val manualReady: Boolean = false,
        val shellConnected: Boolean = false,
        val audioReady: Boolean = false,
        val notificationsAvailable: Boolean = false,
        val standbyRunning: Boolean = false,
        val autoAnswerReady: Boolean = false,
    )
}
