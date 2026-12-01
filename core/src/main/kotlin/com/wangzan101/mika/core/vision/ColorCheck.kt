package com.wangzan101.mika.core.vision

/**
 * 颜色语义校验:话里点了颜色(红/橙/黄/绿/青/蓝/紫/黑/白/灰)时,用框内像素的色相/明度判断
 * 模型框的那块是不是这个颜色。语义型目标(「最粗的黄色道路」)光靠模型容易框到旁边的图标,
 * 这一步把明显不符的框挡下来。
 */
internal object ColorCheck {
    private val WORDS = listOf(
        "橙红" to "orange", "橙" to "orange", "黄" to "yellow", "绿" to "green",
        "青" to "cyan", "蓝" to "blue", "紫" to "purple", "红" to "red",
        "黑" to "black", "白" to "white", "灰" to "gray",
    )

    /** 话里点的颜色;没点或只提到「彩色」这类时为 null。 */
    fun expected(target: String): String? = WORDS.firstOrNull { target.contains(it.first) }?.second

    /** 框内至少 [ratio] 的像素符合这个颜色才算对上。 */
    fun matches(pixels: IntArray, width: Int, height: Int, box: IntArray, color: String, ratio: Double = 0.35): Boolean {
        if (width <= 0 || height <= 0 || pixels.isEmpty()) return true
        val x1 = (box[0] * width / 999).coerceIn(0, width - 1)
        val x2 = (box[2] * width / 999).coerceIn(0, width - 1)
        val y1 = (box[1] * height / 999).coerceIn(0, height - 1)
        val y2 = (box[3] * height / 999).coerceIn(0, height - 1)
        if (x2 <= x1 || y2 <= y1) return false
        var hit = 0
        var all = 0
        var y = y1
        while (y <= y2) {
            var x = x1
            while (x <= x2) {
                val c = pixels[y * width + x]
                val r = (c shr 16) and 0xFF
                val g = (c shr 8) and 0xFF
                val b = c and 0xFF
                all++
                if (fits(r, g, b, color)) hit++
                x += 2
            }
            y += 2
        }
        return all > 0 && hit.toDouble() / all >= ratio
    }

    private fun fits(r: Int, g: Int, b: Int, color: String): Boolean {
        val max = maxOf(r, g, b).toFloat()
        val min = minOf(r, g, b).toFloat()
        val v = max / 255f
        val s = if (max <= 0f) 0f else (max - min) / max
        var h = when (max) {
            r.toFloat() -> (60f * ((g - b) / (max - min)) + 360f) % 360f
            g.toFloat() -> 60f * ((b - r) / (max - min)) + 120f
            else -> 60f * ((r - g) / (max - min)) + 240f
        }
        if (max == min) h = 0f
        return when (color) {
            "red" -> (h < 16f || h > 344f) && s > 0.35f && v > 0.25f
            "orange" -> h in 16f..45f && s > 0.45f && v > 0.45f
            "yellow" -> h in 45f..70f && s > 0.45f && v > 0.55f
            "green" -> h in 70f..170f && s > 0.25f && v > 0.2f
            "cyan" -> h in 170f..200f && s > 0.25f
            "blue" -> h in 195f..260f && s > 0.25f && v > 0.35f
            "purple" -> h in 260f..320f && s > 0.25f
            "black" -> v < 0.18f
            "white" -> s < 0.12f && v > 0.86f
            "gray" -> s < 0.16f && v in 0.2f..0.86f
            else -> true
        }
    }
}
