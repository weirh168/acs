package com.wangzan101.mika.wechat

import kotlin.math.abs

data class ScreenSize(val width: Int, val height: Int)

data class TapPoint(val x: Int, val y: Int)

enum class TapSource { VISION, LEARNED, DEFAULT }

data class PlannedTap(val point: TapPoint, val source: TapSource)

/**
 * 接听点的候选顺序与学习。
 *
 * 3.25 把「(0.79w, 0.83h)」写死成兜底点,只在 HONOR 70 上验过;换机型/换分辨率就点空。
 * 这里改成:
 *   1. 截屏认出来的绿钮(最准,但可能被录屏保护挡住);
 *   2. 这台机器上一次「点成功」的位置(按相对坐标存,分辨率变了也能用);
 *   3. 默认相对位置。
 * 成功一次就记住,下次不再依赖截屏。
 */
object WeChatAnswerPlan {
    const val DEFAULT_X = 0.79f
    const val DEFAULT_Y = 0.83f

    /** 两个候选点相距不足这么多像素时只保留前一个,免得对同一个位置连点。 */
    private const val DEDUPE_PX = 24

    fun candidates(size: ScreenSize, learned: Pair<Float, Float>?, vision: TapPoint?): List<PlannedTap> {
        val out = ArrayList<PlannedTap>(3)
        fun add(p: TapPoint?, source: TapSource) {
            if (p == null) return
            if (!isPlausible(size, p)) return
            if (out.any { abs(it.point.x - p.x) < DEDUPE_PX && abs(it.point.y - p.y) < DEDUPE_PX }) return
            out.add(PlannedTap(p, source))
        }
        add(vision, TapSource.VISION)
        add(learned?.let { relativePoint(size, it.first, it.second) }, TapSource.LEARNED)
        add(relativePoint(size, DEFAULT_X, DEFAULT_Y), TapSource.DEFAULT)
        return out
    }

    fun relativePoint(size: ScreenSize, relX: Float, relY: Float): TapPoint =
        TapPoint((size.width * relX).toInt(), (size.height * relY).toInt())

    /** 把点按换算成相对坐标,写进偏好时用;越界的点返回 null,不污染已学到的值。 */
    fun relativeOf(size: ScreenSize, p: TapPoint): Pair<Float, Float>? {
        if (size.width <= 0 || size.height <= 0) return null
        if (!isPlausible(size, p)) return null
        return (p.x.toFloat() / size.width) to (p.y.toFloat() / size.height)
    }

    /** 只接受屏幕内、下方 40% 的点:上方的绿了也不是接听。 */
    fun isPlausible(size: ScreenSize, p: TapPoint): Boolean {
        if (size.width <= 0 || size.height <= 0) return false
        if (p.x <= 0 || p.y <= 0 || p.x >= size.width || p.y >= size.height) return false
        if (p.y < size.height * 0.55f) return false
        return true
    }
}
