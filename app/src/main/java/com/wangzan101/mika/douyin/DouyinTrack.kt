package com.wangzan101.mika.douyin

import android.content.Context
import com.wangzan101.mika.task.ReminderLog

/**
 * 关注名单「新作品」追踪。
 *
 * 抖音不给我们别人的作品列表(主页作品格无障碍读不到,也拿不到视频 id),
 * 但主页上会显示**作品数**(「作品 129」)。所以用"数字变了"当信号:
 * 每天打开每个人主页读一次作品数,比上次多 → 他发新作品了 → 提醒。
 *
 * 走的是已经跑通的导航链路:搜索 deeplink → 用户 tab → 精确同名行 → 抖音号核对 → 读作品数。
 * 只读不发,不会误触任何按钮。
 */
object DouyinTrack {

    data class Event(val name: String, val old: Int, val now: Int, val douyinId: String?)

    data class Result(val ok: Boolean, val events: List<Event>, val checked: Int, val summary: String)

    suspend fun run(context: Context, maxAccounts: Int = 5): Result {
        val app = context.applicationContext
        fun log(s: String) = ReminderLog.append(app, "douyin track: " + s)

        val watched = DouyinWatch.all(app).filter { it.enabled }
        if (watched.isEmpty()) return Result(false, emptyList(), 0, "关注名单是空的")
        val todo = watched.take(maxAccounts)
        log("要查 " + todo.size + " 个账号")

        val events = mutableListOf<Event>()
        val notes = mutableListOf<String>()
        var checked = 0
        for (t in todo) {
            val opened = DouyinSearchFollow.openProfile(app, t.name)
            if (opened == null) {
                notes.add(t.name + ":没能打开主页")
                log(t.name + " 打开失败")
                continue
            }
            checked++
            val prev = t.works
            val nowW = opened.works
            log(t.name + " 作品 " + nowW + " (上次 " + prev + ") id=" + (opened.id ?: "-"))
            if (nowW < 0) {
                notes.add(t.name + ":读不到作品数")
                continue
            }
            if (prev >= 0 && nowW > prev) {
                events.add(Event(t.name, prev, nowW, opened.id))
                notes.add(t.name + ":新作品 +" + (nowW - prev) + "(" + prev + " → " + nowW + ")")
            } else if (prev < 0) {
                notes.add(t.name + ":第一次记录(" + nowW + " 个作品)")
            } else {
                notes.add(t.name + ":没有新作品(" + nowW + ")")
            }
            DouyinWatch.recordWorks(app, t.name, nowW, opened.id ?: "")
        }

        val sb = StringBuilder()
        if (events.isEmpty()) {
            sb.append("关注名单追踪:查了 ").append(checked).append(" 个,没有新作品\n")
        } else {
            sb.append("关注名单有新作品 ").append(events.size).append(" 个:\n")
            for (e in events) {
                sb.append("- ").append(e.name).append(":").append(e.old).append(" → ").append(e.now)
                if (e.douyinId != null) sb.append("(").append(e.douyinId).append(")")
                sb.append('\n')
            }
        }
        for (n in notes) sb.append("· ").append(n).append('\n')
        return Result(events.isNotEmpty(), events, checked, sb.toString().trimEnd())
    }
}
