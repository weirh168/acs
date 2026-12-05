package com.wangzan101.mika.douyin

import android.content.Context
import android.graphics.Rect
import android.view.accessibility.AccessibilityNodeInfo
import com.wangzan101.mika.cap.phone.a11y.ScreenAccessibility
import com.wangzan101.mika.cap.phone.a11y.ScreenGeo
import com.wangzan101.mika.task.ReminderLog

/**
 * 批量删自己的作品。
 *
 * 为什么走这条路:作品格和作品详情页在无障碍里几乎是空的(只能读到进度条和返回),
 * 但 **长按作品格 → 分享面板 → 批量管理** 打开的「批量管理作品」页,节点是全的:
 * 每条作品都有 contentDescription("视频,测试视频,播放数0"),底下还有「删除」按钮。
 * 所以这条链路既不用猜坐标,也不用 OCR 认网格,比一条条点进去稳得多。
 *
 * 安全:只有描述里含关键词的条目才会被勾选;勾完先报告选了几条,再点删除。
 */
object DouyinBatchDelete {

    private const val DOUYIN_PKG = "com.ss.android.ugc.aweme"

    data class Result(val matched: Int, val deleted: Int, val notes: List<String>)

    suspend fun run(context: Context, keyword: String, maxCount: Int, dryRun: Boolean): Result {
        val app = context.applicationContext
        fun log(line: String) = ReminderLog.append(app, "douyin batch: " + line)
        val a11y = ScreenAccessibility.instance.value ?: return Result(0, 0, listOf("无障碍没连上"))
        val notes = mutableListOf<String>()

        if (!DouyinNav.ensureForeground(a11y, app)) {
            return Result(0, 0, listOf("抖音没能到前台,我停下没动"))
        }
        // 先把可能开着的编辑/发布页退掉,并回到「我 → 作品」
        var guard = 0
        while (guard < 3) {
            if (DouyinNav.visible(a11y, app, "发作品") || DouyinNav.visible(a11y, app, "添加作品描述")) {
                runCatching { a11y.performGlobalAction(android.accessibilityservice.AccessibilityService.GLOBAL_ACTION_BACK) }
                kotlinx.coroutines.delay(900)
                guard++
            } else break
        }
        if (!DouyinNav.tapLabel(a11y, app, "我", 6_000)) return Result(0, 0, listOf("找不到底部「我」"))
        kotlinx.coroutines.delay(2500)
        DouyinNav.tapLabel(a11y, app, "作品", 4_000)
        kotlinx.coroutines.delay(2000)
        DouyinNav.scrollToTop(a11y, app)

        // 收起「双列视图」引导卡(它会盖住第一格)
        if (DouyinNav.visible(a11y, app, "双列视图")) {
            runCatching { a11y.performGlobalAction(android.accessibilityservice.AccessibilityService.GLOBAL_ACTION_BACK) }
            kotlinx.coroutines.delay(1200)
        }

        // 长按第一格,唤出分享面板
        val geo = ScreenGeo.of(app)
        val cells = DouyinGrid.cells(a11y, geo, limit = 3)
        val first = cells.firstOrNull()
        if (first == null) {
            notes.add("作品格没找到(节点和 OCR 都没给出位置)")
            return Result(0, 0, notes)
        }
        log("long press tile at (" + first.x + "," + first.y + ") via=" + first.via)
        runCatching { a11y.taps(0, first.x.toFloat(), first.y.toFloat(), 1, 900, 0) }
        kotlinx.coroutines.delay(2500)

        if (!DouyinNav.tapLabel(a11y, app, "批量管理", 5_000)) {
            notes.add("长按后没找到「批量管理」")
            leave(a11y)
            return Result(0, 0, notes)
        }
        kotlinx.coroutines.delay(2500)

        // 批量管理作品页:每条作品的描述里都有标题和播放数
        val items = workNodes(a11y, keyword)
        notes.add("批量管理页里含「" + keyword + "」的条目:" + items.size + " 条")
        if (items.isEmpty()) {
            notes.add("没有可删的条目")
            leave(a11y)
            return Result(0, 0, notes)
        }
        var selected = 0
        // 列表里如果全是含关键词的(常见于刚发的测试作品),直接「全选」:少点几下,也不容易点错
        val all = allWorkNodes(a11y)
        val allMatch = all.isNotEmpty() && all.all { n -> n.contentDescription?.toString()?.contains(keyword) == true }
        if (allMatch && all.size <= maxCount && tapButton(a11y, "全选", 2_500)) {
            notes.add("点了全选(" + all.size + " 条全是含「" + keyword + "」的)")
            selected = all.size
        } else for (node in items) {
            if (selected >= maxCount) break
            val r = Rect()
            node.getBoundsInScreen(r)
            if (r.width() <= 0) continue
            runCatching { a11y.taps(0, r.centerX().toFloat(), r.centerY().toFloat(), 1, 60, 0) }
            selected++
            kotlinx.coroutines.delay(600)
            log("selected " + selected + " desc=" + node.contentDescription?.toString()?.take(24))
        }
        notes.add("已勾选 " + selected + " 条")
        if (dryRun) {
            notes.add("dry-run:没有点删除")
            return Result(selected, 0, notes)
        }

        // 删
        if (!tapButton(a11y, "删除", 5_000)) {
            notes.add("找不到「删除」按钮")
            return Result(selected, 0, notes)
        }
        kotlinx.coroutines.delay(1800)
        // 二次确认:有的版本要再点一次「删除」
        tapButton(a11y, "删除", 2_500) || tapButton(a11y, "确认删除", 2_500)
        kotlinx.coroutines.delay(3000)

        // 复核:再读一次列表,看含关键词的还有没有
        val remain = workNodes(a11y, keyword).size
        val deleted = (selected - remain).coerceAtLeast(0)
        notes.add("删除后列表里还剩 " + remain + " 条含关键词的作品")
        leave(a11y)
        return Result(selected, if (remain == 0) selected else deleted, notes)
    }

