package com.wangzan101.mika.douyin

import android.content.Context
import com.wangzan101.mika.task.ReminderLog
import kotlinx.coroutines.delay
import org.json.JSONObject
import java.io.File
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

/**
 * 把「评论区挖候选」和「搜索→核对→关注」串成一条命令。
 *
 * 流程:候选名单(有料评论者)→ 逐个搜索 → 精确同名行 → 抖音号核对 → 关注 → 加入关注名单。
 *
 * 纪律:
 * - 已经在关注名单里的跳过(不重复关注);
 * - 两次关注之间至少 60 秒,一天最多 10 个(和点赞/评论用的是同一套节奏思路);
 * - 名字对不上/抖音号对不上就**不关注**,只在结果里说清楚;
 * - 每次结果追加到 files/douyin-follow.jsonl,便于事后核对关注了谁。
 */
object DouyinFollowCandidates {

    private const val DAY_MAX = 10
    private const val GAP_MS = 60_000L

    data class Item(val name: String, val ok: Boolean, val followed: Boolean, val id: String?, val note: String)

    data class Result(val ok: Boolean, val items: List<Item>, val summary: String)

    private fun logFile(context: Context): File {
        val dir = context.getExternalFilesDir(null) ?: context.filesDir
        dir.mkdirs()
        return File(dir, "douyin-follow.jsonl")
    }

    /** 今天已经关注了几个(读台账)。 */
    private fun todayCount(context: Context): Int {
        val f = logFile(context)
        if (!f.exists()) return 0
        val today = SimpleDateFormat("yyyy-MM-dd", Locale.US).format(Date())
        return runCatching {
            f.readLines().count { line ->
                line.contains("\"at\":\"" + today) && line.contains("\"followed\":true")
            }
        }.getOrDefault(0)
    }

    private fun append(context: Context, item: Item) {
        runCatching {
            val o = JSONObject()
                .put("name", item.name)
                .put("ok", item.ok)
                .put("followed", item.followed)
                .put("id", item.id ?: "")
                .put("note", item.note)
                .put("at", SimpleDateFormat("yyyy-MM-dd HH:mm:ss", Locale.US).format(Date()))
            logFile(context).appendText(o.toString() + "\n")
        }
    }

    suspend fun run(context: Context, max: Int = 3, skipAlreadyWatched: Boolean = true): Result {
        val app = context.applicationContext
        fun log(s: String) = ReminderLog.append(app, "douyin follow-candidates: " + s)

        val candidates = DouyinCandidates.harvest(app)
        if (candidates.isEmpty()) {
            return Result(false, emptyList(), "候选名单是空的(先去评论区采一轮)")
        }
        val watched = DouyinWatch.all(app).map { it.name }.toSet()
        val todo = candidates
            .filter { !skipAlreadyWatched || it.name !in watched }
            .take(max)

        log("候选 " + candidates.size + " 个,这次处理 " + todo.size + " 个")
        if (todo.isEmpty()) {
            return Result(false, emptyList(), "候选里的人都已在关注名单里,没有要关注的")
        }

        var used = todayCount(app)
        val items = mutableListOf<Item>()
        for (c in todo) {
            if (used >= DAY_MAX) {
                items.add(Item(c.name, false, false, null, "今天已经关注 " + used + " 个,到上限了"))
                break
            }
            val r = DouyinSearchFollow.run(app, c.name)
            val note = r.summary
            items.add(Item(c.name, r.ok, r.followed, r.id, note))
            append(app, Item(c.name, r.ok, r.followed, r.id, note))
            log(c.name + " -> ok=" + r.ok + " followed=" + r.followed + " id=" + (r.id ?: "-"))
            if (r.followed) {
                used++
                DouyinWatch.add(app, c.name)
                log(c.name + " 已加入关注名单")
            }
            if (items.size < todo.size) delay(GAP_MS)
        }

        val sb = StringBuilder("关注候选处理结果(候选 " + candidates.size + ",这次 " + todo.size + "):\n")
        for (i in items) {
            sb.append("- ").append(i.name).append(":")
            sb.append(if (i.followed) " 已关注" else if (i.ok) " 已在关注状态" else " 没关注")
            if (i.id != null) sb.append("(").append(i.id).append(")")
            sb.append(" — ").append(i.note).append('\n')
        }
        sb.append("今天累计关注 ").append(used).append(" 个(上限 ").append(DAY_MAX).append(")")
        return Result(items.any { it.followed }, items, sb.toString())
    }
}
