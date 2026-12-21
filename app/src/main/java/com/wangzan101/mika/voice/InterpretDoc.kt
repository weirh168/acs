package com.wangzan101.mika.voice

/**
 * 对话记录的纯逻辑：把段落变成一行行文字、再拼成"整理成文档"的提示词。
 *
 * 抽出来是为了能单测——运行时那个 object 里有 SharedPreferences、协程、麦克风，
 * 测不了；这里的输入输出都是字符串，可以直接钉死行为。
 */
object InterpretDoc {

    /**
     * 一段记录一行，形如「说话人 1：原文 → 译文」。
     *
     * 规则：
     * - 原文/译文都去掉首尾空白；
     * - 两边都空的段落跳过（模型偶尔会吐空段）；
     * - 只有一个说话人时不写"说话人 N"，避免满屏都是"说话人 1"。
     */
    fun lines(
        segments: List<Triple<String, String, Int?>>,
    ): List<String> {
        val speakers = segments.mapNotNull { it.third }.filter { it > 0 }.toSet()
        val multi = speakers.size > 1
        return segments.mapNotNull { (source, target, speaker) ->
            val s = source.trim()
            val t = target.trim()
            if (s.isEmpty() && t.isEmpty()) return@mapNotNull null
            val who = if (multi) speaker?.takeIf { it > 0 }?.let { "说话人 $it：" }.orEmpty() else ""
            when {
                s.isEmpty() -> who + t
                t.isEmpty() || s == t -> who + s
                else -> who + s + " → " + t
            }
        }
    }

    /** 整理文档的提示词。记录为空时返回空串，调用方据此提示"先说话"。 */
    fun prompt(body: String): String {
        val text = body.trim()
        if (text.isEmpty()) return ""
        return """
            把下面这段实时同传记录整理成一份能直接用的文档：
            1. 开头 3-5 行摘要；
            2. 再按话题分段，每段列要点；
            3. 单独列出「待办 / 决定 / 提到的数字」；
            4. 最后附「原话摘录」：关键几句照抄原文并给译文。
            记录里「原文 → 译文」是同一句话的两个语言，多说话人时前面带「说话人 N：」。
            整理完存成 Markdown 文件，放到手机的文档目录。

            <记录>
            $text
            </记录>
        """.trimIndent()
    }

    /** 落盘的原始记录（模型整理前先存一份，保证"至少有一份文件"）。 */
    fun markdownFile(stamp: String, targetLang: String, lines: List<String>): String {
        val head = buildString {
            appendLine("# 同传记录 $stamp")
            appendLine()
            appendLine("- 目标语言：$targetLang")
            appendLine("- 段数：${lines.size}")
            appendLine()
            appendLine("---")
        }
        return head + "\n" + lines.joinToString("\n")
    }
}
