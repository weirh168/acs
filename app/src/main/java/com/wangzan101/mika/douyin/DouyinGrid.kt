package com.wangzan101.mika.douyin

import android.graphics.Rect
import android.view.accessibility.AccessibilityNodeInfo
import com.wangzan101.mika.cap.phone.a11y.PhoneOcr
import com.wangzan101.mika.cap.phone.a11y.ScreenAccessibility
import com.wangzan101.mika.cap.phone.a11y.ScreenGeo
import kotlinx.coroutines.delay

/**
 * 抖音「我 → 作品」那一格格作品的定位。
 *
 * 为什么这块要三层:抖音主页是无障碍黑洞(整页只暴露两三个节点),单靠节点读不到作品格,
 * 单靠比例换机型就偏。所以按可靠性递减走:
 *
 * 1. **节点**:以「作品」标签为锚点,往下找"一列宽、标签下方、屏内"的区域(能读到就用它);
 * 2. **OCR**:截一帧,用内置 MLKit 认出「作品 / 私密作品 / 草稿箱」的实际位置当锚点,
 *    格子位置由锚点往下推 —— 比裸比例准,因为它跟的是屏上真实的字;
 * 3. **比例**:前两层都没有才用,并由调用方在日志里标成"猜的"。
 *
 * 注意:无论用哪一层,**动作是否正确仍由读到的文字决定**(删除要比对关键词、核对要比对标题),
 * 定位只决定点哪里。
 */
object DouyinGrid {

    enum class Via { Node, Ocr, Ratio }

    data class Cell(val x: Int, val y: Int, val via: Via)

    /** 一行 OCR 结果(屏幕像素坐标)。 */
    private data class Line(val text: String, val rect: Rect)

    /**
     * 列出作品格里各条的中心点(按阅读顺序)。
     * 节点能找到就用节点;否则 OCR 认锚点;再不行给空列表 —— 是否用比例由调用方决定。
     */
    suspend fun cells(a11y: ScreenAccessibility, geo: ScreenGeo.Geo, limit: Int = 3): List<Cell> {
        val fromNode = nodeCells(a11y, geo, limit)
        if (fromNode.isNotEmpty()) return fromNode
        val top = ocrGridTop(a11y, geo)
        if (top != null) return rowCells(geo, top, limit).map { Cell(it.first, it.second, Via.Ocr) }
        return emptyList()
    }

    /** 是否在「我」页:节点优先,节点读不到就用 OCR 认「作品 / 私密作品」。 */
    suspend fun onMePage(a11y: ScreenAccessibility, geo: ScreenGeo.Geo): Boolean {
        val root = runCatching { a11y.rootInActiveWindow }.getOrNull()
        if (root?.packageName?.toString() == "com.ss.android.ugc.aweme") {
            if (ScreenGeo.findText(a11y, "私密作品") != null || ScreenGeo.findText(a11y, "编辑主页") != null) {
                return true
            }
        }
        val lines = ocrLines(a11y, geo)
        return lines.any { it.text.contains("作品") || it.text.contains("私密作品") || it.text.contains("编辑主页") }
    }

    // ---- 第 1 层:节点 ----

    private fun nodeCells(a11y: ScreenAccessibility, geo: ScreenGeo.Geo, limit: Int): List<Cell> {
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
            if (squareish && belowTabs && inScreen) {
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
        return found.sortedWith(compareBy({ it.top / 40 }, { it.left }))
            .take(limit)
            .map { Cell(it.centerX(), it.centerY(), Via.Node) }
    }

    // ---- 第 2 层:OCR ----

    /** 截一帧读字;失败就是空(不抛,也不假装读到)。 */
    private suspend fun ocrLines(a11y: ScreenAccessibility, geo: ScreenGeo.Geo): List<Line> {
        val shot = runCatching { a11y.takeMainScreenshot() }.getOrNull()
        if (shot !is ScreenAccessibility.MainShot.Ok) return emptyList()
        val bitmap = shot.bitmap
        val lines = try {
            PhoneOcr.read(bitmap)
        } catch (e: Throwable) {
            runCatching { bitmap.recycle() }
            return emptyList()
        }
        val w = bitmap.width.toFloat().takeIf { it > 0 } ?: geo.width.toFloat()
        val h = bitmap.height.toFloat().takeIf { it > 0 } ?: geo.height.toFloat()
        runCatching { bitmap.recycle() }
        // bounds 是 0..999 的归一化坐标(和无障碍元素同一套),不是 0..1
        fun px(v: Int, dim: Float) = (v.coerceIn(0, 999) / 999f * dim).toInt()
        return lines.mapNotNull { line ->
            val b = line.bounds
            if (b.size < 4) return@mapNotNull null
            Line(line.text, Rect(px(b[0], w), px(b[1], h), px(b[2], w), px(b[3], h)))
        }
    }

    /** OCR 找「作品」标签,返回它下方的格子起点;认不到返回 null。 */
    private suspend fun ocrGridTop(a11y: ScreenAccessibility, geo: ScreenGeo.Geo): Int? {
        val lines = ocrLines(a11y, geo)
        if (lines.isEmpty()) return null
        // 「作品」这种短标签:优先取屏幕上靠中间偏上的那一个(底部页签的字通常更小更靠下)
        val anchor = lines
            .filter { it.text.trim() == "作品" || it.text.trim().endsWith("作品") }
            .minByOrNull { it.rect.top }
            ?: lines.filter { it.text.contains("私密作品") }.minByOrNull { it.rect.top }
            ?: return null
        return (anchor.rect.bottom + 120).coerceAtMost(geo.height - geo.bottomInset - 120)
    }

    /**
     * 由格子起点往下推候选点:横向按三等分(抖音一排放三个),纵向连推三排。
     *
     * 为什么推三排而不是只算第一排:锚点下面常常先有一条横幅(「私密作品」「双列视图」之类),
     * 真实作品格会往下挪;与其猜横幅多高,不如把几排都当候选,由调用方按读到的文字决定谁是它。
     */
    private fun rowCells(geo: ScreenGeo.Geo, top: Int, limit: Int): List<Pair<Int, Int>> {
        val cellW = geo.width / 3
        val out = mutableListOf<Pair<Int, Int>>()
        for (row in 0 until 3) {
            val centerY = top + cellW / 2 + row * cellW
            if (centerY > geo.height - geo.bottomInset - cellW / 4) break
            for (col in 0 until 3) {
                out.add((col * cellW + cellW / 2) to centerY)
                if (out.size >= limit) return out
            }
        }
        return out
    }

    // ---- 第 3 层:比例 ----

    /** 比例兜底:前两层都没有时才用,调用方负责说明"这是猜的"。 */
    fun ratioCell(geo: ScreenGeo.Geo, index: Int, gridY: Int): Cell {
        val column = index.coerceIn(0, 2)
        val x = geo.at((column + 0.5f) / 3f, 0f).first
        return Cell(x, gridY, Via.Ratio)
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

    /** 打开作品格之前稍等一下,让截图和识别有时间完成。 */
    suspend fun settle() = delay(220)
}
