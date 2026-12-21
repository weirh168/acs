package com.wangzan101.mika.wechat

import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.media.AudioManager
import android.view.accessibility.AccessibilityNodeInfo
import com.wangzan101.mika.cap.phone.a11y.ScreenAccessibility

/**
 * 视频来电的替代处理:不代接,而是**挂断**并按约定回一句文字。
 *
 * 为什么视频不代接:视频通话里微信走全屏视频 + 强回声消除,手机扬声器放出的 AI 声音会被
 * 从上行里扣掉,对方基本听不到;语音通话走听筒、AEC 弱得多,所以语音代接仍保留。
 *
 * 挂断用无障碍点「拒绝」(响铃页实测暴露 `拒绝 / 接听`);回复文字优先在微信里直接发,
 * 微信不给节点时退化为「写进剪贴板 + 通知提醒」,保证这句「在忙,请留言」一定拿得到。
 */
object WeChatVideoDecline {
    private const val PKG = "com.tencent.mm"
    private const val LOG = "wechat-call.log"

    /** 响铃页上的拒接说法;顺带兼容「挂断」(某些版本在通话中才显示)。 */
    private val DECLINE = listOf("拒绝", "拒接", "挂断", "Cancel", "Decline")

    data class Result(val declined: Boolean, val replied: String, val detail: String = "")

    fun handle(context: Context, replyText: String, caller: String? = null): Result {
        val declined = decline(context)
        val replied = if (declined) reply(context, replyText, caller) else "skipped"
        WeChatCallLog.append(context, LOG, "video declined=$declined reply=$replied")
        return Result(declined, replied)
    }

    /** 点「拒绝」把视频来电挂掉,并等通话态退出去确认真的挂断了。 */
    fun decline(context: Context): Boolean {
        val svc = ScreenAccessibility.instance.value ?: return false
        val node = waitNode(svc, DECLINE, 3_000) ?: run {
            WeChatCallLog.append(context, LOG, "decline: no reject node")
            return false
        }
        val target = clickable(node) ?: node
        val clicked = runCatching { target.performAction(AccessibilityNodeInfo.ACTION_CLICK) }.getOrDefault(false)
        WeChatCallLog.append(context, LOG, "decline click=$clicked text=" + (node.text ?: node.contentDescription))
        if (!clicked) return false
        val am = context.getSystemService(AudioManager::class.java)
        val end = System.currentTimeMillis() + 3_000
        while (System.currentTimeMillis() < end) {
            val mode = am?.mode ?: AudioManager.MODE_NORMAL
            if (mode == AudioManager.MODE_NORMAL) return true
            Thread.sleep(150)
        }
        return true
    }

    /**
     * 回一句文字。微信主界面大多不给无障碍节点,所以:
     * 1) 能读到输入框就直接填并发送;
     * 2) 读不到就把它放进剪贴板并发一条通知,保证用户一键就能粘过去。
     */
    fun reply(context: Context, text: String, caller: String? = null): String {
        val svc = ScreenAccessibility.instance.value
            ?: return fallback(context, text, "no a11y", caller)
        val roots = wechatRoots(svc)
        val field = roots.firstNotNullOfOrNull { root -> findEditable(root) }
            ?: return fallback(context, text, "no input field", caller)
        val set = runCatching {
            val args = android.os.Bundle().apply {
                putCharSequence(AccessibilityNodeInfo.ACTION_ARGUMENT_SET_TEXT_CHARSEQUENCE, text)
            }
            field.performAction(AccessibilityNodeInfo.ACTION_SET_TEXT, args)
        }.getOrDefault(false)
        if (!set) return fallback(context, text, "set text failed", caller)
        val send = roots.firstNotNullOfOrNull { root -> findText(root, listOf("发送", "Send")) }
        val sent = send?.let { runCatching { (clickable(it) ?: it).performAction(AccessibilityNodeInfo.ACTION_CLICK) }.getOrDefault(false) } ?: false
        return if (sent) "sent" else fallback(context, text, "send button missing", caller)
    }

    /** 兜底:写进剪贴板,并发通知提醒手动发。 */
    private fun fallback(context: Context, text: String, why: String, caller: String?): String {
        runCatching {
            val cm = context.getSystemService(ClipboardManager::class.java)
            cm?.setPrimaryClip(ClipData.newPlainText("reply", text))
        }
        WeChatCallLog.append(context, LOG, "reply fallback=$why clipboard=$text")
        WeChatCallLog.append(context, LOG, "reply: 已复制到剪贴板，请手动粘贴给对方")
        // 微信界面读不到任何节点(整棵树 1 个节点 0 段文本),让 AI 用视觉去发也试过:
        // 它把消息打进了搜索框(2026-12-02 20:01),所以不再自动发,改成「复制好 + 通知提醒」。
        runCatching { WeChatCallNotifier.prompt(context, "视频来电已挂断", text + "（已复制，可直接粘贴）") }
        return "clipboard"
    }

    private fun waitNode(svc: android.accessibilityservice.AccessibilityService, texts: List<String>, timeoutMs: Long): AccessibilityNodeInfo? {
        val end = System.currentTimeMillis() + timeoutMs
        while (System.currentTimeMillis() < end) {
            for (root in wechatRoots(svc)) {
                findText(root, texts)?.let { return it }
            }
            Thread.sleep(120)
        }
        return null
    }

    private fun wechatRoots(svc: android.accessibilityservice.AccessibilityService): List<AccessibilityNodeInfo> {
        val out = ArrayList<AccessibilityNodeInfo>()
        for (w in svc.windows) {
            val r = runCatching { w.root }.getOrNull() ?: continue
            if (r.packageName?.toString() != PKG) continue
            out.add(r)
        }
        if (out.isEmpty()) {
            runCatching { svc.rootInActiveWindow }.getOrNull()
                ?.takeIf { it.packageName?.toString() == PKG }?.let { out.add(it) }
        }
        return out
    }

    private fun findText(n: AccessibilityNodeInfo, texts: List<String>): AccessibilityNodeInfo? {
        val label = n.text?.toString()?.trim().orEmpty().ifEmpty { n.contentDescription?.toString()?.trim().orEmpty() }
        if (label.isNotEmpty() && texts.any { label == it || label.contains(it) }) return n
        for (i in 0 until n.childCount) {
            val child = runCatching { n.getChild(i) }.getOrNull() ?: continue
            findText(child, texts)?.let { return it }
        }
        return null
    }

    private fun findEditable(n: AccessibilityNodeInfo): AccessibilityNodeInfo? {
        if (n.isEditable) return n
        for (i in 0 until n.childCount) {
            val child = runCatching { n.getChild(i) }.getOrNull() ?: continue
            findEditable(child)?.let { return it }
        }
        return null
    }

    private fun clickable(start: AccessibilityNodeInfo): AccessibilityNodeInfo? {
        var n: AccessibilityNodeInfo? = start
        var depth = 0
        while (n != null && depth < 5) {
            if (n.isClickable) return n
            n = n.parent
            depth++
        }
        return null
    }
}
