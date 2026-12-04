package com.wangzan101.mika.macro

import android.graphics.Path
import com.wangzan101.mika.cap.phone.a11y.ScreenAccessibility
import com.wangzan101.mika.core.macro.Macro
import com.wangzan101.mika.core.macro.MacroAction
import kotlinx.coroutines.delay

/**
 * 原样重放人手录制:按录制时的坐标点按、按录制时的节奏等待。
 *
 * 「像人」的关键是节奏和落点:每步之间按录制时的间隔等,点击按住几十毫秒再抬,
 * 滑动用录制时的时长。不做随机抖动——用户要的是「完全复制」。
 */
object MacroReplayer {

    data class Result(val ok: Boolean, val done: Int, val total: Int, val failure: String? = null)

    suspend fun run(
        a11y: ScreenAccessibility,
        macro: Macro,
        screenW: Int,
        screenH: Int,
        displayId: Int = 0,
    ): Result {
        val scaled = macro.scaledTo(screenW, screenH)
        var done = 0
        for (action in scaled.actions) {
            // 人手节奏:先等再动
            if (action.delayMs > 0) delay(action.delayMs)
            val ok = when (action.kind) {
                "tap" -> a11y.taps(displayId, action.x.toFloat(), action.y.toFloat(), 1, action.holdMs.coerceAtLeast(40), 0)
                "longTap" -> a11y.taps(displayId, action.x.toFloat(), action.y.toFloat(), 1, action.holdMs.coerceAtLeast(500), 0)
                "swipe" -> runCatching {
                    val path = Path().apply {
                        moveTo(action.x.toFloat(), action.y.toFloat())
                        lineTo(action.x2.toFloat(), action.y2.toFloat())
                    }
                    a11y.gesture(displayId, path, action.holdMs.coerceAtLeast(120))
                }.getOrDefault(false)
                "type" -> typeText(a11y, action.text)
                "back" -> runCatching { a11y.performGlobalAction(android.accessibilityservice.AccessibilityService.GLOBAL_ACTION_BACK) }.getOrDefault(false)
                "wait" -> true
                else -> true
            }
            if (!ok) return Result(false, done, scaled.actions.size, "第 ${done + 1} 步没做成（${scaled.describe(action)}）")
            done++
        }
        return Result(true, done, scaled.actions.size)
    }

    /** 输入:找当前聚焦的输入框,直接 SET_TEXT;找不到就当成没做成。 */
    private fun typeText(a11y: ScreenAccessibility, text: String?): Boolean {
        if (text.isNullOrEmpty()) return true
        val root = runCatching { a11y.rootInActiveWindow }.getOrNull() ?: return false
        val node = runCatching { root.findFocus(android.view.accessibility.AccessibilityNodeInfo.FOCUS_INPUT) }.getOrNull()
            ?: root
        return runCatching {
            val args = android.os.Bundle().apply {
                putCharSequence(android.view.accessibility.AccessibilityNodeInfo.ACTION_ARGUMENT_SET_TEXT_CHARSEQUENCE, text)
            }
            node.performAction(android.view.accessibility.AccessibilityNodeInfo.ACTION_SET_TEXT, args)
        }.getOrDefault(false)
    }
}
