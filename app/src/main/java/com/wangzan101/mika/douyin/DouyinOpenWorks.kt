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
        // 先确认抖音真的到前台;没到就别继续 —— 否则会在别的界面上截图、点击
        if (!DouyinNav.ensureForeground(a11y, app)) {
            return "抖音没能到前台,我停下没动(避免在别的界面上乱点)"
        }
        delay(1000)

        // 屏幕几何统一走 ScreenGeo:含系统栏、扣掉安全区,换机型也对得上
        val geo = com.wangzan101.mika.cap.phone.a11y.ScreenGeo.of(app)
        log("geo=" + geo)
        // 底部导航「我」在可用区最右一列
        val (meX, meY) = geo.at(0.918f, 1.0f - 0.052f)
        repeat(3) {
            if (onMePage(a11y, app)) return@repeat
            log("tap 我 (" + meX + "," + meY + ")")
            DouyinPace.beforeTap()
            runCatching { a11y.taps(0, meX.toFloat(), meY.toFloat(), 1, 60, 0) }
            delay(2600)
        }
        if (!onMePage(a11y, app)) {
            return "没能打开「我」页(抖音可能在别的界面);你手动点右下角「我」也一样"
        }

        // 确保停在「作品」子页
        val tabOk = DouyinNav.tapLabel(a11y, app, "作品", 3_000)
        delay(1800)
        log("on works tab=" + tabOk)
        val cells = countGridCells(a11y, app)
        val how = if (cells > 0) {
            "看到 " + cells + " 个格子"
        } else {
            // 实测:抖音主页的作品格是自绘的,无障碍树里读不到(整页只暴露少数节点)
            "作品格读不到无障碍节点(抖音自家页面是自绘的),只能按位置点"
        }
        return "已经把抖音停在「我 → 作品」了(" + how + ")。" +
            "接下来你点开那条作品 → 右下「⋯」→「删除作品」→ 确认。我不碰删除按钮。"
    }

    /** 是否在「我」页:节点优先,节点读不到就用 OCR 认「作品 / 私密作品」。 */
    private suspend fun onMePage(a11y: ScreenAccessibility, app: android.content.Context): Boolean {
        val root = runCatching { a11y.rootInActiveWindow }.getOrNull() ?: return false
        if (root.packageName?.toString() != DOUYIN_PKG) return false
        return DouyinGrid.onMePage(a11y, com.wangzan101.mika.cap.phone.a11y.ScreenGeo.of(app))
    }

    /** 数一下作品格子:和后面真去点的是同一套判断(节点 → OCR → 比例)。 */
    private suspend fun countGridCells(a11y: ScreenAccessibility, app: android.content.Context): Int =
        DouyinGrid.cells(a11y, com.wangzan101.mika.cap.phone.a11y.ScreenGeo.of(app), limit = 6).size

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
