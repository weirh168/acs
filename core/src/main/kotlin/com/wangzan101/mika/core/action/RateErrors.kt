package com.wangzan101.mika.core.action

/** P3:把工具结果里的错误分成三类,按不同策略处理(手册第 5 章)。 */
object RateErrors {
    enum class Kind {
        /** 配额用尽(如 45009):停发,等窗口重置,不要重试。 */
        QUOTA,
        /** 频率过快(45011 / FREQ_LIMIT / 操作频繁):指数退避后重试。 */
        FREQ,
        /** 参数错误(手册:退款错误桶只有 6 QPS):先修参数,绝不重试。 */
        PARAM,
    }

    private val quotaCodes = listOf("45009", "quota", "daily_limit", "daily quota", "limit_exceeded", "配额")
    private val quotaWords = listOf("今日", "已达上限", "次数已用完", "超过限制", "额度")
    private val freqCodes = listOf("45011", "freq_limit", "2118110", "14010", "too_many_requests", "too many requests", "rate_limit")
    private val freqWords = listOf("操作频繁", "访问过于频繁", "稍后再试", "请稍后重试", "频率", "限流", "too frequent")
    private val paramCodes = listOf("invalid", "param", "missing", "bad_request", "bad request", "参数")

    fun classify(errorText: String): Kind? {
        val t = errorText.lowercase()
        if (quotaCodes.any { it in t } || quotaWords.any { it in t }) return Kind.QUOTA
        if (freqCodes.any { it in t } || freqWords.any { it in t }) return Kind.FREQ
        if (paramCodes.any { it in t }) return Kind.PARAM
        return null
    }

    /** 指数退避:1s / 2s / 4s / 8s,最多 8 秒。 */
    fun backoffMs(attempt: Int): Long {
        val base = 1_000L shl (attempt.coerceIn(0, 3))
        return base.coerceAtMost(8_000L)
    }
}
