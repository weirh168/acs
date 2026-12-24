package com.wangzan101.mika.wechat

import android.app.Notification
import android.content.Context
import android.service.notification.StatusBarNotification
import com.wangzan101.mika.core.agent.LatencyTrace
import com.wangzan101.mika.BuildConfig

/**
 * 微信 VoIP 来电检测:只在通知层判断,不碰微信进程。
 * 判据统一走 [WeChatCallRules];命中后交给 [WeChatCallNotifier] 弹一个「让 AI 接」的入口。
 */
object WeChatCallDetector {
    private const val PKG = "com.tencent.mm"

    @Volatile
    private var lastPromptAt = 0L

    fun offer(context: Context, sbn: StatusBarNotification): Boolean {
        if (!BuildConfig.WECHAT_CALL) return false
        if (sbn.packageName != PKG) return false
        val n: Notification = sbn.notification ?: return false
        val title = n.extras?.getCharSequence(Notification.EXTRA_TITLE)?.toString().orEmpty()
        val text = n.extras?.getCharSequence(Notification.EXTRA_TEXT)?.toString().orEmpty()
        val signal = WeChatCallRules.classify(
            WeChatNotificationFacts(
                title = title,
                text = text,
                categoryIsCall = n.category == Notification.CATEGORY_CALL,
                hasFullScreenIntent = n.fullScreenIntent != null,
            ),
        )
        // 只有判定为「来电」才弹入口:以前只要正文里出现「通话」就弹,群里提一句也会被打扰
        if (signal != WeChatCallSignal.CALL) return false
        val now = System.currentTimeMillis()
        if (now - lastPromptAt < 30_000L) return false
        lastPromptAt = now
        LatencyTrace.mark("wechat.detected")
        WeChatCallLog.append(context, "wechat-detect.log", "offer id=" + sbn.id + " title=" + title + " text=" + text + " cat=" + n.category)
        runCatching { WeChatCallNotifier.prompt(context.applicationContext, title.ifBlank { "微信来电" }, text) }
            .onFailure { WeChatCallLog.append(context, "wechat-detect.log", "prompt error " + it.javaClass.simpleName) }
        return true
    }

    /** 页面兜底:没有通知时也能弹入口。 */
    fun promptFromWindow(context: Context) {
        if (!BuildConfig.WECHAT_CALL) return
        LatencyTrace.mark("wechat.window")
        WeChatCallLog.append(context, "wechat-detect.log", "window match")
        runCatching { WeChatCallNotifier.prompt(context.applicationContext, "微信来电", "检测到微信通话页") }
            .onFailure { WeChatCallLog.append(context, "wechat-detect.log", "prompt error " + it.javaClass.simpleName) }
    }
}
