package com.wangzan101.mika.douyin

import android.content.Context
import org.json.JSONArray
import org.json.JSONObject
import java.io.File

/**
 * 「只对我们在意的账号动手」的白名单。
 *
 * 为什么必须有:点赞和评论都是**会被人看见**的动作,一旦失控就是骚扰 + 账号风险。
 * 所以规则是:账号名不在名单里 → 一律不动,连试都不试。
 *
 * 名单存在 files/douyin-watch.json,一项含:名字、是否启用、最近点赞/评论时间、当天计数。
 */
object DouyinWatch {

    private const val FILE = "douyin-watch.json"

    data class Target(
        val name: String,
        val enabled: Boolean = true,
        val lastLikedAt: Long = 0L,
        val lastCommentedAt: Long = 0L,
        val likeDay: String = "",
        val likeCount: Int = 0,
        val commentDay: String = "",
        val commentCount: Int = 0,
        // 追踪用:上次看到的作品数 / 查看时间 / 抖音号(-1 表示还没看过)
        val works: Int = -1,
        val worksAt: String = "",
        val douyinId: String = "",
    )

    private fun file(context: Context): File {
        val dir = context.getExternalFilesDir(null) ?: context.filesDir
        dir.mkdirs()
        return File(dir, FILE)
    }

    fun all(context: Context): List<Target> {
        val f = file(context)
        if (!f.exists()) return emptyList()
        val text = runCatching { f.readText() }.getOrDefault("")
        if (text.isBlank()) return emptyList()
        val arr = runCatching { JSONArray(text) }.getOrNull() ?: return emptyList()
        return (0 until arr.length()).mapNotNull { i ->
            val o = arr.optJSONObject(i) ?: return@mapNotNull null
            Target(
                name = o.optString("name"),
                enabled = o.optBoolean("enabled", true),
                lastLikedAt = o.optLong("lastLikedAt"),
                lastCommentedAt = o.optLong("lastCommentedAt"),
                likeDay = o.optString("likeDay"),
                likeCount = o.optInt("likeCount"),
                commentDay = o.optString("commentDay"),
                commentCount = o.optInt("commentCount"),
                works = o.optInt("works", -1),
                worksAt = o.optString("worksAt", ""),
                douyinId = o.optString("douyinId", ""),
            )
        }.filter { it.name.isNotBlank() }
    }

    fun save(context: Context, list: List<Target>) {
        val arr = JSONArray()
        for (t in list) {
            arr.put(
                JSONObject()
                    .put("name", t.name)
                    .put("enabled", t.enabled)
                    .put("lastLikedAt", t.lastLikedAt)
                    .put("lastCommentedAt", t.lastCommentedAt)
                    .put("likeDay", t.likeDay)
                    .put("likeCount", t.likeCount)
                    .put("commentDay", t.commentDay)
                    .put("commentCount", t.commentCount)
                    .put("works", t.works)
                    .put("worksAt", t.worksAt)
                    .put("douyinId", t.douyinId),
            )
        }
        runCatching { file(context).writeText(arr.toString()) }
    }

    /** 加入名单(同名覆盖为启用)。 */
    fun add(context: Context, name: String, enabled: Boolean = true): List<Target> {
        val list = all(context).toMutableList()
        val i = list.indexOfFirst { it.name == name }
        if (i >= 0) list[i] = list[i].copy(enabled = enabled) else list.add(Target(name, enabled))
        save(context, list)
        return list
    }

    fun remove(context: Context, name: String): List<Target> {
        val list = all(context).filterNot { it.name == name }
        save(context, list)
        return list
    }

    /** 名字是否在名单里(允许前后缀的 @ 和空白)。 */
    fun match(context: Context, name: String): Target? {
        val n = name.trim().removePrefix("@").trim()
        return all(context).firstOrNull { it.enabled && (it.name == n || n.contains(it.name) || it.name.contains(n)) }
    }

