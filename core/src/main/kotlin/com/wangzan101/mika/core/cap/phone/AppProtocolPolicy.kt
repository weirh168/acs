package com.wangzan101.mika.core.cap.phone

import com.wangzan101.mika.core.tool.Verb

/**
 * App 协议语义动作策略：把屏幕工具动词映射成 package 语义动作，
 * 再按 package 的 allowlist 判断。不是只允许某个工具名。
 */
internal object AppProtocolPolicy {
    const val OPEN = "open"
    const val READ = "read"
    const val SCROLL = "scroll"
    const val SEND = "send"
    const val SEARCH = "search"
    const val PLAY = "play"
    const val PAY = "pay"
    const val INPUT = "input"

    val PACKAGES = setOf(
        "com.tencent.mm",
        "com.ss.android.ugc.aweme",
        "com.xingin.xhs",
        "tv.danmaku.bili",
        "com.eg.android.AlipayGphone",
    )

    private val COMMON = setOf(OPEN, READ, SCROLL, INPUT)
    private val ALLOWED = mapOf(
        "com.tencent.mm" to COMMON + setOf(SEND, SEARCH),
        "com.ss.android.ugc.aweme" to COMMON + setOf(SEND, SEARCH),
        // 小红书协议只开放打开/阅读/滚动；发布和发送必须走后续人工确认流程。
        "com.xingin.xhs" to COMMON,
        "tv.danmaku.bili" to COMMON + setOf(PLAY),
        "com.eg.android.AlipayGphone" to COMMON + setOf(PAY),
    )

    fun actionOf(verb: Verb, packageName: String): String? = when (verb) {
        Verb.LaunchApp -> OPEN
        Verb.Observe, Verb.ListElements, Verb.Screenshot, Verb.Describe,
        Verb.FindVisually, Verb.Diagnose, Verb.AppAfterTask -> READ
        Verb.Scroll, Verb.Swipe -> SCROLL
        Verb.TypeText -> if (packageName == "com.ss.android.ugc.aweme") SEARCH else SEND
        Verb.ShareText, Verb.PressKey -> SEND
        Verb.Tap -> when (packageName) {
            "com.eg.android.AlipayGphone" -> PAY
            "tv.danmaku.bili" -> PLAY
            else -> SEND
        }
        Verb.Back, Verb.ClearText -> INPUT
        else -> null
    }

    fun allows(packageName: String, action: String): Boolean =
        action in (ALLOWED[packageName] ?: emptySet())

    fun isSensitive(action: String): Boolean =
        action in setOf(SEND, SEARCH, PLAY, PAY)
}
