package com.wangzan101.mika.wechat

/** 一条微信通知在「代接」问题上的分类结果。 */
enum class WeChatCallSignal {
    /** 确实是来电(或通话页),可以按策略代接。 */
    CALL,

    /** 是微信消息/消息汇总,不代接。 */
    MESSAGE,

    /** 与通话无关,忽略。 */
    IGNORE,
}

/** 分类只需要这几个事实,便于脱离 Android 单测。 */
data class WeChatNotificationFacts(
    val title: String,
    val text: String,
    val categoryIsCall: Boolean,
    val hasFullScreenIntent: Boolean,
)

/**
 * 微信来电判据。集中在一处,避免通知层([WeChatCallDetector])和无障碍层([WeChatCallWatcher])
 * 各写一套正则、越改越不一致。
 *
 * 实测(3.25,HONOR 70)微信来电通知的正文是「语音通话中 / 视频通话中」,消息汇总形如
 * 「[2条]老婆: [语音通话]」——后者必须按消息处理,否则群里一提「语音通话」就会误代接。
 */
object WeChatCallRules {
    private val AGGREGATE = Regex("""^\[\d+条]""")

    /**
     * 只认「通话状态」字眼,不认「语音通话/视频通话」这种名词——
     * 聊天里随口一句「晚上语音通话？」不该被当成来电去代接。
     */
    private val CALL_STATE = Regex("通话中|邀请你(语音|视频)?通话|通话邀请|等待接听|正在呼叫|接听|挂断")
    private val CALL_PAGE = Regex("""(?i)voip|videoactivity|videocall|^call""")

    fun classify(facts: WeChatNotificationFacts): WeChatCallSignal {
        val title = facts.title.trim()
        val text = facts.text.trim()
        // 消息汇总先判:category 有时也是 CALL,但正文以 [N条] 开头
        if (AGGREGATE.containsMatchIn(text) || AGGREGATE.containsMatchIn(title)) return WeChatCallSignal.MESSAGE
        if (facts.categoryIsCall || facts.hasFullScreenIntent) return WeChatCallSignal.CALL
        if (CALL_STATE.containsMatchIn(text) || CALL_STATE.containsMatchIn(title)) return WeChatCallSignal.CALL
        // 名词形式只在提起通话,按消息处理
        if (title.contains("通话") || text.contains("通话")) return WeChatCallSignal.MESSAGE
        return WeChatCallSignal.IGNORE
    }

    /** 无障碍事件:这个窗口/文字像不像微信通话页。 */
    fun looksCallPage(className: String, text: String): Boolean =
        text.contains("接听") || text.contains("挂断") || CALL_PAGE.containsMatchIn(className)
}
