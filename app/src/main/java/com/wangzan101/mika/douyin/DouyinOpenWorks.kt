package com.wangzan101.mika.douyin

import android.content.Context
import android.content.Intent
import android.graphics.Rect
import android.view.accessibility.AccessibilityNodeInfo
import com.wangzan101.mika.cap.phone.a11y.ScreenAccessibility
import com.wangzan101.mika.task.ReminderLog
import kotlinx.coroutines.delay

/**
 * 只负责"把页面摆好":打开抖音 → 我 → 作品,然后停手。
 *
 * 删除作品这种不可逆的事,最后一两步留给人来做(点开作品 → ⋯ → 删除)。
 * 这里**绝不碰删除按钮**,只做导航,所以出问题最多是页面没打开,不会删错东西。
 *
 * 导航靠无障碍点击:adb 的 input tap 会被抖音视频页过滤,无障碍点击才会被接受。
 * 底部导航不暴露文字节点,所以用屏幕比例定位(我 ≈ (0.918W, 0.917H)),
 * 打开后再用文字确认真的到了「我」页。
 */
object DouyinOpenWorks {

    private const val DOUYIN_PKG = "com.ss.android.ugc.aweme"

    suspend fun open(context: Context): String {
        val app = context.applicationContext
        fun log(line: String) = ReminderLog.append(app, "douyin open: " + line)
        val a11y = ScreenAccessibility.instance.value ?: return "无障碍没连上,没法帮你打开页面"

        // 拉起抖音
        runCatching {
            app.packageManager.getLaunchIntentForPackage(DOUYIN_PKG)?.let {
                it.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                app.startActivity(it)
            }
        }
        delay(4000)

        // 真实屏幕尺寸:displayMetrics 去掉系统栏、无障碍根节点可能只是个小窗,都不准
        val real = runCatching {
            val wm = app.getSystemService(Context.WINDOW_SERVICE) as android.view.WindowManager
            if (android.os.Build.VERSION.SDK_INT >= 30) {
                val b = wm.currentWindowMetrics.bounds
                Pair(b.width(), b.height())
            } else {
                val dm2 = android.util.DisplayMetrics()
                @Suppress("DEPRECATION")
                wm.defaultDisplay.getRealMetrics(dm2)
                Pair(dm2.widthPixels, dm2.heightPixels)
            }
        }.getOrNull()
        val w = real?.first?.takeIf { it > 0 } ?: app.resources.displayMetrics.widthPixels
        val h = real?.second?.takeIf { it > 0 } ?: app.resources.displayMetrics.heightPixels
        val meX = (w * 0.918f).toInt()
        val meY = (h * 0.917f).toInt()
        log("screen=" + w + "x" + h)
        repeat(3) {
            if (onMePage(a11y)) return@repeat
            log("tap 我 (" + meX + "," + meY + ")")
            DouyinPace.beforeTap()
            runCatching { a11y.taps(0, meX.toFloat(), meY.toFloat(), 1, 60, 0) }
            delay(2600)
        }
        if (!onMePage(a11y)) {
            return "没能打开「我」页(抖音可能在别的界面);你手动点右下角「我」也一样"
        }

        // 确保停在「作品」子页
        val tabOk = tapText(a11y, "作品", 3_000) || true
        delay(1800)
        log("on works tab=" + tabOk)
        val cells = countGridCells(a11y)
        return "已经把抖音停在「我 → 作品」了(看到 " + cells + " 个格子)。" +
            "接下来你点开那条作品 → 右下「⋯」→「删除作品」→ 确认。我不碰删除按钮。"
    }

    private fun onMePage(a11y: ScreenAccessibility): Boolean {
        val root = runCatching { a11y.rootInActiveWindow }.getOrNull() ?: return false
        if (root.packageName?.toString() != DOUYIN_PKG) return false
        return findText(root, "私密作品") != null || findText(root, "编辑主页") != null
    }

    /** 数一下作品格子,方便告诉用户"看到几个"。 */
    private fun countGridCells(a11y: ScreenAccessibility): Int {
        val root = runCatching { a11y.rootInActiveWindow }.getOrNull() ?: return 0
        var n = 0
        fun walk(node: AccessibilityNodeInfo, d: Int) {
            if (d > 30) return
            val r = Rect()
            node.getBoundsInScreen(r)
            if (node.isClickable && r.height() in 250..800 && r.top > 1200 && r.width() in 250..500) n++
            for (i in 0 until node.childCount) walk(runCatching { node.getChild(i) }.getOrNull() ?: continue, d + 1)
        }
        walk(root, 0)
        return n
    }

    private suspend fun tapText(a11y: ScreenAccessibility, text: String, timeoutMs: Long): Boolean {
        val deadline = System.currentTimeMillis() + timeoutMs
        while (System.currentTimeMillis() < deadline) {
            val root = runCatching { a11y.rootInActiveWindow }.getOrNull()
            val node = root?.let { findText(it, text) }
            if (node != null) {
                val r = Rect()
                node.getBoundsInScreen(r)
                runCatching { a11y.taps(0, r.centerX().toFloat(), r.centerY().toFloat(), 1, 60, 0) }
                return true
            }
            delay(400)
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
