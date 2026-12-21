package com.wangzan101.mika.core.macro

/**
 * 控件文案的**宽松匹配**：录制时叫「发送」，回放时它可能变成「发 送」「发送 」
 * 「ＡＢＣ」「abc」——这些是同一个按钮，不该因为排版或全半角差异就判"找不到"。
 *
 * 失败样本库里这类原因占大头：不是流程变了，是**文案的写法变了**。
 * 所以匹配放宽到"忽略空白 / 忽略大小写 / 全角折半角"，但仍然要求**去掉这些差异后完全相等**
 * ——不做到模糊相似，避免把「发送」匹配成「发送图片」。
 */
object MacroLabelMatcher {

    /** 归一化：去所有空白、全角转半角、小写。 */
    fun fold(raw: String?): String {
        val s = raw?.trim() ?: return ""
        val sb = StringBuilder(s.length)
        for (c in s) {
            when {
                c.isWhitespace() -> Unit // 空白直接丢掉：App 里常写成「发 送」
                c.code == 0x3000 -> Unit // 全角空格
                c.code in 0xFF01..0xFF5E -> sb.append((c.code - 0xFEE0).toChar()) // 全角 ASCII
                else -> sb.append(c)
            }
        }
        return sb.toString().lowercase()
    }

    /**
     * 是否同一个控件。
     *
     * 先比原文（快、也是主流情况），再比归一化后的完全相等。
     * 不做前后缀/包含判断：那是回放器自己的"短标签包含"策略，不适合放在这里放大范围。
     */
    fun same(expected: String?, candidate: String?): Boolean {
        val a = expected?.trim().orEmpty()
        val b = candidate?.trim().orEmpty()
        if (a.isEmpty() || b.isEmpty()) return false
        if (a == b) return true
        return fold(a) == fold(b) && fold(a).isNotEmpty()
    }

    /**
     * 给"找不到控件"时用的候选写法。顺序即尝试顺序：
     * 原文 → 去空白 → 原有的短标签包含（由调用方处理）。
     */
    fun variants(label: String): List<String> {
        val out = LinkedHashSet<String>()
        val raw = label.trim()
        if (raw.isEmpty()) return emptyList()
        out += raw
        val folded = fold(raw)
        if (folded.isNotEmpty()) out += folded
        return out.toList()
    }
}
