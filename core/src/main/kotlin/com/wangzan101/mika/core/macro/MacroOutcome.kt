package com.wangzan101.mika.core.macro

/**
 * 回放的**终局校验**：跑完所有步骤之后，屏幕是不是真的变成了录制时那一屏。
 *
 * ## 为什么需要它
 *
 * 逐步校验只回答「这一步的动作发出去了吗」，不回答「整件事做成了吗」。
 * 仓库里已经在注释里记过一次事故：
 *
 * > 第二次回放 33 步「全部成功」，实际上是一次盲点打开了「发布」编辑页。
 *
 * 33 步都"成功"，结果完全不是要的东西。步骤级校验永远抓不到这种——
 * 因为每一步单独看都没错，错的是**整体落点**。
 *
 * 所以录制时把终局那屏的稳定文字记下来（[Macro.endLabels]），
 * 回放结束后比对：对得上才算做到，对不上就明说缺什么，而不是报"完成"。
 *
 * ## 为什么用文字指纹而不是截图
 *
 * 截图对比对分辨率、暗色模式、字体缩放、动态内容（时间、消息数）都敏感，
 * 误报率高到没法用。文字指纹只取短标签，噪声小，而且失败时能直接说清
 * 「缺『发送』『确认』」，人看得懂、模型也能据此改。
 */
object MacroOutcome {

    /** 一屏最多记多少个标签。太多会让"命中一半"变得太容易。 */
    const val MAX_LABELS = 8

    /** 单个标签的最大长度：超过的多半是正文段落，不适合当指纹。 */
    private const val MAX_LABEL_LEN = 12

    enum class Verdict {
        /** 没有录制终局指纹（旧录像），无从判断，按老行为放过。 */
        UNKNOWN,

        /** 命中够多，认为到了预期界面。 */
        PASS,

        /** 命中了但不够多：放过，但要留痕。 */
        WEAK,

        /** 基本没命中：跑完了但没到预期。 */
        FAIL,
    }

    data class Report(
        val verdict: Verdict,
        val expected: List<String>,
        val seen: List<String>,
        val matched: List<String>,
        val missing: List<String>,
    ) {
        /** 给人看的一句话。 */
        fun summary(): String = when (verdict) {
            Verdict.UNKNOWN -> "没有录制终局指纹，未校验"
            Verdict.PASS -> "到预期界面了（命中 ${matched.size}/${expected.size}）"
            Verdict.WEAK -> "勉强算到（命中 ${matched.size}/${expected.size}），但缺：${missing.joinToString("、")}"
            Verdict.FAIL -> "跑完了但没到预期界面，缺：${missing.joinToString("、")}"
        }
    }

    /**
     * 归一化一屏的标签：去空白、去重、丢掉太长的和纯数字/时间的噪声。
     * 顺序保留（先出现的更有辨识度），最多留 [MAX_LABELS] 个。
     */
    fun normalize(raw: List<String?>): List<String> {
        val out = LinkedHashSet<String>()
        for (item in raw) {
            val s = item?.trim()?.replace(Regex("\\s+"), " ") ?: continue
            if (s.isEmpty() || s.length > MAX_LABEL_LEN) continue
            if (isNoise(s)) continue
            out += s
            if (out.size >= MAX_LABELS) break
        }
        return out.toList()
    }

    /** 纯数字、纯标点、日期时间这类每屏都变的东西，当成指纹只会误报。 */
    private fun isNoise(s: String): Boolean {
        // 没有文字（纯数字/符号）。CJK 区段单独判：Char 上没有 ICU 的 isIdeographic
        val hasLetter = s.any { it.isLetter() || it.code in 0x3400..0x9FFF || it.code in 0xF900..0xFAFF }
        if (!hasLetter) return true
        if (s.matches(Regex("^[0-9:：/\\-.年月日时分秒 ]+$"))) return true
        return false
    }

    /**
     * 比对终局。
     *
     * - 录制时没指纹 → UNKNOWN（向后兼容，旧录像照常跑）
     * - 命中 ≥ 一半且 ≥ 2 个 → PASS
     * - 命中 ≥ 1 → WEAK（可能是同一个 App 的相似页，放行但留痕）
     * - 一个都没命中 → FAIL
     */
    fun compare(expectedRaw: List<String>, seenRaw: List<String>): Report {
        val expected = normalize(expectedRaw)
        val seen = normalize(seenRaw)
        if (expected.isEmpty()) {
            return Report(Verdict.UNKNOWN, expected, seen, emptyList(), emptyList())
        }
        val seenSet = seen.toSet()
        val matched = expected.filter { seenSet.contains(it) }
        val missing = expected.filterNot { seenSet.contains(it) }
        val verdict = when {
            matched.size >= 2 && matched.size * 2 >= expected.size -> Verdict.PASS
            matched.isNotEmpty() -> Verdict.WEAK
            else -> Verdict.FAIL
        }
        return Report(verdict, expected, seen, matched, missing)
    }
}
