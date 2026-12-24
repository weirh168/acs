package com.wangzan101.mika.wechat

import android.app.Notification
import android.content.Context
import android.view.accessibility.AccessibilityEvent
import com.wangzan101.mika.BuildConfig

/**
 * 无障碍侧兜底:微信不来电通知(或通知被折叠)时,通话页一出现就代接。
 *
 * 判据统一走 [WeChatCallRules];是否真的自动接管由用户设置 [WeChatCallPrefs.autoAnswer] 决定,
 * 关着的时候只弹「让 AI 接」的入口通知。
 */
object WeChatCallWatcher {
    private const val PKG = "com.tencent.mm"

    // 通知和窗口各用各的冷却:一条被判成「不是来电」的通知不能把窗口兜底也堵 30 秒
    @Volatile private var lastNotifAt = 0L
    @Volatile private var lastWindowAt = 0L

    fun onEvent(context: Context, event: AccessibilityEvent) {
        if (!BuildConfig.WECHAT_CALL) return
        if (event.packageName?.toString() != PKG) return
        val type = event.eventType
        if (type == AccessibilityEvent.TYPE_NOTIFICATION_STATE_CHANGED) {
            onNotification(context, event)
            return
        }
        if (type != AccessibilityEvent.TYPE_WINDOW_STATE_CHANGED && type != AccessibilityEvent.TYPE_WINDOW_CONTENT_CHANGED) return
        onWindow(context, event)
    }

    private fun onNotification(context: Context, event: AccessibilityEvent) {
        val n = event.parcelableData as? Notification ?: return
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
        if (signal != WeChatCallSignal.CALL) return
        WeChatLaunch.remember(n.fullScreenIntent ?: n.contentIntent)
        val now = System.currentTimeMillis()
        if (now - lastNotifAt < 30_000L) return
        lastNotifAt = now
        val prefs = WeChatCallPrefs.forContext(context)
        WeChatCallLog.append(
            context, "wechat-detect.log",
            "notif title=" + title + " text=" + text + " cat=" + n.category + " auto=" + prefs.autoAnswer,
        )
        if (prefs.autoAnswer) {
            WeChatAutoRunner.start(context, title, text)
        } else {
            // 用户关了自动代接:只给入口,让他自己点「让 AI 接」
            runCatching { WeChatCallNotifier.prompt(context.applicationContext, title.ifBlank { "微信来电" }, text) }
        }
    }

    private fun onWindow(context: Context, event: AccessibilityEvent) {
        val cls = event.className?.toString().orEmpty()
        val text = buildString {
            for (i in 0 until event.text.size.coerceAtMost(8)) append(event.text[i].toString()).append(' ')
            append(event.contentDescription?.toString().orEmpty())
        }
        if (!WeChatCallRules.looksCallPage(cls, text)) return
        val now = System.currentTimeMillis()
        if (now - lastWindowAt < 30_000L) return
        lastWindowAt = now
        val prefs = WeChatCallPrefs.forContext(context)
        WeChatCallLog.append(
            context, "wechat-window.log",
            "cls=" + cls.substringAfterLast('.') + " auto=" + prefs.autoAnswer + " text=" + text.take(80),
        )
        // 能出现微信通话页(VideoActivity)就一定是来电
        if (prefs.autoAnswer) WeChatAutoRunner.start(context, "微信来电", "窗口检测")
        WeChatCallDetector.promptFromWindow(context)
    }
}
