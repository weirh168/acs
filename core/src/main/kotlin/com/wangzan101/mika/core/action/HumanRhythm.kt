package com.wangzan101.mika.core.action

import kotlin.math.cos
import kotlin.math.exp
import kotlin.math.ln
import kotlin.math.sqrt
import kotlin.random.Random

/**
 * 人类节奏:停顿用对数正态(短停顿多、长停顿少),打字按 1–3 字一组并带间隔。
 * 目的不是拖慢,而是让节奏不像机器(固定间隔本身就是平台的判定信号)。
 *
 * 风控严格的 App(微信/支付宝/小红书/抖音)走 [strict] 版本:停顿更短不了、打字更慢、分组更小。
 */
object HumanRhythm {
    /** 标准正态样本(Box–Muller)。 */
    private fun normal(random: Random): Double {
        val u1 = random.nextDouble().coerceAtLeast(1e-9)
        val u2 = random.nextDouble()
        return sqrt(-2.0 * ln(u1)) * cos(2.0 * Math.PI * u2)
    }

    fun pauseMs(needMs: Long, strict: Boolean = false, random: Random = Random.Default): Long {
        if (needMs <= 0L) return 0L
        val mu = ln(needMs.toDouble())
        val sigma = if (strict) 0.6 else 0.45
        val sample = exp(mu + sigma * normal(random))
        val floor = if (strict) 1_500L else 400L
        return sample.toLong().coerceIn(floor, 180_000L)
    }

    fun typingChunks(text: String, strict: Boolean = false, random: Random = Random.Default): List<String> {
        if (text.isEmpty()) return emptyList()
        val maxGroup = if (strict) 2 else 3
        val out = ArrayList<String>()
        var i = 0
        while (i < text.length) {
            val size = 1 + random.nextInt(maxGroup)
            val end = (i + size).coerceAtMost(text.length)
            out += text.substring(i, end)
            i = end
        }
        return out
    }

    fun typingDelayMs(strict: Boolean = false, random: Random = Random.Default): Long {
        val lo = if (strict) 150L else 80L
        val hi = if (strict) 400L else 250L
        val pause = if (strict) 500L + random.nextLong(600L) else 400L + random.nextLong(500L)
        return if (random.nextDouble() < 0.1) pause else lo + random.nextLong(hi - lo)
    }
}