    /** 批量管理页里所有作品条目(不管含不含关键词)。 */
    private fun allWorkNodes(a11y: ScreenAccessibility): List<AccessibilityNodeInfo> {
        val root = runCatching { a11y.rootInActiveWindow }.getOrNull() ?: return emptyList()
        val out = mutableListOf<AccessibilityNodeInfo>()
        fun walk(n: AccessibilityNodeInfo?, d: Int) {
            if (n == null || d > 30) return
            val desc = n.contentDescription?.toString().orEmpty()
            if (desc.startsWith("视频") && n.isVisibleToUser) out.add(n)
            for (i in 0 until n.childCount) walk(runCatching { n.getChild(i) }.getOrNull(), d + 1)
        }
        walk(root, 0)
        return out
    }

    /** 批量管理页里描述含关键词的作品条目。 */
    private fun workNodes(a11y: ScreenAccessibility, keyword: String): List<AccessibilityNodeInfo> {
        val root = runCatching { a11y.rootInActiveWindow }.getOrNull() ?: return emptyList()
        val out = mutableListOf<AccessibilityNodeInfo>()
        fun walk(n: AccessibilityNodeInfo?, d: Int) {
            if (n == null || d > 30) return
            val desc = n.contentDescription?.toString().orEmpty()
            if (desc.contains(keyword) && n.isVisibleToUser) out.add(n)
            for (i in 0 until n.childCount) walk(runCatching { n.getChild(i) }.getOrNull(), d + 1)
        }
        walk(root, 0)
        return out
    }

    private suspend fun tapButton(a11y: ScreenAccessibility, label: String, timeoutMs: Long): Boolean {
        val deadline = System.currentTimeMillis() + timeoutMs
        while (System.currentTimeMillis() < deadline) {
            val root = runCatching { a11y.rootInActiveWindow }.getOrNull()
            val node = root?.let { findButton(it, label, 0) }
            if (node != null) {
                val r = Rect()
                node.getBoundsInScreen(r)
                runCatching { a11y.taps(0, r.centerX().toFloat(), r.centerY().toFloat(), 1, 60, 0) }
                return true
            }
            kotlinx.coroutines.delay(400)
        }
        return false
    }

    private fun findButton(node: AccessibilityNodeInfo, label: String, depth: Int): AccessibilityNodeInfo? {
        if (depth > 30) return null
        // 抖音的按钮有时只有文字、有时只有描述,两个都认;文字还可能带数量(「删除(2)」),所以用包含匹配。
        // 也不再强求 isVisibleToUser —— 底部工具栏是常驻的,系统偶尔会把它标成不可见。
        val byText = node.text?.toString()?.trim()?.contains(label) == true
        val byDesc = node.contentDescription?.toString()?.trim()?.contains(label) == true
        if (byText || byDesc) return node
        for (i in 0 until node.childCount) {
            val c = runCatching { node.getChild(i) }.getOrNull() ?: continue
            findButton(c, label, depth + 1)?.let { return it }
        }
        return null
    }

    private suspend fun leave(a11y: ScreenAccessibility) {
        repeat(2) {
            if (runCatching { a11y.rootInActiveWindow?.packageName?.toString() }.getOrNull() != DOUYIN_PKG) return
            runCatching { a11y.performGlobalAction(android.accessibilityservice.AccessibilityService.GLOBAL_ACTION_BACK) }
            kotlinx.coroutines.delay(800)
        }
    }
}
