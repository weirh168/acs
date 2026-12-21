package com.wangzan101.mika.wechat

import android.accessibilityservice.AccessibilityService
import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.os.Bundle
import android.view.accessibility.AccessibilityNodeInfo
import com.wangzan101.mika.cap.phone.a11y.ScreenAccessibility
import android.view.KeyEvent

/** 把已经生成好的回复写进微信当前私聊并点发送；失败只记日志，不盲点。 */
object WeChatReplySender {
  private const val PKG = "com.tencent.mm"
  private val SEND = setOf("发送", "Send")

  fun send(context: Context, reply: String): Boolean {
    val svc = ScreenAccessibility.instance.value ?: return false
    val roots = wechatRoots(svc)
    val editable = roots.firstNotNullOfOrNull { find(it) { n -> n.isEditable || n.className?.toString()?.contains("EditText") == true } }
    if (editable != null && setText(context, editable, reply)) {
      val button = roots.firstNotNullOfOrNull { find(it) { n ->
        (isSendLabel(n.text?.toString()) || isSendLabel(n.contentDescription?.toString())) && n.isClickable
      } } ?: roots.firstNotNullOfOrNull { find(it) { n ->
        isSendLabel(n.text?.toString()) || isSendLabel(n.contentDescription?.toString())
      } }
      if (button != null) {
        val ok = runCatching { button.performAction(AccessibilityNodeInfo.ACTION_CLICK) }.getOrDefault(false)
        WeChatCallLog.append(context, "wechat-reply.log", "accessibility send click=$ok reply=${reply.take(40)}")
        return ok
      }
    }
    return shellSend(context, reply)
  }

  /**
   * 微信聊天页不暴露节点时的兜底：像人一样点输入框、粘贴剪贴板内容、按回车发送。
   * 用内置 shell 助手执行 input，不依赖应用自身是否有输入焦点。
   */
  private fun shellSend(context: Context, reply: String): Boolean {
    val app = context.applicationContext as? com.wangzan101.mika.MikaApp ?: return false
    val shell = app.phone.hub.shell.value ?: run {
      WeChatCallLog.append(context, "wechat-reply.log", "shell unavailable for reply send")
      return false
    }
    runCatching {
      val clipboard = context.getSystemService(ClipboardManager::class.java)
      clipboard?.setPrimaryClip(ClipData.newPlainText("ACS reply", reply))
    }.onFailure {
      WeChatCallLog.append(context, "wechat-reply.log", "clipboard failed ${it.javaClass.simpleName}")
      return false
    }
    val metrics = context.resources.displayMetrics
    val inputX = metrics.widthPixels / 2
    val inputY = (metrics.heightPixels * 0.91f).toInt()
    val sendX = (metrics.widthPixels * 0.91f).toInt()
    // 收起键盘后，「发送」在输入栏右侧、屏幕底部约 91% 处。
    val sendY = (metrics.heightPixels * 0.91f).toInt()
    fun input(command: String): Int = runCatching {
      shell.runCommand(command).getInt("exitCode", -1)
    }.getOrDefault(-1)
    val wake = input("input keyevent 224")
    Thread.sleep(250)
    // 有的通知只会打开微信会话列表；点最上面一条会话（刚来消息的联系人）。
    val openRow = input("input tap 300 430")
    Thread.sleep(400)
    val tap = input("input tap $inputX $inputY")
    Thread.sleep(350)
    val paste = input("input keyevent ${KeyEvent.KEYCODE_PASTE}")
    Thread.sleep(500)
    val hideKeyboard = input("input keyevent ${KeyEvent.KEYCODE_BACK}")
    Thread.sleep(350)
    val send = input("input tap $sendX $sendY")
    val ok = tap == 0 && paste == 0 && send == 0
    WeChatCallLog.append(
      context, "wechat-reply.log",
      "shell send ok=$ok wake=$wake row=$openRow tap=$tap paste=$paste back=$hideKeyboard send=$send reply=${reply.take(40)}",
    )
    return ok
  }

  private fun setText(context: Context, node: AccessibilityNodeInfo, text: String): Boolean {
    val set = runCatching {
      node.performAction(
        AccessibilityNodeInfo.ACTION_SET_TEXT,
        Bundle().apply {
          putCharSequence(AccessibilityNodeInfo.ACTION_ARGUMENT_SET_TEXT_CHARSEQUENCE, text)
        },
      )
    }.getOrDefault(false)
    if (set) return true
    return runCatching {
      val clipboard = context.getSystemService(ClipboardManager::class.java) ?: return false
      clipboard.setPrimaryClip(ClipData.newPlainText("ACS reply", text))
      node.performAction(AccessibilityNodeInfo.ACTION_FOCUS)
      node.performAction(AccessibilityNodeInfo.ACTION_PASTE)
    }.getOrDefault(false)
  }

  private fun isSendLabel(text: String?): Boolean = text != null && text in SEND

  private fun wechatRoots(svc: AccessibilityService): List<AccessibilityNodeInfo> {
    val out = ArrayList<AccessibilityNodeInfo>()
    for (w in svc.windows) {
      val r = runCatching { w.root }.getOrNull() ?: continue
      if (r.packageName?.toString() == PKG) out.add(r)
    }
    if (out.isEmpty()) {
      runCatching { svc.rootInActiveWindow }.getOrNull()
        ?.takeIf { it.packageName?.toString() == PKG }?.let { out.add(it) }
    }
    return out
  }

  private fun find(root: AccessibilityNodeInfo, predicate: (AccessibilityNodeInfo) -> Boolean): AccessibilityNodeInfo? {
    if (predicate(root)) return root
    for (i in 0 until root.childCount) {
      val child = runCatching { root.getChild(i) }.getOrNull() ?: continue
      find(child, predicate)?.let { return it }
    }
    return null
  }
}
