package com.wangzan101.mika.wechat

/**
 * 微信视频通话页的按钮是自绘的:无障碍树里只有「微信」两个字,挂断/麦克风/摄像头都读不到文案。
 * 实测截图(1080x2400)里,三颗白色圆钮横排在画面中部:
 *
 * ```
 * 麦克风已开(185,1345)   扬声器已开(420,1345)   摄像头已开(660,1345)
 * ```
 *
 * 所以「关摄像头」只能按像素找:在那一排的高度上,横向扫描白色像素,找出成段的白色区间,
 * 取**最右边**那一段当摄像头按钮。红色挂断在更下面一行,不会被扫到。
 */
object WeChatVideoControls {
    /** 按钮那一排的纵向范围(相对屏幕高度)。实测 1345/2400 ≈ 0.560。 */
    const val BAND_TOP = 0.50f
    const val BAND_BOTTOM = 0.62f

    /** 一段白色至少要有这么宽(相对屏幕宽度),太窄的是图标边缘或文字。 */
    const val MIN_RUN_WIDTH = 0.07f

    data class Hit(val x: Float, val y: Float, val runWidth: Float, val source: String)

    /**
     * 实测固定坐标:两次截图(响铃页与通话页)里「摄像头」钮都在 (660,1345) / 1080x2400,
     * 即 (0.611, 0.560)。背景可能是白墙,按颜色找圆钮会连成一片,所以固定坐标比找白色更稳;
     * 红色挂断在 y≈0.667,离得很远,点错也只会落到「翻转/模糊背景」这种无害按钮。
     */
    fun cameraPointFixed(width: Int, height: Int): Hit {
        val x = width * 0.611f
        val y = height * 0.560f
        return Hit(x, y, 0.14f, "fixed")
    }

    /** 圆钮中心一小块的亮度:开着摄像头时是白底(~0.9),关掉后变灰(~0.3)。 */
    fun circleBrightness(width: Int, height: Int, brightness: (Int, Int) -> Float): Float {
        val cx = (width * 0.611f).toInt()
        val cy = (height * 0.560f).toInt()
        val r = (width * 0.045f).toInt().coerceAtLeast(12)
        var sum = 0f
        var n = 0
        var dy = -r
        while (dy <= r) {
            var dx = -r
            while (dx <= r) {
                if (dx * dx + dy * dy <= r * r) {
                    sum += brightness((cx + dx).coerceIn(0, width - 1), (cy + dy).coerceIn(0, height - 1))
                    n++
                }
                dx += 4
            }
            dy += 4
        }
        return if (n == 0) 0f else sum / n
    }

    /**
     * 在按钮那一排里找最右边的白色圆钮。
     *
     * @param width 截图宽
     * @param height 截图高
     * @param isWhite 采样函数:给像素坐标,返回它是不是接近白色(圆钮底色)
     */
    fun cameraPoint(width: Int, height: Int, isWhite: (Int, Int) -> Boolean): Hit? {
        if (width <= 0 || height <= 0) return null
        val top = (height * BAND_TOP).toInt()
        val bottom = (height * BAND_BOTTOM).toInt()
        if (bottom <= top) return null
        val minWidth = (width * MIN_RUN_WIDTH).toInt()
        if (minWidth <= 0) return null

        // 每一列在这一排里有多少白色像素
        val perColumn = IntArray(width)
        for (x in 0 until width) {
            var count = 0
            for (y in top until bottom) {
                if (isWhite(x, y)) count++
            }
            perColumn[x] = count
        }
        val threshold = ((bottom - top) * 0.45f).toInt().coerceAtLeast(1)

        // 连续成段的列 = 一颗圆钮
        var runStart = -1
        var bestStart = -1
        var bestEnd = -1
        for (x in 0..width) {
            val inside = x < width && perColumn[x] >= threshold
            if (inside && runStart < 0) {
                runStart = x
            } else if (!inside && runStart >= 0) {
                val runWidth = x - runStart
                // 取最右边的够宽的一段
                if (runWidth >= minWidth) {
                    bestStart = runStart
                    bestEnd = x - 1
                }
                runStart = -1
            }
        }
        if (bestStart < 0) return null

        val centerX = (bestStart + bestEnd) / 2f
        // 纵向取这一列白色像素的中位位置,少受圆钮高光影响
        val ys = ArrayList<Int>()
        val column = centerX.toInt().coerceIn(0, width - 1)
        for (y in top until bottom) {
            if (isWhite(column, y)) ys.add(y)
        }
        val centerY = if (ys.isEmpty()) (top + bottom) / 2f else (ys.first() + ys.last()) / 2f
        return Hit(centerX, centerY, (bestEnd - bestStart + 1).toFloat() / width, "white-run")
    }

    /**
     * 判断一枚像素算不算圆钮的白底:三通道都够亮,且不太偏色。
     * 视频画面里的白墙也会命中,所以只在那一排的高度上扫。
     */
    fun isButtonWhite(r: Int, g: Int, b: Int): Boolean {
        val min = minOf(r, minOf(g, b))
        val max = maxOf(r, maxOf(g, b))
        return min >= 180 && (max - min) <= 32
    }
}
