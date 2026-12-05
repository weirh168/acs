package com.wangzan101.mika.douyin

import android.content.Context
import android.content.Intent
import android.graphics.Rect
import android.net.Uri
import android.view.accessibility.AccessibilityNodeInfo
import com.wangzan101.mika.cap.phone.a11y.ScreenAccessibility
import com.wangzan101.mika.cap.phone.a11y.ScreenGeo
import com.wangzan101.mika.task.ReminderLog
import kotlinx.coroutines.delay
import kotlinx.coroutines.withTimeoutOrNull

/**
 * 小红书(little red book)自动化底座。
 *
 * 为什么比抖音好做:小红书把几乎一切都暴露在无障碍树里 ——
 * 笔记详情的评论(用户名/正文/时间分开)、`点赞 5`→`已点赞6`、`关注` 按钮、`小红书号：xxx`、
 * 主页笔记卡片的 content-desc(`笔记,<标题>,来自<作者>,<N>赞`)、搜索结果的用户行(名字/粉丝/号/关注)。
 * 所以这里**不用 OCR、不用像素判断、不用坐标换算**,只按节点文字和 desc 操作。
 *
 * 一个已知坑:无障碍根节点会滞后(在抖音也遇到过),所以读之前先确认当前包名,
 * 并且每次读取都重新取 root,不缓存。
 */
object Xhs {

    const val PKG = "com.xingin.xhs"

    fun log(context: Context, s: String) = ReminderLog.append(context.applicationContext, "xhs: " + s)

    fun root(): AccessibilityNodeInfo? = ScreenAccessibility.instance.value?.let {
        runCatching { it.rootInActiveWindow }.getOrNull()
    }

    fun a11y(): ScreenAccessibility? = ScreenAccessibility.instance.value

    fun currentPkg(): String? =
        runCatching { root()?.packageName?.toString() }.getOrNull()

    /** 把小红书拉到前台(没在跑就启动)。 */
    suspend fun ensureForeground(context: Context, timeoutMs: Long = 12_000): Boolean {
        val app = context.applicationContext
        if (currentPkg() == PKG) return true
        runCatching {
            val i = app.packageManager.getLaunchIntentForPackage(PKG)
            if (i != null) {
                i.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_RESET_TASK_IF_NEEDED)
                app.startActivity(i)
            }
        }
        val deadline = System.currentTimeMillis() + timeoutMs
        while (System.currentTimeMillis() < deadline) {
            if (currentPkg() == PKG) {
                delay(1200)
                return true
            }
            delay(500)
        }
        return currentPkg() == PKG
    }

    // ---------- 节点工具 ----------

    fun texts(n: AccessibilityNodeInfo?): String = n?.text?.toString()?.trim().orEmpty()
    fun desc(n: AccessibilityNodeInfo?): String = n?.contentDescription?.toString()?.trim().orEmpty()

    /** 深度优先收集满足条件的节点。 */
    fun collect(
        root: AccessibilityNodeInfo?,
        max: Int = 400,
        pred: (AccessibilityNodeInfo) -> Boolean,
    ): List<AccessibilityNodeInfo> {
        val out = mutableListOf<AccessibilityNodeInfo>()
        fun walk(n: AccessibilityNodeInfo?, d: Int) {
            if (n == null || d > 40 || out.size >= max) return
            if (runCatching { pred(n) }.getOrDefault(false)) out.add(n)
            for (i in 0 until runCatching { n.childCount }.getOrDefault(0)) {
                walk(runCatching { n.getChild(i) }.getOrNull(), d + 1)
            }
        }
        walk(root, 0)
        return out
    }

    fun findByText(root: AccessibilityNodeInfo?, t: String, exact: Boolean = true): AccessibilityNodeInfo? =
        collect(root) { n ->
            val s = texts(n)
            if (exact) s == t else s.contains(t)
        }.firstOrNull()

    fun findByDesc(root: AccessibilityNodeInfo?, t: String, exact: Boolean = false): AccessibilityNodeInfo? =
        collect(root) { n ->
            val s = desc(n)
            if (exact) s == t else s.contains(t)
        }.firstOrNull()

    /**
     * 点击坐标 —— **不要用 a11y.taps()**。
     * 实测小红书:`taps()` 的回调经常不回来,协程就永远停在那一行(抖音只是偶发)。
     * 改成 `gesture()` 画一个"原地一点"的路径,它有超时保护、实际可用。
     */
    suspend fun tap(a11y: ScreenAccessibility, x: Int, y: Int): Boolean {
        val p = android.graphics.Path().apply {
            moveTo(x.toFloat(), y.toFloat())
            lineTo(x.toFloat(), y.toFloat())
        }
        val ok = withTimeoutOrNull(3_000) { a11y.gesture(0, p, 60) }
        delay(400)
        return ok == true
    }

    fun hasText(root: AccessibilityNodeInfo?, t: String): Boolean =
        collect(root, 600) { n -> texts(n).contains(t) || desc(n).contains(t) }.isNotEmpty()

    /** 点一个节点:优先 ACTION_CLICK,不行就往上找可点的祖先,再不行按坐标点。 */
    suspend fun click(a11y: ScreenAccessibility, node: AccessibilityNodeInfo?): Boolean {
        if (node == null) return false
        var n: AccessibilityNodeInfo? = node
        repeat(5) {
            val cur = n ?: return@repeat
            if (runCatching { cur.isClickable }.getOrDefault(false)) {
                val ok = runCatching {
                    cur.performAction(AccessibilityNodeInfo.ACTION_CLICK)
                }.getOrDefault(false)
                if (ok) {
                    delay(600)
                    return true
                }
            }
            n = runCatching { cur.parent }.getOrNull()
        }
        // 兜底:坐标
        val r = Rect()
        runCatching { node.getBoundsInScreen(r) }
        if (r.width() > 0 && r.height() > 0) {
            return tap(a11y, r.centerX(), r.centerY())
        }
        return false
    }

    suspend fun swipeUp(a11y: ScreenAccessibility, geo: ScreenGeo.Geo) {
        val cx = geo.at(0.5f, 0f).first.toFloat()
        val fromY = geo.at(0f, 0.72f).second.toFloat()
        val toY = geo.at(0f, 0.32f).second.toFloat()
        val path = android.graphics.Path().apply { moveTo(cx, fromY); lineTo(cx, toY) }
        withTimeoutOrNull(2_500) { a11y.gesture(0, path, 300) }
        delay(1200)
    }

    /** 用 deeplink 打开搜索结果页。 */
    fun openSearch(context: Context, keyword: String) {
        val url = "xhsdiscover://search/result?keyword=" + Uri.encode(keyword)
        runCatching {
            context.applicationContext.startActivity(
                Intent(Intent.ACTION_VIEW, Uri.parse(url))
                    .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK),
            )
        }
    }

    /** 等某个文字出现,超时返回 false。 */
    suspend fun waitForText(t: String, timeoutMs: Long = 10_000): Boolean {
        val deadline = System.currentTimeMillis() + timeoutMs
        while (System.currentTimeMillis() < deadline) {
            if (hasText(root(), t)) return true
            delay(400)
        }
        return false
    }
}
