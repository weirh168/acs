package com.wangzan101.mika.wechat

import android.app.Notification
import android.content.Context
import android.view.accessibility.AccessibilityEvent
import kotlinx.coroutines.runBlocking
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.atomic.AtomicBoolean

/**
 * 微信私聊自动回复入口。
 *
 * 只处理提示音里的普通私聊通知；打开好友聊天后由 [WeChatReplySender] 用无障碍输入并发送。
 * 群聊/[N条]/视频来电不会进入这里；呼叫仍走 [WeChatCallWatcher]。
 */
object WeChatReplyWatcher {
  private const val PKG = "com.tencent.mm"
  private const val COOLDOWN_MS = 12_000L
  private val running = AtomicBoolean(false)
  private val lastByContact = ConcurrentHashMap<String, Long>()

  fun onEvent(context: Context, event: AccessibilityEvent) {
    val app = context.applicationContext
    if (!WeChatReplyPrefs.enabled(app)) return
    if (event.packageName?.toString() != PKG) return
    if (event.eventType != AccessibilityEvent.TYPE_NOTIFICATION_STATE_CHANGED) return
    val n = event.parcelableData as? Notification ?: return
    val title = n.extras?.getCharSequence(Notification.EXTRA_TITLE)?.toString().orEmpty()
    val text = n.extras?.getCharSequence(Notification.EXTRA_TEXT)?.toString().orEmpty()
    if (!WeChatReplyRules.shouldReply(
        title,
        text,
        n.category == Notification.CATEGORY_CALL,
        n.fullScreenIntent != null,
        WeChatReplyPrefs.whitelist(app),
      )
    ) return

    val now = System.currentTimeMillis()
    val key = title.trim()
    if (now - (lastByContact[key] ?: 0L) < COOLDOWN_MS) return
    if (!running.compareAndSet(false, true)) return
    lastByContact[key] = now
    val intent = n.contentIntent
    WeChatCallLog.append(app, "wechat-reply.log", "candidate contact=$key text=${text.take(80)}")
    Thread({
      try {
        if (intent == null) {
          WeChatCallLog.append(app, "wechat-reply.log", "no content intent")
          return@Thread
        }
        val reply = runBlocking { WeChatReplyWriter.write(app, key, text) }
        if (reply.isNullOrBlank()) {
          WeChatCallLog.append(app, "wechat-reply.log", "no reply generated")
          return@Thread
        }
        val opened = runCatching { intent.send(); true }.getOrDefault(false)
        if (!opened) {
          WeChatCallLog.append(app, "wechat-reply.log", "open chat failed")
          return@Thread
        }
        Thread.sleep(1_200)
        val sent = WeChatReplySender.send(app, reply)
        WeChatCallLog.append(app, "wechat-reply.log", "sent=$sent contact=$key reply=${reply.take(60)}")
      } catch (t: Throwable) {
        WeChatCallLog.append(app, "wechat-reply.log", "error ${t.javaClass.simpleName}:${t.message}")
      } finally {
        running.set(false)
      }
    }, "wechat-private-reply").start()
  }
}
