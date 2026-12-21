package com.wangzan101.mika.core.action

import kotlin.math.max
import kotlin.math.min

/**
 * 限流防护:按 App + 动作类型的令牌桶、日配额、风控冷却、账号健康度、会话预算,以及 AIMD 自适应速率。
 * 状态落盘(pacing.json),App 重启延续;等待用 [HumanRhythm] 的对数正态停顿。
 */
object PacingBudget {
    enum class Kind { READ, WRITE, OUTWARD }

    sealed interface Verdict {
        data object Ok : Verdict
        data class Wait(val ms: Long) : Verdict
        data class Deny(val reason: String) : Verdict
    }

    var load: (() -> String?)? = null
    var save: ((String) -> Unit)? = null

    /**
     * 单测里默认不限速(没接落盘),避免**测试之间的令牌桶/日配额互相污染**。
     * 需要验证限速行为的测试显式打开(见 PacingBudgetTest/StrictPacingTest)。
     */
    var enforceWithoutStorage: Boolean = false

    private fun active(): Boolean = load != null || save != null || enforceWithoutStorage

    private const val SESSION_MS = 20 * 60_000L
    private const val SESSION_ACTIONS = 120
    private val COOL_MS = longArrayOf(0L, 3_600_000L, 4 * 3_600_000L, 24 * 3_600_000L)

    private class Bucket(
        var tokens: Double = 0.0,
        var last: Long = 0L,
        var day: Long = 0L,
        var writesToday: Int = 0,
        var outwardToday: Int = 0,
        var factor: Double = 1.0,
        var cooldownUntil: Long = 0L,
        var coolTier: Int = 0,
        var okCount: Int = 0,
        var riskCount: Int = 0,
        var freqCount: Int = 0,
        var quotaCount: Int = 0,
        var sessionStart: Long = 0L,
        var sessionActions: Int = 0,
        var lastRecover: Long = 0L,
    )

    private data class Rule(val writePerMinute: Double, val burst: Double, val writesPerDay: Int, val outwardPerDay: Int)

    /**
     * 风控严格的 App:规则写死、由代码保证,不读设置、不允许放宽。
     * 微信/支付宝/小红书/抖音的对外动作每天 1 次,写动作 2 次/分钟(小红书/抖音 1 次/分钟)。
     */
    val STRICT_PACKAGES = setOf(
        "com.tencent.mm",
        "com.eg.android.AlipayGphone",
        "com.xingin.xhs",
        "com.ss.android.ugc.aweme",
    )

    fun isStrict(pkg: String?): Boolean = pkg != null && STRICT_PACKAGES.any { pkg.startsWith(it) }

    private val strictRules = listOf(
        "com.tencent.mm" to Rule(2.0, 1.0, 8, 1),
        "com.eg.android.AlipayGphone" to Rule(2.0, 1.0, 6, 1),
        "com.xingin.xhs" to Rule(1.0, 1.0, 5, 1),
        "com.ss.android.ugc.aweme" to Rule(1.0, 1.0, 5, 1),
    )

    private val strictCool = longArrayOf(0L, 4 * 3_600_000L, 24 * 3_600_000L, 72 * 3_600_000L)

    private val rules = listOf(
        "com.tencent.mm" to Rule(6.0, 2.0, 20, 3),
        "com.eg.android.AlipayGphone" to Rule(5.0, 2.0, 15, 2),
        "com.xingin.xhs" to Rule(2.0, 1.0, 15, 3),
        "com.ss.android.ugc.aweme" to Rule(2.0, 1.0, 15, 3),
    )

    // 非消息/支付类 App(设置、地图、系统界面)不做日配额限制:它们没有平台额度,只有节流意义
    private val fallback = Rule(60.0, 5.0, 100_000, 1_000)
    private val buckets = HashMap<String, MutableBucketHolder>()
    private var loaded = false

    private class MutableBucketHolder(val b: Bucket)

    private fun ruleFor(pkg: String): Rule =
        if (isStrict(pkg)) strictRules.firstOrNull { pkg.startsWith(it.first) }?.second ?: strictRules.first().second
        else rules.firstOrNull { pkg.startsWith(it.first) }?.second ?: fallback
    private fun key(pkg: String, kind: Kind) = pkg + "|" + kind.name
    private fun dayOf(now: Long): Long = now / 86_400_000L

