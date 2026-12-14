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

/**
 * 稳定性自愈的第一步：内置助手（shell）该不该重连。
 *
 * 助手是自动接听的硬前提：它一掉，`autoAnswerReady` 立刻变 false、一个电话都不接。
 * 但它会自己重连（配过对的机器），只是要人/系统给它一个机会。这里按"该不该试"做判定，
 * 避免两种情况：
 * - 它明明在跑还反复 retry（把正常的连接打断）
 * - 没配对过也 retry（那是无效动作，会刷日志）
 * - 刚试过又试（一秒钟几十次）
 */
internal object CallStability {

    enum class HelperAction { NONE, RETRY }

    data class HelperState(
        val paired: Boolean,
        val running: Boolean,
        /** 上次尝试重连的时间（毫秒）；0 表示没试过。 */
        val lastRetryAtMs: Long = 0L,
    )

    /** 两次重连尝试至少隔这么久，别把系统连接打断、也别刷爆日志。 */
    const val RETRY_COOLDOWN_MS = 60_000L

    /** 待命服务被杀后：绝不给用户"我明明关了它还在跑"的感觉，也不做重启风暴。 */
    enum class StandbyAction { NONE, RESTART, THROTTLE }

    /** 两次立刻重启至少隔这么久，再快就退化成 30 秒急救巡检。 */
    const val STANDBY_RESTART_COOLDOWN_MS = 10_000L

    fun standbyAction(
        authorized: Boolean,
        userDisabled: Boolean,
        enabled: Boolean,
        autoAnswer: Boolean,
        sinceLastRestartMs: Long,
    ): StandbyAction = when {
        !authorized || userDisabled || !enabled || !autoAnswer -> StandbyAction.NONE
        sinceLastRestartMs < STANDBY_RESTART_COOLDOWN_MS -> StandbyAction.THROTTLE
        else -> StandbyAction.RESTART
    }

    fun helperAction(state: HelperState, nowMs: Long): HelperAction = when {
        state.running -> HelperAction.NONE
        !state.paired -> HelperAction.NONE
        state.lastRetryAtMs > 0 && nowMs - state.lastRetryAtMs < RETRY_COOLDOWN_MS -> HelperAction.NONE
        else -> HelperAction.RETRY
    }
}
