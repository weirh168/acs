package com.wangzan101.mika.settings

import android.content.Context

/**
 * 首页「打开」里那几个 App:顺序由用户决定,存在这台手机上。
 *
 * 排序规则(两件事叠在一起):
 * 1. 用户自己的顺序 —— 长按某个 App 会把它挪到后面,换一个上来;
 * 2. 最近常用 —— 用过的按"越近越高、次数加成"往前排,没用过的保持用户顺序。
 *
 * 为什么要第 2 条:固定顺序用久了前面永远是那几个用不上的,真想点的每次都要翻。
 */
object QuickAppsStore {
    private const val FILE = "quick-apps"
    private const val KEY = "order"
    private const val USE_PREFIX = "u:"
    private const val HALF_LIFE_DAYS = 3.0

    /** 默认候选:只列出常见的那几个,装了才显示。 */
    val DEFAULTS = listOf(
        "com.tencent.mm" to "微信",
        "com.xingin.xhs" to "小红书",
        "com.eg.android.AlipayGphone" to "支付宝",
        "com.autonavi.minimap" to "高德",
        "com.ss.android.ugc.aweme" to "抖音",
        "com.tencent.mobileqq" to "QQ",
        "com.taobao.taobao" to "淘宝",
        "com.jingdong.app.mall" to "京东",
        "me.ele" to "饿了么",
        "com.sankuai.meituan" to "美团",
        "com.netease.cloudmusic" to "网易云音乐",
        "tv.danmaku.bili" to "哔哩哔哩",
        "com.zhihu.android" to "知乎",
        "com.larus.nova" to "豆包",
        "com.deepseek.chat" to "DeepSeek",
    )

    private fun prefs(context: Context) = context.getSharedPreferences(FILE, Context.MODE_PRIVATE)

    /** 用户排好的顺序;没存过时是默认顺序。 */
    fun order(context: Context): List<String> {
        val saved = prefs(context).getString(KEY, null)
            ?.split(',')?.filter { it.isNotBlank() }.orEmpty()
        if (saved.isEmpty()) return DEFAULTS.map { it.first }
        // 默认池里有、但用户顺序里漏掉的,补在后面,免得升级后新 App 永远不出现
        return saved + DEFAULTS.map { it.first }.filter { it !in saved }
    }

    /**
     * 长按某个 App:把它挪到队尾,这一格就换成池子里的另一个。
     * 反复长按会不断换新,原来的 App 不会被删掉,只是排到后面。
     */
    fun rotateOut(context: Context, packageName: String) {
        val current = order(context).toMutableList()
        if (current.size < 2) return
        current.remove(packageName)
        prefs(context).edit().putString(KEY, (current + packageName).joinToString(",")).apply()
    }

    /** 用户自己加一个 App:排到最前面,以后就在首页上。 */
    fun pinToFront(context: Context, packageName: String, label: String) {
        extras(context).let { if (label.isNotBlank()) it.edit().putString(packageName, label).apply() }
        val current = order(context).toMutableList()
        current.remove(packageName)
        prefs(context).edit().putString(KEY, (listOf(packageName) + current).joinToString(",")).apply()
    }

    private fun extras(context: Context) = context.getSharedPreferences(FILE + "-labels", Context.MODE_PRIVATE)

    fun labelOf(context: Context, packageName: String): String =
        DEFAULTS.firstOrNull { it.first == packageName }?.second
            ?: extras(context).getString(packageName, null)
            ?: packageName

    // ---- 最近常用 ----

    /**
     * 记一次使用。不用系统"使用情况访问"权限也能有数据,代价是只统计从 ACS 点出去的;
     * 授权了的话 [usageScore] 还会读系统记录,别处打开的也算。
     */
    fun recordUse(context: Context, packageName: String) {
        val now = System.currentTimeMillis()
        val key = USE_PREFIX + packageName
        val count = prefs(context).getString(key, null)
            ?.split('|')?.getOrNull(1)?.toIntOrNull() ?: 0
        prefs(context).edit().putString(key, now.toString() + "|" + (count + 1)).apply()
    }

    /**
     * 一个 App 的常用分:越近越高,次数再加成。
     * 半衰期 3 天 —— 用过的这两三天内靠前,一周不碰基本沉到底,不会永远霸着第一位。
     */
    fun usageScore(context: Context, packageName: String, now: Long = System.currentTimeMillis()): Double {
        var last = 0L
        var count = 0
        prefs(context).getString(USE_PREFIX + packageName, null)?.let { raw ->
            val parts = raw.split('|')
            last = parts.getOrNull(0)?.toLongOrNull() ?: 0L
            count = parts.getOrNull(1)?.toIntOrNull() ?: 0
        }
        // 系统那边的记录(没授权就是空的,不报错也不提示)
        runCatching {
            val usm = context.getSystemService(android.app.usage.UsageStatsManager::class.java) ?: return@runCatching
            val from = now - 30L * 86_400_000L
            usm.queryUsageStats(android.app.usage.UsageStatsManager.INTERVAL_DAILY, from, now)
                ?.firstOrNull { it.packageName == packageName }
                ?.let { s -> if (s.lastTimeUsed > last) last = s.lastTimeUsed }
        }
        if (last <= 0L) return 0.0
        val days = (now - last).coerceAtLeast(0L) / 86_400_000.0
        val recency = Math.pow(0.5, days / HALF_LIFE_DAYS)
        return recency * 1000.0 + count.coerceAtMost(50)
    }

    /**
     * 首页这一格用的顺序:用过的按常用分往前排,没用过的按用户顺序。
     * 排序稳定:分数相同就保持原来的先后,不会每次刷新乱跳。
     */
    /**
     * 预设池之外、"最近用过"的 App:用过一次就进这一行,常用就排前面。
     * 两个来源:我们在首页点过的(不需要权限),以及系统使用记录里靠前的(有权限时)。
     * 只收装着的、有图标的,免得列出一堆打不开的包。
     */
    private fun discovered(context: Context, known: List<String>): List<String> {
        val pm = context.packageManager
        fun usable(pkg: String): Boolean =
            pkg !in known && runCatching { pm.getLaunchIntentForPackage(pkg) != null }.getOrDefault(false)

        val fromOurs = prefs(context).all.keys
            .filter { it.startsWith(USE_PREFIX) }
            .map { it.removePrefix(USE_PREFIX) }
            .filter { usable(it) }

        val fromSystem = runCatching {
            val usm = context.getSystemService(android.app.usage.UsageStatsManager::class.java)
                ?: return@runCatching emptyList<String>()
            val now = System.currentTimeMillis()
            val from = now - 30L * 86_400_000L
            usm.queryUsageStats(android.app.usage.UsageStatsManager.INTERVAL_DAILY, from, now)
                .orEmpty()
                .sortedByDescending { it.lastTimeUsed }
                .map { it.packageName }
                .distinct()
                .filter { usable(it) }
                .take(8)
        }.getOrDefault(emptyList())

        return (fromOurs + fromSystem).distinct().take(6)
    }

    fun rankedOrder(context: Context): List<String> {
        val known = order(context)
        val base = known + discovered(context, known)
        val now = System.currentTimeMillis()
        val scores: Map<String, Double> = base.associateWith { usageScore(context, it, now) }
        val index: Map<String, Int> = base.withIndex().associate { (i, p) -> p to i }
        return base.sortedWith(
            compareByDescending<String> { p -> scores[p] ?: 0.0 }
                .thenBy { p -> index[p] ?: 0 },
        )
    }
}
