package com.wangzan101.mika.wechat

import kotlin.math.abs

/** 采样网格尺寸(像素按 step 抽样后的格子数)。 */
data class WeChatGrid(val width: Int, val height: Int)

/** 一块连续的微信绿区域。坐标是网格坐标,乘 step 即回到屏幕像素。 */
data class GreenBlob(
    val left: Int,
    val top: Int,
    val right: Int,
    val bottom: Int,
    val count: Int,
) {
    val width: Int get() = right - left + 1
    val height: Int get() = bottom - top + 1
    val centerX: Int get() = (left + right) / 2
    val centerY: Int get() = (top + bottom) / 2

    /** 外接框接近方形:圆钮不会是细长条。 */
    val aspect: Float get() = width.toFloat() / height.toFloat()

    /** 填充率:圆钮约 0.6~0.8,细线条/文字很低。 */
    val fill: Float get() = count.toFloat() / (width * height)
}

/**
 * 在截屏里找微信「接听」绿钮。
 *
 * 3.25 的做法是把下 40% 所有偏绿像素取质心——两头绿色(挂断红除外,但头像、背景、表情、绿色气泡都在)
 * 会把中心拉到两个按钮之间,点空气。这里改成连通域:只认「够大、接近方形、填充率高、在下方」的那一块。
 */
object WeChatGreenFinder {
    data class Options(
        val minCount: Int = 40,
        val bottomFrom: Float = 0.55f,
        val minAspect: Float = 0.55f,
        val maxAspect: Float = 1.9f,
        val minFill: Float = 0.45f,
        /** 太靠边的绿色多半是背景/边框,不点。 */
        val edgeMargin: Int = 2,
    )

    fun find(grid: WeChatGrid, options: Options = Options(), isGreen: (x: Int, y: Int) -> Boolean): GreenBlob? {
        if (grid.width <= 0 || grid.height <= 0) return null
        val y0 = (grid.height * options.bottomFrom).toInt().coerceIn(0, grid.height)
        val seen = BooleanArray(grid.width * grid.height)
        var best: GreenBlob? = null
        for (y in y0 until grid.height) {
            for (x in 0 until grid.width) {
                val idx = y * grid.width + x
                if (seen[idx]) continue
                if (!isGreen(x, y)) {
                    seen[idx] = true
                    continue
                }
                val blob = flood(grid, x, y, seen, isGreen) ?: continue
                if (accepts(blob, grid, options) && (best == null || blob.count > best!!.count)) best = blob
            }
        }
        return best
    }

    private fun accepts(blob: GreenBlob, grid: WeChatGrid, o: Options): Boolean {
        if (blob.count < o.minCount) return false
        if (blob.aspect < o.minAspect || blob.aspect > o.maxAspect) return false
        if (blob.fill < o.minFill) return false
        val m = o.edgeMargin
        if (blob.left <= m || blob.right >= grid.width - 1 - m) return false
        if (blob.top <= m || blob.bottom >= grid.height - 1 - m) return false
        // 圆钮不会横跨大半个屏幕
        if (blob.width > grid.width / 2 || blob.height > grid.height / 3) return false
        return abs(blob.centerX - grid.width / 2) < grid.width / 2
    }

    private fun flood(
        grid: WeChatGrid,
        startX: Int,
        startY: Int,
        seen: BooleanArray,
        isGreen: (Int, Int) -> Boolean,
    ): GreenBlob? {
        var left = startX
        var right = startX
        var top = startY
        var bottom = startY
        var count = 0
        val stack = ArrayDeque<Int>()
        stack.addLast(startY * grid.width + startX)
        while (stack.isNotEmpty()) {
            val idx = stack.removeLast()
            if (seen[idx]) continue
            seen[idx] = true
            val x = idx % grid.width
            val y = idx / grid.width
            if (!isGreen(x, y)) continue
            count++
            if (x < left) left = x
            if (x > right) right = x
            if (y < top) top = y
            if (y > bottom) bottom = y
            if (count > 200_000) return null
            if (x > 0) stack.addLast(idx - 1)
            if (x < grid.width - 1) stack.addLast(idx + 1)
            if (y > 0) stack.addLast(idx - grid.width)
            if (y < grid.height - 1) stack.addLast(idx + grid.width)
        }
        if (count == 0) return null
        return GreenBlob(left, top, right, bottom, count)
    }
}
