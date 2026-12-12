package com.wangzan101.mika.core.macro

import kotlinx.serialization.Serializable

/**
 * 一次**人手操作**被抄下来的样子:点哪里、滑多远、输什么、以及两次动作之间隔了多久。
 *
 * 和经验路线不同,这里记的是坐标和时间,不是「点了哪个控件」——被限流的 App(微信这类)
 * 常常对无障碍只暴露一个空节点,按控件认根本对不上,只有按人手按下的位置和节奏才复制得像。
 */
@Serializable
data class MacroAction(
    /** tap / longTap / swipe / type / back / wait */
    val kind: String,
    val x: Int = 0,
    val y: Int = 0,
    val x2: Int = 0,
    val y2: Int = 0,
    /** 按下时长;滑动的时长也记在这里(人滑得慢就滑得慢)。 */
    val holdMs: Long = 0,
    /** type 用的文字;密码类内容录制时就不落盘,这里是空的。 */
    val text: String? = null,
    /** 与上一步之间的人手间隔。 */
    val delayMs: Long = 0,
    /** 当时前台是谁:回放前用来判断还在不在同一个 App。 */
    val pkg: String? = null,
    /** 供界面显示:「确定」「发送」这类;没有就用坐标。 */
    val label: String? = null,
    /**
     * 滑动时页面实际滚动的像素(由系统滚动事件累计而来)。
     * 无障碍拿不到手指走了多远,但滚动量能反映"这一下大概划了多长",回放时按它取距离更像人。
     */
    val scrollPx: Int = 0,
)

/**
 * 一段完整的、可原样重放的人手操作。
 *
 * [width]/[height] 是录制时的屏幕尺寸:回放时按比例换算坐标,换分辨率也不会点偏。
 */
@Serializable
data class Macro(
    val id: String,
    val name: String,
    val packageName: String,
    val width: Int,
    val height: Int,
    val actions: List<MacroAction> = emptyList(),
    val createdAt: Long = 0L,
    val lastUsedMs: Long = 0L,
    val runs: Int = 0,
    val misses: Int = 0,
    /**
     * 录制结束时那一屏的稳定文字（见 [MacroOutcome]）。
     * 回放跑完后拿它比对，防止"33 步全部成功、结果打开的是另一个页面"。
     * 旧录像没有这一项，留空即可，回放时按"无从校验"处理。
     */
    val endLabels: List<String> = emptyList(),
) {
    /** 屏幕尺寸变了就按比例换算;同尺寸原样返回。 */
    fun scaledTo(w: Int, h: Int): Macro {
        if (w <= 0 || h <= 0 || width <= 0 || height <= 0 || (w == width && h == height)) return this
        val sx = w.toFloat() / width
        val sy = h.toFloat() / height
        return copy(
            width = w,
            height = h,
            actions = actions.map {
                it.copy(
                    x = (it.x * sx).toInt(),
                    y = (it.y * sy).toInt(),
                    x2 = (it.x2 * sx).toInt(),
                    y2 = (it.y2 * sy).toInt(),
                )
            },
        )
    }

    /** 一步人话,给界面和模型用。 */
    fun describe(a: MacroAction): String = when (a.kind) {
        "tap" -> "点按" + (a.label?.let { "『$it』" } ?: "(${a.x},${a.y})")
        "longTap" -> "长按" + (a.label?.let { "『$it』" } ?: "(${a.x},${a.y})")
        "swipe" -> "从(${a.x},${a.y})滑到(${a.x2},${a.y2})" +
            (if (a.scrollPx > 0) "（滚 ${a.scrollPx}px）" else "")
        "type" -> "输入" + (a.text?.let { "『$it』" } ?: "(未记录)")
        "back" -> "返回"
        "wait" -> "等 ${a.holdMs} 毫秒"
        else -> a.kind
    }
}
