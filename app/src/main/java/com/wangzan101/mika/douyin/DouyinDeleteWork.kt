package com.wangzan101.mika.douyin

import android.content.Context
import android.content.Intent
import android.graphics.Rect
import android.view.accessibility.AccessibilityNodeInfo
import com.wangzan101.mika.cap.phone.a11y.ScreenAccessibility
import com.wangzan101.mika.task.ReminderLog
import kotlinx.coroutines.delay

/**
 * 删除自己的作品(给测试视频收尾用)。
 *
 * 为什么单独写:删除不可逆,必须**先确认是哪一条再删**。流程:
 *   打开抖音 → 我 → 作品 → 逐列打开格子 → 读描述 → 只有描述里含指定关键词才动删除;
 *   不匹配就退回去看下一格,绝不凭坐标硬删。
 *
 * [dryRun] = true 时只报告"看到了什么、能删几条",不执行删除。
 */
object DouyinDeleteWork {

    private const val DOUYIN_PKG = "com.ss.android.ugc.aweme"

    data class Result(val matched: Int, val deleted: Int, val notes: List<String>)

    suspend fun run(context: Context, keyword: String, maxCount: Int, dryRun: Boolean): Result {
        val app = context.applicationContext
        fun log(line: String) = ReminderLog.append(app, "douyin delete: " + line)
        val a11y = ScreenAccessibility.instance.value ?: return Result(0, 0, listOf("无障碍没连上"))
        val notes = mutableListOf<String>()
        var matched = 0
        var deleted = 0

        // 回到抖音并清场
        runCatching {
            app.packageManager.getLaunchIntentForPackage(DOUYIN_PKG)?.let {
                it.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                app.startActivity(it)
            }
        }
        delay(3500)
        repeat(2) {
            runCatching { a11y.performGlobalAction(android.accessibilityservice.AccessibilityService.GLOBAL_ACTION_BACK) }
            delay(900)
        }

        // 我 → 作品
        if (!tapText(a11y, "我", 6_000)) return Result(0, 0, listOf("找不到底部「我」"))
        delay(2500)
        tapText(a11y, "作品", 4_000)
        delay(2000)
        notes.add("已进入 我 → 作品")

        repeat(maxCount) { idx ->
            val root = runCatching { a11y.rootInActiveWindow }.getOrNull() ?: return@repeat
            // 几何走 ScreenGeo:换机型、刘海机都按可用区算,不再用去掉系统栏的 displayMetrics
            val geo = com.wangzan101.mika.cap.phone.a11y.ScreenGeo.of(app)
            val tab = findText(root, "作品")
            val gridY = if (tab != null) {
                val r = Rect()
                tab.getBoundsInScreen(r)
                (r.bottom + 200).coerceAtMost(geo.height - geo.bottomInset - 120)
            } else {
                geo.at(0f, 0.62f).second
            }
            // 第 idx 条:三列从左到右
            val cx = intArrayOf(
                geo.at(1f / 6f, 0f).first,
                geo.at(0.5f, 0f).first,
                geo.at(5f / 6f, 0f).first,
            ).getOrElse(idx) { geo.at(1f / 6f, 0f).first }
            a11y.taps(0, cx.toFloat(), gridY.toFloat(), 1, 60, 0)
            delay(3500)

            val desc = longestText(a11y)
            val hit = desc.contains(keyword)
            notes.add("第 " + (idx + 1) + " 格: " + desc.take(28) + (if (hit) "  ✓命中" else "  跳过"))
            log("cell" + (idx + 1) + " hit=" + hit + " desc=" + desc.take(30))
            if (!hit) {
                back(a11y)
                return@repeat
            }
            matched++
            if (dryRun) {
                back(a11y)
                return@repeat
            }
            // ⋯ → 删除 → 确认
            if (!tapByDesc(a11y, "更多", 4_000)) {
                notes.add("第 " + (idx + 1) + " 条找不到「更多」")
                back(a11y)
                return@repeat
            }
            delay(1500)
            if (!tapText(a11y, "删除", 4_000)) {
                notes.add("第 " + (idx + 1) + " 条找不到「删除」")
                back(a11y)
                return@repeat
            }
            delay(1500)
            // 二次确认弹窗
            tapText(a11y, "确认删除", 2_500) || tapText(a11y, "删除", 2_500)
            delay(2500)
            deleted++
            notes.add("第 " + (idx + 1) + " 条已删除")
        }
        return Result(matched, deleted, notes)
    }

    private fun back(a11y: ScreenAccessibility) {
        runCatching { a11y.performGlobalAction(android.accessibilityservice.AccessibilityService.GLOBAL_ACTION_BACK) }
    }

    private suspend fun tapByDesc(a11y: ScreenAccessibility, desc: String, timeoutMs: Long): Boolean {
        val deadline = System.currentTimeMillis() + timeoutMs
        while (System.currentTimeMillis() < deadline) {
            val root = runCatching { a11y.rootInActiveWindow }.getOrNull()
            val node = root?.let { findDesc(it, desc) }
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

    private fun findDesc(node: AccessibilityNodeInfo, desc: String, depth: Int = 0): AccessibilityNodeInfo? {
        if (depth > 40) return null
        if (node.contentDescription?.toString()?.trim() == desc) return node
        for (i in 0 until node.childCount) {
            val c = runCatching { node.getChild(i) }.getOrNull() ?: continue
            findDesc(c, desc, depth + 1)?.let { return it }
        }
        return null
    }

    private fun longestText(a11y: ScreenAccessibility): String {
        val root = runCatching { a11y.rootInActiveWindow }.getOrNull() ?: return ""
        val out = mutableListOf<String>()
        fun walk(n: AccessibilityNodeInfo?, d: Int) {
            if (n == null || d > 40) return
            n.text?.toString()?.trim()?.takeIf { it.length >= 4 && !it.startsWith("@") }?.let { out.add(it) }
            for (i in 0 until n.childCount) walk(runCatching { n.getChild(i) }.getOrNull(), d + 1)
        }
        walk(root, 0)
        return out.maxByOrNull { it.length }.orEmpty()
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
