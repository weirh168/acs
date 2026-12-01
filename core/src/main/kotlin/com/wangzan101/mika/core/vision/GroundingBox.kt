package com.wangzan101.mika.core.vision

import kotlin.math.roundToInt

/**
 * 1.71:把接地模型回来的框解析成 0–999 坐标(和 tap 同一坐标系)。
 * 从 [Locator] 里抽出来单独成对象,是为了能在电脑上直接测各种格式(1.56 修的 box 标记、括号框、裸四数、0–1 比例)。
 */
internal object GroundingBox {
    private val BOX_TOKENS = Regex("<\\|(?:box|point)_(?:start|end)\\|>")
    private val BBOX_2D = Regex("\"?bbox_2d\"?\\s*:\\s*\\[\\s*(\\d+(?:\\.\\d+)?)\\s*,\\s*(\\d+(?:\\.\\d+)?)\\s*,\\s*(\\d+(?:\\.\\d+)?)\\s*,\\s*(\\d+(?:\\.\\d+)?)\\s*]")
    private val BARE_BOX = Regex("^\\[\\s*(\\d+(?:\\.\\d+)?)\\s*,\\s*(\\d+(?:\\.\\d+)?)\\s*,\\s*(\\d+(?:\\.\\d+)?)\\s*,\\s*(\\d+(?:\\.\\d+)?)\\s*]$")
    private val PG_BOX = Regex("\\(\\s*(\\d+(?:\\.\\d+)?)\\s*,\\s*(\\d+(?:\\.\\d+)?)\\s*,\\s*(\\d+(?:\\.\\d+)?)\\s*,\\s*(\\d+(?:\\.\\d+)?)\\s*\\)")
    private val PLAIN_BOX = Regex("(?<![\\d.])(\\d+(?:\\.\\d+)?)\\s*,\\s*(\\d+(?:\\.\\d+)?)\\s*,\\s*(\\d+(?:\\.\\d+)?)\\s*,\\s*(\\d+(?:\\.\\d+)?)(?![\\d.])")
    /** 方括号串起来的四数;出现两组以上说明模型给了不止一个框,别猜。 */
    private val FOUR_BRACKET = Regex("\\[\\s*\\d+(?:\\.\\d+)?\\s*,\\s*\\d+(?:\\.\\d+)?\\s*,\\s*\\d+(?:\\.\\d+)?\\s*,\\s*\\d+(?:\\.\\d+)?\\s*]")

    /** 解析不出、或多个框、越界、反着写时为 null。 */
    fun parse(reply: String): IntArray? {
        val t = reply.trim().replace(BOX_TOKENS, " ").removePrefix("```json").removePrefix("```").removeSuffix("```").trim()
        if (t == "null") return null
        if (Regex("bbox_2d").findAll(t).count() > 1) return null
        // 两组方括号四数(如 bbox_2d 之外又给了一个裸框):歧义,不猜
        if (FOUR_BRACKET.findAll(t).count() > 1) return null
        val m = BBOX_2D.find(t) ?: BARE_BOX.find(t) ?: PG_BOX.find(t) ?: PLAIN_BOX.find(t) ?: return null
        var (x1, y1, x2, y2) = m.groupValues.drop(1).map { it.toDouble() }
        if (maxOf(x1, y1, x2, y2) <= 1) { x1 *= 1000; y1 *= 1000; x2 *= 1000; y2 *= 1000 }
        if (minOf(x1, y1) < 0 || maxOf(x1, y1, x2, y2) > 1000 || x2 <= x1 || y2 <= y1) return null
        fun scale(v: Double) = (v * 999 / 1000).roundToInt()
        return intArrayOf(scale(x1), scale(y1), scale(x2), scale(y2))
    }
}