    private fun ensureLoaded() {
        if (loaded) return
        loaded = true
        val text = runCatching { load?.invoke() }.getOrNull() ?: return
        text.lineSequence().filter { it.isNotBlank() }.forEach { line ->
            val f = line.split('|')
            if (f.size >= 6) {
                buckets[f[0]] = MutableBucketHolder(
                    Bucket(
                        tokens = f[1].toDoubleOrNull() ?: 0.0,
                        last = f[2].toLongOrNull() ?: 0L,
                        day = f[3].toLongOrNull() ?: 0L,
                        writesToday = f[4].toIntOrNull() ?: 0,
                        outwardToday = f[5].toIntOrNull() ?: 0,
                        factor = f.getOrNull(6)?.toDoubleOrNull() ?: 1.0,
                        cooldownUntil = f.getOrNull(7)?.toLongOrNull() ?: 0L,
                        coolTier = f.getOrNull(8)?.toIntOrNull() ?: 0,
                        okCount = f.getOrNull(9)?.toIntOrNull() ?: 0,
                        riskCount = f.getOrNull(10)?.toIntOrNull() ?: 0,
                        freqCount = f.getOrNull(11)?.toIntOrNull() ?: 0,
                        quotaCount = f.getOrNull(12)?.toIntOrNull() ?: 0,
                        sessionStart = f.getOrNull(13)?.toLongOrNull() ?: 0L,
                        sessionActions = f.getOrNull(14)?.toIntOrNull() ?: 0,
                        lastRecover = f.getOrNull(15)?.toLongOrNull() ?: 0L,
                    ),
                )
            }
        }
    }

    private fun persist() {
        val body = buckets.entries.joinToString("\n") { (k, h) ->
            val b = h.b
            listOf(
                k, b.tokens, b.last, b.day, b.writesToday, b.outwardToday, b.factor, b.cooldownUntil,
                b.coolTier, b.okCount, b.riskCount, b.freqCount, b.quotaCount, b.sessionStart,
                b.sessionActions, b.lastRecover,
            ).joinToString("|")
        }
        runCatching { save?.invoke(body) }
    }

    private fun bucket(pkg: String, kind: Kind, now: Long): Bucket {
        val rule = ruleFor(pkg)
        return buckets.getOrPut(key(pkg, kind)) {
            MutableBucketHolder(Bucket(tokens = rule.burst, last = now, day = dayOf(now), sessionStart = now))
        }.b
    }

    /** 账号健康度(0..1):成功/(成功+风控+频率+配额),样本少于 5 次时按 1 算。 */
    fun health(pkg: String): Double {
        ensureLoaded()
        val b = buckets[key(pkg, Kind.WRITE)]?.b ?: return 1.0
        val ok = b.okCount
        val bad = b.riskCount + b.freqCount + b.quotaCount
        if (ok + bad < 5) return 1.0
        return ok.toDouble() / (ok + bad).toDouble()
    }

    fun cooldownLeftMs(pkg: String, now: Long = System.currentTimeMillis()): Long {
        ensureLoaded()
        val b = buckets[key(pkg, Kind.WRITE)]?.b ?: return 0L
        return (b.cooldownUntil - now).coerceAtLeast(0L)
    }

