package com.wangzan101.mika.macro

import com.wangzan101.mika.core.macro.Macro

/**
 * 载入时把一段录制修到「能安全回放」的样子,老数据不用重录。
 *
 * 要修的两类问题是录制器早期版本留下的:
 * 1. 点按落在屏幕外(横向列表的节点一半在屏外,中心算出来是 1620);
 * 2. 滑动从 y=0 或贴着手势条起手——那是「下拉通知栏」「系统返回」的手势,
 *    回放时会打断整个流程。滑动能确定的是方向和节奏,所以统一收到屏幕中段的安全带里。
 */
object MacroSanitizer {

    fun sanitize(macro: Macro): Macro {
        val w = macro.width.takeIf { it > 0 } ?: 1080
        val h = macro.height.takeIf { it > 0 } ?: 2400
        val top = (h * 28 / 100).coerceAtLeast(120)
        val bottom = (h * 72 / 100).coerceAtMost(h - 120)
        var changed = false

        val fixed = macro.actions.map { a ->
            val cx = a.x.coerceIn(0, w - 1)
            val cy = a.y.coerceIn(0, h - 1)
            if (a.kind != "swipe") {
                if (cx != a.x || cy != a.y) {
                    changed = true
                    a.copy(x = cx, y = cy)
                } else {
                    a
                }
            } else {
                val x2 = a.x2.coerceIn(0, w - 1)
                val y2 = a.y2.coerceIn(0, h - 1)
                // 起手或收手贴边:按原方向重画一段安全距离
                val edge = a.y < h * 8 / 100 || a.y > h * 92 / 100 || y2 < h * 8 / 100 || y2 > h * 92 / 100
                if (edge) {
                    changed = true
                    val up = a.y2 < a.y
                    val x = cx.coerceIn(w / 5, w * 4 / 5)
                    if (up) a.copy(x = x, y = bottom, x2 = x, y2 = top) else a.copy(x = x, y = top, x2 = x, y2 = bottom)
                } else if (x2 != a.x2 || y2 != a.y2 || cx != a.x || cy != a.y) {
                    changed = true
                    a.copy(x = cx, y = cy, x2 = x2, y2 = y2)
                } else {
                    a
                }
            }
        }
        return if (changed) macro.copy(actions = fixed) else macro
    }
}