    fun describe(context: Context): String {
        val list = all(context)
        if (list.isEmpty()) return "关注名单是空的。先用 douyin_watch_add 加几个账号名(抖音主页显示的那个)。"
        val sb = StringBuilder("关注名单(" + list.size + " 个):\n")
        for (t in list) {
            sb.append("- ").append(t.name)
            if (!t.enabled) sb.append("(已停用)")
            sb.append("  今日赞 ").append(if (t.likeDay == today()) t.likeCount else 0)
                .append(" / 评论 ").append(if (t.commentDay == today()) t.commentCount else 0)
                .append('\n')
        }
        return sb.toString()
    }

    fun today(): String {
        val c = java.util.Calendar.getInstance()
        return "%04d-%02d-%02d".format(c.get(java.util.Calendar.YEAR), c.get(java.util.Calendar.MONTH) + 1, c.get(java.util.Calendar.DAY_OF_MONTH))
    }

    /** 记一次动作(累加当天计数)。 */
    /** 记录某个账号当前的作品数(追踪新作品用)。返回 (旧值, 新值)。 */
    fun recordWorks(context: Context, name: String, works: Int, douyinId: String = ""): Pair<Int, Int> {
        val list = all(context).toMutableList()
        val idx = list.indexOfFirst { it.name == name }
        if (idx < 0) return -1 to works
        val old = list[idx].works
        list[idx] = list[idx].copy(
            works = works,
            worksAt = java.text.SimpleDateFormat("yyyy-MM-dd HH:mm", java.util.Locale.US).format(java.util.Date()),
            douyinId = if (douyinId.isNotBlank()) douyinId else list[idx].douyinId,
        )
        save(context, list)
        return old to works
    }

    fun record(context: Context, name: String, like: Boolean) {
        val list = all(context).toMutableList()
        val i = list.indexOfFirst { it.name == name }
        if (i < 0) return
        val t = list[i]
        val d = today()
        val now = System.currentTimeMillis()
        list[i] = if (like) {
            t.copy(
                lastLikedAt = now,
                likeDay = d,
                likeCount = (if (t.likeDay == d) t.likeCount else 0) + 1,
            )
        } else {
            t.copy(
                lastCommentedAt = now,
                commentDay = d,
                commentCount = (if (t.commentDay == d) t.commentCount else 0) + 1,
            )
        }
        save(context, list)
    }
}

/**
 * 频控:人和人之间要有间隔,一天也不能刷太多。
 * 数字是保守值 —— 抖音对高频点赞/评论是敏感的,宁可少做。
 */
object DouyinEngageGuard {

    const val LIKE_GAP_MS = 20_000L          // 两次点赞至少隔 20 秒
    const val LIKE_DAY_MAX = 20              // 每天最多赞 20 次
    const val COMMENT_GAP_MS = 10 * 60_000L  // 两次评论至少隔 10 分钟
    const val COMMENT_DAY_MAX = 3            // 每天最多评 3 条
    const val COMMENT_MIN_CHARS = 6          // 评论太短容易被判水军

    /** 检查能不能动;返回 null 表示可以,否则是拒绝原因。 */
    fun check(t: DouyinWatch.Target, like: Boolean, now: Long = System.currentTimeMillis()): String? {
        val d = DouyinWatch.today()
        return if (like) {
            when {
                t.likeDay == d && t.likeCount >= LIKE_DAY_MAX -> "今天给「" + t.name + "」已经赞过 " + t.likeCount + " 次,到上限了"
                now - t.lastLikedAt < LIKE_GAP_MS -> "刚赞过「" + t.name + "」,再等 " + ((LIKE_GAP_MS - (now - t.lastLikedAt)) / 1000) + " 秒"
                else -> null
            }
        } else {
            when {
                t.commentDay == d && t.commentCount >= COMMENT_DAY_MAX -> "今天给「" + t.name + "」已经评过 " + t.commentCount + " 条,到上限了"
                now - t.lastCommentedAt < COMMENT_GAP_MS -> "刚评过「" + t.name + "」,再等 " + ((COMMENT_GAP_MS - (now - t.lastCommentedAt)) / 60000) + " 分钟"
                else -> null
            }
        }
    }
}
