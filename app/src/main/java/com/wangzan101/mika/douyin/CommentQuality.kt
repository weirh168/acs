package com.wangzan101.mika.douyin

/**
 * 评论质量闸:判断一条评论有没有"料",以及整条视频的评论值不值得拿去挖选题。
 *
 * 为什么需要:实测一条 1847 条评论的古建视频,采回 100 条里
 * 六成是「图一图二秒跟」「我就纯帮你们点」这类互赞,两成是纯表情,
 * 真正有信息量的只有一成多。不先筛掉,后面聚类就是在给噪声找主题。
 *
 * 判据(三者都要满足):
 * 1. 去掉表情码(抖音把表情写成 [赞][爱心])后,正文仍有 ≥6 个字;
 * 2. 不是纯表情;
 * 3. 不含互赞/求赞类关键词。
 */
object CommentQuality {

    /** 互赞、求赞、刷互动的典型话术。 */
    private val HYPE = listOf(
        "互赞", "互关", "互粉", "回赞", "回访", "求赞", "求回", "秒跟", "秒回",
        "纯点", "纯帮", "帮你们点", "图一", "图二", "图三", "扣一", "扣1",
        "路评", "求路评", "一起点", "连赞", "点个赞呗",
    )

    /** 抖音表情码形如 [赞] [爱心] [玫瑰] [比心]。 */
    private val EMOJI = Regex("\\[[^\\]]{1,6}\\]")

    /** 去掉表情码和空白后的正文。 */
    fun plain(text: String): String = EMOJI.replace(text, "").replace(Regex("\\s+"), "").trim()

    /** 这条评论有没有信息量。 */
    fun isMeaningful(text: String): Boolean {
        val body = plain(text)
        if (body.length < 6) return false
        // 互赞话术:正文里出现就算没料
        if (HYPE.any { body.contains(it) }) return false
        // 只剩标点符号的也排除
        if (body.none { it.isLetterOrDigit() || it in '一'..'龥' }) return false
        return true
    }

    data class Report(
        val total: Int,
        val meaningful: Int,
        val ratio: Double,
        /** 低于这个比例就认为这条视频的评论没有挖掘价值。 */
        val low: Boolean,
        val hint: String,
    )

    const val MIN_RATIO = 0.25

    fun report(texts: List<String>): Report {
        val total = texts.size
        if (total == 0) {
            return Report(0, 0, 0.0, true, "没采到评论")
        }
        val good = texts.count { isMeaningful(it) }
        val ratio = good.toDouble() / total
        val low = ratio < MIN_RATIO
        val pct = kotlin.math.round(ratio * 100).toInt()
        val hint = if (low) {
            "有效评论 " + good + "/" + total + "(" + pct + "%),低于 " + (MIN_RATIO * 100).toInt() +
                "% —— 这条评论没料,换一条再采(优先挑评论区有具体讨论的视频,不是播放量最高的)"
        } else {
            "有效评论 " + good + "/" + total + "(" + pct + "%),可以挖"
        }
        return Report(total, good, ratio, low, hint)
    }
}
