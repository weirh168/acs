package com.wangzan101.mika.wechat

import android.accessibilityservice.AccessibilityService
import android.media.AudioManager
import android.view.accessibility.AccessibilityNodeInfo
import com.wangzan101.mika.cap.phone.a11y.ScreenAccessibility

/** 微信接听:无障碍找「接听」节点并点击,2.5 秒内确认接通。 */
object WeChatAnswerer {
    data class Result(val ok: Boolean, val code: String, val detail: String = "")

    private val ANSWER = listOf("接听", "接听电话", "接听语音", "接听语音通话", "Answer")
    private val LIVE = listOf("挂断", "静音", "免提", "扬声器", "Hang up")

    fun answer(context: android.content.Context): Result {
        val svc = ScreenAccessibility.instance.value
            ?: return Result(false, "WX_A11Y_TREE_EMPTY", "无障碍服务未连接")
        val root = runCatching { svc.rootInActiveWindow }.getOrNull()
        if (root == null) {
            dumpWindows(svc, context)
            return Result(false, "WX_A11Y_TREE_EMPTY", "拿不到前台窗口")
        }
        val node = find(root, ANSWER) ?: run {
            dumpWindows(svc, context)
            // 没有节点:先试坐标手势,再判定
            if (gestureAnswer(svc, context) && waitLive(context, svc)) return Result(true, "")
            return Result(false, "WX_NODE_NOT_FOUND", "没有「接听」节点,手势兜底也失败")
        }
        val clickable = clickableAncestor(node) ?: return Result(false, "WX_NODE_NOT_CLICKABLE", "接听不可点且无父节点")
        val clicked = runCatching { clickable.performAction(AccessibilityNodeInfo.ACTION_CLICK) }.getOrDefault(false)
        if (!clicked) {
            if (gestureAnswer(svc, context) && waitLive(context, svc)) return Result(true, "")
            return Result(false, "WX_NODE_NOT_CLICKABLE", "performAction 失败")
        }
        val ok = waitLive(context, svc)
        return if (ok) Result(true, "") else Result(false, "WX_ANSWER_UNCONFIRMED", "点击后没进入通话态")
    }

    private fun waitLive(context: android.content.Context, svc: AccessibilityService): Boolean {
        val am = context.getSystemService(AudioManager::class.java)
        repeat(18) {
            Thread.sleep(150)
            if (am?.mode == AudioManager.MODE_IN_COMMUNICATION || am?.mode == AudioManager.MODE_IN_CALL) return true
            val root = runCatching { svc.rootInActiveWindow }.getOrNull() ?: return@repeat
            if (find(root, LIVE) != null) return true
        }
        return false
    }

    private fun find(root: AccessibilityNodeInfo, words: List<String>): AccessibilityNodeInfo? {
        val queue = ArrayDeque<AccessibilityNodeInfo>()
        queue.add(root)
        var guard = 0
        while (queue.isNotEmpty() && guard < 3000) {
            guard++
            val n = queue.removeFirst()
            val text = (n.text?.toString().orEmpty()) + " " + (n.contentDescription?.toString().orEmpty())
            if (words.any { text.contains(it) }) return n
            for (i in 0 until n.childCount) n.getChild(i)?.let { queue.add(it) }
        }
        return null
    }

    /** 节点点不到时用坐标手势兜底:默认左下角接听键(0.25, 0.82),可按机型改。 */
    private fun gestureAnswer(svc: AccessibilityService, context: android.content.Context): Boolean {
        val dm = context.resources.displayMetrics
        val x = dm.widthPixels * 0.25f
        val y = dm.heightPixels * 0.82f
        val path = android.graphics.Path().apply { moveTo(x, y) }
        val gesture = android.accessibilityservice.GestureDescription.Builder()
            .addStroke(android.accessibilityservice.GestureDescription.StrokeDescription(path, 0L, 80L))
            .build()
        return runCatching { svc.dispatchGesture(gesture, null, null) }.getOrDefault(false)
    }

    /** 失败时把无障碍能看到的所有窗口树落盘,便于按真实节点改规则。 */
    private fun dumpWindows(svc: AccessibilityService, context: android.content.Context) {
        runCatching {
            val sb = StringBuilder()
            for (w in svc.windows) {
                val r = w.root ?: continue
                val pkg = r.packageName?.toString().orEmpty()
                if (!pkg.contains("tencent") && !pkg.contains("hihonor") && !pkg.contains("systemui")) continue
                sb.append("WINDOW pkg=").append(pkg).append(" type=").append(w.type).append(" title=").append(w.title).append('\n')
                fun walk(n: AccessibilityNodeInfo, d: Int) {
                    if (sb.length > 80_000 || d > 20) return
                    val b = android.graphics.Rect(); n.getBoundsInScreen(b)
                    sb.append("  ".repeat(d)).append(n.className?.toString()?.substringAfterLast('.')).append(" b=").append(b.left).append(',').append(b.top).append(',').append(b.right).append(',').append(b.bottom)
                    if (n.isClickable) sb.append(" click=1")
                    n.text?.toString()?.takeIf { it.isNotEmpty() }?.let { sb.append(" text=").append(it.take(40)) }
                    n.contentDescription?.toString()?.takeIf { it.isNotEmpty() }?.let { sb.append(" desc=").append(it.take(40)) }
                    sb.append('\n')
                    for (i in 0 until n.childCount) n.getChild(i)?.let { walk(it, d + 1) }
                }
                walk(r, 0)
            }
            val dir = context.getExternalFilesDir(null) ?: context.filesDir
            java.io.File(dir, "wechat-ui.log").appendText("=== answer-dump " + System.currentTimeMillis() + " ===\n" + sb + "\n")
        }
    }

    private fun clickableAncestor(start: AccessibilityNodeInfo): AccessibilityNodeInfo? {
        var n: AccessibilityNodeInfo? = start
        var depth = 0
        while (n != null && depth < 6) {
            if (n.isClickable) return n
            n = n.parent
            depth++
        }
        return null
    }
}
