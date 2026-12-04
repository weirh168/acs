package com.wangzan101.mika.macro

import android.view.accessibility.AccessibilityEvent

/**
 * 回放时量一下「这一步到底滚了多少」。
 *
 * 手势发出去不等于页面真的动了:信息流滑到底、或者页面被一次误点带到了别的界面,
 * 手势照样成功,但后面的坐标就全错位了(实测:第二次回放 33 步「全部成功」,
 * 实际上是一次盲点打开了「发布」编辑页)。
 *
 * 所以每滑一次都拿系统报告的滚动量跟录制时的 scrollPx 比,差太多就停下。
 */
internal object MacroReplayProbe {

    @Volatile
    private var targetPkg: String? = null

    @Volatile
    private var total: Int = 0

    @Volatile
    private var listening = false

    fun begin(packageName: String) {
        targetPkg = packageName
        total = 0
        listening = true
    }

    /** 返回本步累计滚动像素,并停止记录。 */
    fun end(): Int {
        listening = false
        val value = total
        total = 0
        return value
    }

    fun offer(event: AccessibilityEvent) {
        if (!listening) return
        if (event.eventType != AccessibilityEvent.TYPE_VIEW_SCROLLED) return
        if (event.packageName?.toString() != targetPkg) return
        val dy = kotlin.math.abs(event.scrollDeltaY)
        if (dy > 0) total += dy
    }
}
