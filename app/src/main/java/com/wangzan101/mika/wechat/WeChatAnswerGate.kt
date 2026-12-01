package com.wangzan101.mika.wechat

/**
 * 「等一会儿再代接」之后,还要不要真的接。
 *
 * 用户把延迟设成 2/5/10 秒,是为了给自己接电话的机会;等待结束时可能:
 * - AudioManager 已经进入通话态(用户自己接了),这时不能顶上去;
 * - 或者只是对方还没挂、页面也没渲染出来。
 *
 * 判据只看音频模式,**不看是否认出通话页**:这台手机上的微信通话页并不把「接听」暴露成无障碍节点
 * (历史上 ACS 一直是靠盲点 x=853,y=1992 接起来的),拿「有没有认出通话页」当前置条件会把本来能接的
 * 来电全部挡掉。认出通话页只写进日志,用来判断走的是节点路还是盲点路。
 *
 * 判据抽成纯函数,便于单测(不依赖 Android 的 AudioManager 常量)。
 */
object WeChatAnswerGate {
    /** 对端已挂断/用户已接时,会话返回这个码;上层据此不弹失败通知。 */
    const val SKIPPED = "WX_SKIPPED"

    private const val MODE_IN_CALL = 2 // AudioManager.MODE_IN_CALL
    private const val MODE_IN_COMMUNICATION = 3 // AudioManager.MODE_IN_COMMUNICATION

    fun shouldAnswer(modeNow: Int): Boolean = modeNow != MODE_IN_CALL && modeNow != MODE_IN_COMMUNICATION

    /** 会话被跳过的原因(写日志用)。 */
    fun skipReason(modeNow: Int): String = "already_in_call(mode=$modeNow)"
}
