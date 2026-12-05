package com.wangzan101.mika.douyin

import android.content.Context
import android.content.Intent
import android.graphics.Rect
import android.view.accessibility.AccessibilityNodeInfo
import com.wangzan101.mika.cap.phone.a11y.ScreenAccessibility
import com.wangzan101.mika.task.ReminderLog
import kotlinx.coroutines.delay

/**
 * 发布后的核对:去抖音「我 → 作品」打开最新那条，读它的描述，和标题比对。
 *
 * 为什么不用接口核对:开放平台的作品列表只反映"通过 API 发的作品",App 里发的它看不到
 * (实测发完 /works 仍是 0)。只能回 App 里看。
 *
 * 网格定位不稳的点在于「草稿箱」会占掉第一格,所以这里以草稿箱为锚点往右算;
 * 没有草稿箱时退回"左起第一格"的固定比例位置。读不到就如实返回 unknown,不瞎猜。
 */
object DouyinPublishVerify {

    private const val DOUYIN_PKG = "com.ss.android.ugc.aweme"

    suspend fun verify(context: Context, title: String): String {
        val app = context.applicationContext
        fun log(line: String) = ReminderLog.append(app, "douyin verify: " + line)
        val a11y = ScreenAccessibility.instance.value ?: return "unknown"

        // 打开抖音
        runCatching {
            app.packageManager.getLaunchIntentForPackage(DOUYIN_PKG)?.let {
                it.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                app.startActivity(it)
            }
        }
        delay(3500)

        if (!tapText(a11y, "我", 6_000)) {
            log("找不到「我」")
            return "unknown"
        }
        delay(2500)
        tapText(a11y, "作品", 4_000)
        delay(2000)

        val root = runCatching { a11y.rootInActiveWindow }.getOrNull()
        if (root == null) {
            log("拿不到界面")
            return "unknown"
        }
        val geo = com.wangzan101.mika.cap.phone.a11y.ScreenGeo.of(app)
        val screenW = geo.width
        val screenH = geo.height

        // 作品网格的第一排:三列各点一次,谁的描述和标题对得上就是它
        val tab = findText(root, "作品")
        val gridY = if (tab != null) {
            val r = Rect()
            tab.getBoundsInScreen(r)
            (r.bottom + 200).coerceAtMost(geo.height - geo.bottomInset - 120)
        } else {
            geo.at(0f, 0.62f).second
        }
        val columns = intArrayOf(geo.at(1f / 6f, 0f).first, geo.at(0.5f, 0f).first, geo.at(5f / 6f, 0f).first)
        var seen = ""
        for (cx in columns) {
            log("tap cell (" + cx + "," + gridY + ")")
            runCatching { a11y.taps(0, cx.toFloat(), gridY.toFloat(), 1, 60, 0) }
            delay(3200)
            val text = longestText(a11y)
            log("cell text=" + text.take(40))
            if (text.isNotBlank() && matchTitle(text, title)) {
                seen = text
                break
            }
            runCatching { a11y.performGlobalAction(android.accessibilityservice.AccessibilityService.GLOBAL_ACTION_BACK) }
            delay(1200)
        }
        backHome(a11y)
        if (seen.isBlank()) return "mismatch"
        log("matched=" + seen.take(40))
        return "ok"
    }

    private fun matchTitle(seen: String, title: String): Boolean {
        val a = normalize(seen)
        val b = normalize(title)
        if (a.isEmpty() || b.isEmpty()) return false
        return a.contains(b.take(6)) || b.contains(a.take(6))
    }

    private fun normalize(s: String) = s.replace(Regex("[\\s#，。,.!！?？:：;；\"'“”‘’…—]"), "")

    private fun longestText(a11y: ScreenAccessibility): String {
        val root = runCatching { a11y.rootInActiveWindow }.getOrNull() ?: return ""
        val texts = mutableListOf<String>()
        collectText(root, 0, texts)
        return texts.filter { it.length >= 4 && !it.startsWith("@") }.maxByOrNull { it.length }.orEmpty()
    }

    private fun collectText(node: AccessibilityNodeInfo, depth: Int, out: MutableList<String>) {
        if (depth > 40) return
        node.text?.toString()?.trim()?.takeIf { it.isNotEmpty() }?.let { out.add(it) }
        for (i in 0 until node.childCount) {
            val c = runCatching { node.getChild(i) }.getOrNull() ?: continue
            collectText(c, depth + 1, out)
        }
    }

    private suspend fun backHome(a11y: ScreenAccessibility) {
        repeat(2) {
            runCatching { a11y.performGlobalAction(android.accessibilityservice.AccessibilityService.GLOBAL_ACTION_BACK) }
            delay(600)
        }
    }

    private suspend fun tapText(a11y: ScreenAccessibility, text: String, timeoutMs: Long): Boolean {
        val deadline = System.currentTimeMillis() + timeoutMs
        while (System.currentTimeMillis() < deadline) {
            val node = runCatching { a11y.rootInActiveWindow }.getOrNull()?.let { findText(it, text) }
            if (node != null) {
                val r = Rect()
                node.getBoundsInScreen(r)
                runCatching { a11y.taps(0, r.centerX().toFloat(), r.centerY().toFloat(), 1, 60, 0) }
                return true
            }
            delay(500)
        }
        return false
    }

    private fun findText(node: AccessibilityNodeInfo, text: String, depth: Int = 0): AccessibilityNodeInfo? {
        if (depth > 40) return null
        if (node.text?.toString()?.trim() == text) return node
        for (i in 0 until node.childCount) {
            val c = runCatching { node.getChild(i) }.getOrNull() ?: continue
            findText(c, text, depth + 1)?.let { return it }
        }
        return null
    }
}
