package com.wangzan101.mika.wechat

import android.app.Notification
import android.content.Context
import android.service.notification.StatusBarNotification
import com.wangzan101.mika.core.agent.LatencyTrace

/**
 * 微信 VoIP 来电检测:只在通知层判断,不碰微信进程。
 * 命中后交给 [WeChatCallNotifier] 弹一个「让 AI 接」的入口(半自动的关键:由用户点)。
 */
object WeChatCallDetector {
    private const val PKG = "com.tencent.mm"
    private val RING = Regex("语音通话|视频通话|邀请你通话|通话邀请|语音聊天")

    @Volatile
    private var lastPromptAt = 0L

    fun offer(context: Context, sbn: StatusBarNotification): Boolean {
        if (sbn.packageName != PKG) return false
        log(context, "offer id=" + sbn.id)
        val n: Notification = sbn.notification ?: return false
        val title = n.extras?.getCharSequence(Notification.EXTRA_TITLE)?.toString().orEmpty()
        val text = n.extras?.getCharSequence(Notification.EXTRA_TEXT)?.toString().orEmpty()
        val combined = title + " " + text
        val looksCall = n.category == Notification.CATEGORY_CALL || RING.containsMatchIn(combined) || n.fullScreenIntent != null
        if (!looksCall) return false
        val now = System.currentTimeMillis()
        if (now - lastPromptAt < 30_000L) return false
        lastPromptAt = now
        LatencyTrace.mark("wechat.detected")
        log(context, "match title=" + title + " text=" + text + " cat=" + n.category)
        runCatching { WeChatCallNotifier.prompt(context.applicationContext, title.ifBlank { "微信来电" }, text) }
            .onFailure { log(context, "prompt error " + it.javaClass.simpleName) }
        return true
    }

    /** 页面兜底:没有通知时也能弹入口。 */
    fun promptFromWindow(context: Context) {
        LatencyTrace.mark("wechat.window")
        log(context, "window match")
        runCatching { WeChatCallNotifier.prompt(context.applicationContext, "微信来电", "检测到微信通话页") }
            .onFailure { log(context, "prompt error " + it.javaClass.simpleName) }
    }

    private fun log(context: Context, line: String) {
        runCatching {
            val dir = context.getExternalFilesDir(null) ?: context.filesDir
            java.io.File(dir, "wechat-detect.log").appendText(System.currentTimeMillis().toString() + " " + line + "\n")
        }
    }
}
