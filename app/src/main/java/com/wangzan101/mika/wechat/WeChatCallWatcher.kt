package com.wangzan101.mika.wechat

import android.content.Context
import android.view.accessibility.AccessibilityEvent

/** 无障碍侧兜底:微信不来电通知(或通知被折叠)时,通话页一出现就提示「让 AI 接」。 */
object WeChatCallWatcher {
    private const val PKG = "com.tencent.mm"

    // 通知和窗口各用各的冷却:一条被判成「不是来电」的通知不能把窗口兜底也堵 30 秒
    @Volatile private var lastNotifAt = 0L
    @Volatile private var lastWindowAt = 0L
    @Volatile private var lastLogged = 0L
    @Volatile private var lastKey = ""

    fun onEvent(context: Context, event: AccessibilityEvent) {
        if (event.packageName?.toString() != PKG) return
        val type = event.eventType
        if (type == AccessibilityEvent.TYPE_NOTIFICATION_STATE_CHANGED) {
            val n = event.parcelableData as? android.app.Notification ?: return
            val title = n.extras?.getCharSequence(android.app.Notification.EXTRA_TITLE)?.toString().orEmpty()
            val text = n.extras?.getCharSequence(android.app.Notification.EXTRA_TEXT)?.toString().orEmpty()
            // 消息汇总「[2条]老婆: [语音通话]」不算来电:category=msg,正文以 [N条] 开头
            val msgSummary = n.category == android.app.Notification.CATEGORY_MESSAGE ||
                Regex("^\\[\\d+条\\]").containsMatchIn(text.trim())
            // 实测微信来电通知的正文是「语音通话中 / 视频通话中」,不是「语音通话」
            val callText = !msgSummary && Regex("(语音通话|视频通话)").containsMatchIn(text)
            val looksCall = n.category == android.app.Notification.CATEGORY_CALL || callText ||
                title.contains("通话") || text.contains("通话")
            if (!looksCall) return
            WeChatLaunch.remember(n.fullScreenIntent ?: n.contentIntent)
            val nowN = System.currentTimeMillis()
            if (nowN - lastNotifAt < 30_000L) return
            lastNotifAt = nowN
            runCatching {
                val dir = context.getExternalFilesDir(null) ?: context.filesDir
                java.io.File(dir, "wechat-detect.log").appendText(nowN.toString() + " notif title=" + title + " text=" + text + " cat=" + n.category + "\n")
            }
            dumpTree(context, context)
            runCatching { WeChatCallNotifier.prompt(context.applicationContext, title.ifBlank { "微信来电" }, text) }
            log(context, "auto? cat=" + n.category + " callText=" + callText + " text=" + text.take(40))
            if (n.category == android.app.Notification.CATEGORY_CALL || callText) {
                WeChatAutoRunner.start(context, title, text)
            } else {
                log(context, "auto skipped: not call-like")
            }
            return
        }
        if (type != AccessibilityEvent.TYPE_WINDOW_STATE_CHANGED && type != AccessibilityEvent.TYPE_WINDOW_CONTENT_CHANGED) return
        val cls = event.className?.toString().orEmpty()
        val text = buildString {
            for (i in 0 until event.text.size.coerceAtMost(8)) append(event.text[i].toString()).append(' ')
            append(event.contentDescription?.toString().orEmpty())
        }
        // 先记下所有微信窗口事件(带类名),方便对照真实通话页
        runCatching {
            val cls0 = cls.substringAfterLast('.')
            val key = cls0 + "|" + text.take(40)
            val now0 = System.currentTimeMillis()
            if (now0 - lastLogged > 3_000L || lastKey != key) {
                lastLogged = now0
                lastKey = key
                val dir = context.getExternalFilesDir(null) ?: context.filesDir
                java.io.File(dir, "wechat-window.log").appendText(now0.toString() + " cls=" + cls0 + " text=" + text.take(120) + "\n")
            }
        }
        val looksCall = text.contains("接听") || text.contains("挂断") ||
            Regex("(?i)voip|videoactivity|videocall|^call", RegexOption.IGNORE_CASE).containsMatchIn(cls)
        if (!looksCall) return
        val now = System.currentTimeMillis()
        if (now - lastWindowAt < 30_000L) return
        lastWindowAt = now
        dumpTree(context, context)
        // 能出现微信通话页(VideoActivity)就一定是来电,直接自动代接
        WeChatAutoRunner.start(context, "微信来电", "窗口检测")
        WeChatCallDetector.promptFromWindow(context)
    }

    private fun dumpTree(context: Context, ctx2: Context) {
        runCatching {
            val svc = com.wangzan101.mika.cap.phone.a11y.ScreenAccessibility.instance.value ?: return
            val wx = runCatching { svc.windows.firstOrNull { it.root?.packageName?.toString() == "com.tencent.mm" }?.root }.getOrNull()
            val root = wx ?: svc.rootInActiveWindow ?: return
            val sb = StringBuilder()
            fun walk(n: android.view.accessibility.AccessibilityNodeInfo, d: Int) {
                if (sb.length > 60_000 || d > 25) return
                val r = android.graphics.Rect(); n.getBoundsInScreen(r)
                sb.append("  ".repeat(d)).append(n.className?.toString()?.substringAfterLast('.')).append(" b=").append(r.left).append(',').append(r.top).append(',').append(r.right).append(',').append(r.bottom)
                if (n.isClickable) sb.append(" click=1")
                val t = n.text?.toString().orEmpty(); val c = n.contentDescription?.toString().orEmpty()
                if (t.isNotEmpty()) sb.append(" text=").append(t.take(40))
                if (c.isNotEmpty()) sb.append(" desc=").append(c.take(40))
                sb.append('\n')
                for (i in 0 until n.childCount) n.getChild(i)?.let { walk(it, d + 1) }
            }
            walk(root, 0)
            val dir = context.getExternalFilesDir(null) ?: context.filesDir
            java.io.File(dir, "wechat-ui.log").appendText("=== " + System.currentTimeMillis() + " ===\n" + sb + "\n")
        }
    }

    private fun log(context: Context, line: String) {
        runCatching {
            val dir = context.getExternalFilesDir(null) ?: context.filesDir
            java.io.File(dir, "wechat-detect.log").appendText(System.currentTimeMillis().toString() + " " + line + "\n")
        }
    }
}
