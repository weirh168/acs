package com.wangzan101.mika.douyin

import android.graphics.Rect
import android.view.accessibility.AccessibilityNodeInfo
import com.wangzan101.mika.cap.phone.a11y.ScreenAccessibility
import com.wangzan101.mika.cap.phone.a11y.ScreenGeo

/**
 * 抖音「我 → 作品」那一格格作品的定位。
 *
 * 为什么单独抽出来:这一块最容易因为机型/版本翻车 —— 有没有「草稿箱」、
 * 屏幕多宽、一排放几个,都会让"第 N 格"的位置变。做法是**先按节点找**:
 * 以「作品」标签为锚点,往下找尺寸接近"一列宽"的可点区域,按从上到下、从左到右排;
 * 一个都找不到才退回近似比例,而且要由调用方决定敢不敢点。
 */
object DouyinGrid {

    data class Cell(val x: Int, val y: Int, val fromNode: Boolean)

    /**
     * 列出作品格里各条的中心点(按阅读顺序)。
     * 节点找得到就返回节点位置;找不到返回空列表,交给调用方决定要不要用比例兜底。
     */
    fun cells(a11y: ScreenAccessibility, geo: ScreenGeo.Geo, limit: Int = 3): List<Cell> {
        val root = runCatching { a11y.rootInActiveWindow }.getOrNull() ?: return emptyList()
        val tab = ScreenGeo.findText(a11y, "作品") ?: return emptyList()
        val tabRect = Rect()
        tab.getBoundsInScreen(tabRect)
        val gridTop = tabRect.bottom
        val colWidth = geo.width / 3
        val minSide = (colWidth * 0.55f).toInt()
        val maxSide = (colWidth * 1.6f).toInt()

        val found = mutableListOf<Rect>()
        fun walk(node: AccessibilityNodeInfo, depth: Int) {
            if (depth > 30 || found.size >= limit * 3) return
            val r = Rect()
            node.getBoundsInScreen(r)
            val squareish = r.width() in minSide..maxSide && r.height() in minSide..(maxSide * 2)
            val belowTabs = r.top >= gridTop - 10
            val inScreen = r.bottom <= geo.height - geo.bottomInset
            // 抖音的作品格是自绘的:不一定标 clickable,也不一定有文字,只能按"尺寸 + 位置"认。
            // 落在一列宽、标签下方、屏幕内的区域就当一格(头像、背景图都在标签上方,不会误收)。
            if (squareish && belowTabs && inScreen) {
                // 同一格的父子节点会重复命中,按中心点去重
                val dup = found.any { existing ->
                    kotlin.math.abs(existing.centerX() - r.centerX()) < 12 &&
                        kotlin.math.abs(existing.centerY() - r.centerY()) < 12
                }
                if (!dup) found.add(r)
            }
            for (i in 0 until node.childCount) {
                walk(runCatching { node.getChild(i) }.getOrNull() ?: continue, depth + 1)
            }
        }
        walk(root, 0)
        if (found.isEmpty()) return emptyList()
        // 从上到下、从左到右
        return found.sortedWith(compareBy({ it.top / 40 }, { it.left }))
            .take(limit)
            .map { Cell(it.centerX(), it.centerY(), true) }
    }

    /** 比例兜底:节点全找不到时才用,调用方负责说明"这是猜的"。 */
    fun ratioCell(geo: ScreenGeo.Geo, index: Int, gridY: Int): Cell {
        val column = index.coerceIn(0, 2)
        val x = geo.at((column + 0.5f) / 3f, 0f).first
        return Cell(x, gridY, false)
    }

    /** 作品格大概从哪儿开始(供比例兜底用):「作品」标签下方一段。 */
    fun gridTopY(a11y: ScreenAccessibility, geo: ScreenGeo.Geo): Int {
        val tab = ScreenGeo.findText(a11y, "作品")
        if (tab != null) {
            val r = Rect()
            tab.getBoundsInScreen(r)
            return (r.bottom + 180).coerceAtMost(geo.height - geo.bottomInset - 120)
        }
        return geo.at(0f, 0.62f).second
    }
}
