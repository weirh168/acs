package com.wangzan101.mika.replay

import com.wangzan101.mika.core.replay.Route
import com.wangzan101.mika.core.replay.RouteStep
import com.wangzan101.mika.core.replay.Selector
import com.wangzan101.mika.core.tool.Verb

/**
 * 把一条做法说成人话,给「记住的操作路线」页用。
 *
 * 存的步骤是工具名 + 参数 JSON(编号已去掉),原样显示没人看得懂;这里按动词翻译成
 * 「点按『确定』」「打开微信」「输入『明天天气』」,并保留元素角色当补充。
 */
object RouteSummary {

    /** 一步:动词化,带目标名字;[appLabel] 把包名换成应用名(取不到就用包名末段)。 */
    fun step(s: RouteStep, appLabel: (String) -> String? = { null }): String {
        val verb = verbOf(s.tool)
        val target = nameOf(s.target)
        val args = argOf(s.argsJson)?.let { raw ->
            if (raw.contains('.')) appLabel(raw) ?: raw.substringAfterLast('.') else raw
        }
        return when {
            verb != null && target != null && args != null -> "$verb『$target』($args)"
            verb != null && target != null -> "$verb『$target』"
            verb != null && args != null -> "$verb『$args』"
            verb != null -> verb
            target != null -> "『$target』"
            else -> s.tool
        }
    }

    /** 整条:前几步念出来,多于四步就省略。 */
    fun outline(r: Route, appLabel: (String) -> String? = { null }): String =
        if (r.steps.isEmpty()) "没有步骤" else r.steps.take(3).joinToString(" → ") { step(it, appLabel) } +
            if (r.steps.size > 3) " →…" else ""

    /** 「3 步 · 成功 2 次 · 2 分钟前用过」这类一行摘要。 */
    fun stats(r: Route, nowMs: Long): String {
        val parts = mutableListOf("" + r.steps.size + " 步")
        parts += if (r.successes > 0) "成功 " + r.successes + " 次" else "还没用过"
        if (r.consecutiveMisses > 0) parts += "连续对不上 " + r.consecutiveMisses + " 次"
        ago(r.lastUsedMs, nowMs)?.let { parts += it }
        return parts.joinToString(" · ")
    }

    /** 相对时间,超过一天就说日期,读起来比时间戳轻松。 */
    fun ago(thenMs: Long, nowMs: Long): String? {
        if (thenMs <= 0L) return null
        val diff = nowMs - thenMs
        return when {
            diff < 0 -> null
            diff < 60_000L -> "刚刚用过"
            diff < 3_600_000L -> (diff / 60_000L).toString() + " 分钟前用过"
            diff < 86_400_000L -> (diff / 3_600_000L).toString() + " 小时前用过"
            else -> (diff / 86_400_000L).toString() + " 天前用过"
        }
    }

    private fun verbOf(tool: String): String? = when {
        tool.contains("tap", true) -> "点按"
        tool.contains("type", true) || tool.contains("input", true) -> "输入"
        tool.contains("open", true) || tool.contains("launch", true) -> "打开"
        tool.contains("scroll", true) || tool.contains("swipe", true) -> "滑动"
        tool.contains("back", true) -> "返回"
        tool.contains("long", true) -> "长按"
        else -> null
    }

    private fun nameOf(sel: Selector?): String? {
        val name = sel?.name?.takeIf { it.isNotBlank() && it != "\u0000" }
        if (name != null) return name
        val role = sel?.role?.takeIf { it.isNotBlank() }
        val id = sel?.resourceId?.takeIf { it.isNotBlank() }
        return when {
            id != null -> id.substringAfterLast('/')
            role != null -> role
            else -> null
        }
    }

    /** 从参数 JSON 里挑一个能读的内容:文字、包名或文本。 */
    private fun argOf(json: String): String? {
        val key = listOf("text", "package", "name", "query", "app").firstOrNull { json.contains("\"" + it + "\"") } ?: return null
        val m = Regex("\"" + key + "\"\\s*:\\s*\"([^\"]{1,40})\"").find(json) ?: return null
        return m.groupValues[1].takeIf { it.isNotBlank() }
    }
}