    fun acquire(pkg: String?, kind: Kind, now: Long = System.currentTimeMillis()): Verdict {
        if (kind == Kind.READ || pkg.isNullOrBlank()) return Verdict.Ok
        if (!active()) return Verdict.Ok
        ensureLoaded()
        val b = bucket(pkg, kind, now)
        val rule = ruleFor(pkg)
        val today = dayOf(now)
        if (b.day != today) { b.day = today; b.writesToday = 0; b.outwardToday = 0 }
        if (now - b.sessionStart > SESSION_MS) { b.sessionStart = now; b.sessionActions = 0 }

        if (now < b.cooldownUntil) {
            val mins = ((b.cooldownUntil - now) / 60_000L) + 1L
            return Verdict.Deny("这个 App 还在风控冷却中(还剩 " + mins + " 分钟),不做对外/写操作。")
        }
        if (health(pkg) < 0.6) {
            return Verdict.Deny("这个 App 的账号健康度偏低(" + String.format(java.util.Locale.ROOT, "%.0f", health(pkg) * 100) + "%),先只读观察一段时间。")
        }
        val sessionCap = if (isStrict(pkg)) 60 else SESSION_ACTIONS
        if (b.sessionActions >= sessionCap) {
            return Verdict.Deny("本次会话的动作已经太多(" + b.sessionActions + "),先停下,过一段时间再做。")
        }
        if (kind == Kind.WRITE && b.writesToday >= rule.writesPerDay) {
            return Verdict.Deny("这个 App 今天的写入次数已达到自保护上限(" + rule.writesPerDay + " 次),明天再做。")
        }
        if (kind == Kind.OUTWARD && b.outwardToday >= rule.outwardPerDay) {
            return Verdict.Deny("这个 App 今天的对外动作已达到自保护上限(" + rule.outwardPerDay + " 次),不要继续。")
        }

        // 严格 App 的 AIMD 恢复上限压到 0.6:再成功也不会回到"能用满额度"的速度
        val effectiveFactor = if (isStrict(pkg)) min(b.factor, 0.6) else b.factor
        val ratePerMs = rule.writePerMinute * effectiveFactor / 60_000.0
        val elapsed = max(0L, now - b.last).toDouble()
        b.tokens = min(rule.burst, b.tokens + elapsed * ratePerMs)
        b.last = now
        if (b.tokens < 1.0) {
            val needMs = ((1.0 - b.tokens) / ratePerMs).toLong().coerceAtLeast(400L)
            persist()
            return Verdict.Wait(HumanRhythm.pauseMs(needMs, strict = isStrict(pkg)))
        }
        b.tokens -= 1.0
        b.sessionActions++
        if (kind == Kind.WRITE) b.writesToday++
        if (kind == Kind.OUTWARD) b.outwardToday++
        persist()
        return Verdict.Ok
    }

    /** 成功一次:记健康度,并让 AIMD 速率缓慢恢复(每分钟最多 +5%)。 */
    fun onSuccess(pkg: String?, now: Long = System.currentTimeMillis()) {
        if (pkg.isNullOrBlank()) return
        ensureLoaded()
        val b = bucket(pkg, Kind.WRITE, now)
        b.okCount++
        if (now - b.lastRecover > 60_000L) {
            b.lastRecover = now
            val cap = if (isStrict(pkg)) 0.6 else 1.0
            b.factor = min(cap, b.factor + 0.05)
        }
        persist()
    }

    /** 命中风控信号:冷却 1 小时 → 4 小时 → 24 小时逐级加码。 */
    fun onRisk(pkg: String?, now: Long = System.currentTimeMillis()) {
        if (pkg.isNullOrBlank()) return
        ensureLoaded()
        val strict = isStrict(pkg)
        val table = if (strict) strictCool else COOL_MS
        for (kind in Kind.values()) {
            val b = bucket(pkg, kind, now)
            b.riskCount++
            b.coolTier = min(3, if (strict) max(1, b.coolTier + 1) else b.coolTier + 1)
            b.cooldownUntil = max(b.cooldownUntil, now + table[b.coolTier])
            b.factor = max(0.1, b.factor * 0.5)
        }
        persist()
    }

    /** 报错:频率类降速一半(AIMD),配额类冷却 1 小时。 */
    fun onError(pkg: String?, rate: RateErrors.Kind?, now: Long = System.currentTimeMillis()) {
        if (pkg.isNullOrBlank() || rate == null) return
        ensureLoaded()
        when (rate) {
            RateErrors.Kind.FREQ -> {
                val b = bucket(pkg, Kind.WRITE, now)
                b.freqCount++
                b.factor = max(0.1, b.factor * 0.5)
            }
            RateErrors.Kind.QUOTA -> {
                val b = bucket(pkg, Kind.WRITE, now)
                b.quotaCount++
                val strict = isStrict(pkg)
                val table = if (strict) strictCool else COOL_MS
                b.coolTier = min(3, if (strict) max(1, b.coolTier + 1) else b.coolTier + 1)
                b.cooldownUntil = max(b.cooldownUntil, now + table[b.coolTier])
            }
            RateErrors.Kind.PARAM -> Unit
        }
        persist()
    }

    fun factor(pkg: String): Double {
        ensureLoaded()
        return buckets[key(pkg, Kind.WRITE)]?.b?.factor ?: 1.0
    }

    fun reset() { buckets.clear(); loaded = false }
}