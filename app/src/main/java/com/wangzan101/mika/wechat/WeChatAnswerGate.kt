package com.wangzan101.mika.wechat

/**
 * 「等一会儿再代接」之后,还要不要真的接。
 *
 * 用户把延迟设成 2/5/10 秒,是为了给自己接电话的机会;等待结束时可能:
 * - 通话页没了(对方已挂断),这时不该再乱点;
 * - AudioManager 已经进入通话态(用户自己接了),这时更不能顶上去。
 *
 * 判据抽成纯函数,便于单测(不依赖 Android 的 AudioManager 常量)。
 */
object WeChatAnswerGate {
    /** 对端已挂断/没有通话页时,会话返回这个码;上层据此不弹失败通知。 */
    const val SKIPPED = "WX_SKIPPED"

    private const val MODE_IN_CALL = 2 // AudioManager.MODE_IN_CALL
    private const val MODE_IN_COMMUNICATION = 3 // AudioManager.MODE_IN_COMMUNICATION

    fun shouldAnswer(modeNow: Int, pagePresent: Boolean): Boolean =
        pagePresent && modeNow != MODE_IN_CALL && modeNow != MODE_IN_COMMUNICATION

    /** 会话被跳过的原因文案(写日志用)。 */
    fun skipReason(modeNow: Int, pagePresent: Boolean): String = when {
        !pagePresent -> "no_call_page"
        else -> "already_in_call(mode=$modeNow)"
    }
}
