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
        // 先确认抖音真的到前台;没到就别继续 —— 否则会在别的界面上截图、点击
        if (!DouyinNav.ensureForeground(a11y, app)) {
            return Result(0, 0, listOf("抖音没能到前台,我停下没动(避免在别的界面上乱点)"))
        }
        delay(1200)
        // 只在还停在编辑页/发布页时才退;已经在我页就别按返回,免得把抖音整个退出去
        var guard = 0
        while (guard < 3) {
            val pkg = runCatching { a11y.rootInActiveWindow?.packageName?.toString() }.getOrNull()
            if (pkg != DOUYIN_PKG) break
            val inEditor = DouyinNav.visible(a11y, app, "发作品") ||
                DouyinNav.visible(a11y, app, "下一步") ||
                DouyinNav.visible(a11y, app, "添加作品描述")
            if (!inEditor) break
            runCatching { a11y.performGlobalAction(android.accessibilityservice.AccessibilityService.GLOBAL_ACTION_BACK) }
            delay(900)
            guard++
        }

        // 我 → 作品
        if (!DouyinNav.tapLabel(a11y, app, "我", 6_000)) return Result(0, 0, listOf("找不到底部「我」(节点和 OCR 都没认出)"))
        delay(2500)
        DouyinNav.tapLabel(a11y, app, "作品", 4_000)
        delay(2000)
        // 先滑到顶,把页面结构固定下来再找格子(同一标签在不同滚动位置纵坐标不同)
        DouyinNav.scrollToTop(a11y, app)
        // 抖音会在作品格上方弹「双列视图」引导卡,盖住第一格,点它会进设置页 —— 先把它收掉
        val coach = DouyinNav.visible(a11y, app, "双列视图") ||
            DouyinNav.visible(a11y, app, "开启后访客看你的作品")
        if (coach) {
            log("closing coach mark")
            runCatching {
                a11y.performGlobalAction(android.accessibilityservice.AccessibilityService.GLOBAL_ACTION_BACK)
            }
            delay(1200)
            DouyinNav.scrollToTop(a11y, app, rounds = 1)
        }
        notes.add("已进入 我 → 作品(滑到顶" + (if (coach) ",已收引导卡" else "") + ")")

        // 候选点可能比要删的条数多(锚点下面是横幅时要往下试几排),所以按候选走、按命中收;
        // 真正删掉的条数仍以 maxCount 为上限。
        val geo = com.wangzan101.mika.cap.phone.a11y.ScreenGeo.of(app)
        val cells = DouyinGrid.cells(a11y, geo, limit = (maxCount + 1) * 3)
        if (cells.isEmpty()) {
            notes.add("作品格没找到(节点和 OCR 都没给出位置)")
            return Result(0, 0, notes)
        }
        var index = 0
        while (deleted < maxCount && index < cells.size) {
            val cell = cells[index]
            index++
            log("candidate " + index + " via=" + cell.via + " at (" + cell.x + "," + cell.y + ")")
            a11y.taps(0, cell.x.toFloat(), cell.y.toFloat(), 1, 60, 0)
            delay(3500)

            val all = allTexts(a11y)
            val desc = all.maxByOrNull { it.length }.orEmpty()
            val hit = all.any { it.contains(keyword) }
            notes.add("候选 " + index + ": " + desc.take(28) + (if (hit) "  ✓命中" else "  跳过"))
            log("candidate " + index + " hit=" + hit + " desc=" + desc.take(30))
            if (!hit) {
                back(a11y)
                delay(800)
                continue
            }
            matched++
            if (dryRun) {
                back(a11y)
                delay(800)
                continue
            }
            if (!tapByDesc(a11y, "更多", 4_000)) {
                notes.add("候选 " + index + " 找不到「更多」")
                back(a11y)
                delay(800)
                continue
            }
            delay(1500)
            if (!tapText(a11y, "删除", 4_000)) {
                notes.add("候选 " + index + " 找不到「删除」")
                back(a11y)
                delay(800)
                continue
            }
            delay(1500)
            tapText(a11y, "确认删除", 2_500) || tapText(a11y, "删除", 2_500)
            delay(2500)
            deleted++
            notes.add("候选 " + index + " 已删除")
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

    /** 当前屏上所有文字(去掉很短的按钮字),用于"这条里有没有某个词"的判断。 */
    private fun allTexts(a11y: ScreenAccessibility): List<String> {
        val root = runCatching { a11y.rootInActiveWindow }.getOrNull() ?: return emptyList()
        val out = mutableListOf<String>()
        fun walk(n: AccessibilityNodeInfo?, d: Int) {
            if (n == null || d > 40) return
            n.text?.toString()?.trim()?.takeIf { it.length >= 3 && !it.startsWith("@") }?.let { out.add(it) }
            for (i in 0 until n.childCount) walk(runCatching { n.getChild(i) }.getOrNull(), d + 1)
        }
        walk(root, 0)
        return out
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
