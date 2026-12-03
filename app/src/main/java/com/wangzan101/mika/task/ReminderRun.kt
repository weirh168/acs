package com.wangzan101.mika.task

import android.content.Context

/**
 * 上一次提醒的摘要,给设置页「上次提醒」显示。
 *
 * 只会记「最后一轮跑完」的状态,所以用户看到的永远是最近一次的真实结果:
 * 响了几轮、是他自己点了「已收到」还是自动停的、提醒内容是什么。
 */
object ReminderRun {
    private const val PREFS = "reminder_run"
    private const val KEY_ROUNDS = "rounds"
    private const val KEY_ACKED = "acked"
    private const val KEY_TEXT = "text"
    private const val KEY_AT = "at"
    private const val KEY_HISTORY = "history"

    fun remember(context: Context, rounds: Int, acked: Boolean, text: String) {
        val at = System.currentTimeMillis()
        context.getSharedPreferences(PREFS, Context.MODE_PRIVATE).edit()
            .putInt(KEY_ROUNDS, rounds)
            .putBoolean(KEY_ACKED, acked)
            .putString(KEY_TEXT, text)
            .putLong(KEY_AT, at)
            .putString(KEY_HISTORY, historyWith(context, Last(at, rounds, acked, text)))
            .apply()
    }

    /** 最近若干次提醒(新的在前),给「提醒历史」用。 */
    fun history(context: Context, limit: Int = 20): List<Last> {
        val raw = context.getSharedPreferences(PREFS, Context.MODE_PRIVATE).getString(KEY_HISTORY, "").orEmpty()
        if (raw.isBlank()) return emptyList()
        return raw.split("\n").mapNotNull { line ->
            val parts = line.split("\u001f")
            if (parts.size < 4) return@mapNotNull null
            val at = parts[0].toLongOrNull() ?: return@mapNotNull null
            Last(at, parts[1].toIntOrNull() ?: 0, parts[2] == "1", parts.drop(3).joinToString("\u001f"))
        }.take(limit)
    }

    /** 把这次的记录塞到最前面,最多留 20 条。 */
    private fun historyWith(context: Context, current: Last): String {
        val entry = listOf(
            current.at.toString(),
            current.rounds.toString(),
            if (current.acked) "1" else "0",
            current.text.replace("\n", " ").replace("\u001f", " "),
        ).joinToString("\u001f")
        val rest = history(context, limit = 19).map { last ->
            listOf(
                last.at.toString(),
                last.rounds.toString(),
                if (last.acked) "1" else "0",
                last.text.replace("\n", " ").replace("\u001f", " "),
            ).joinToString("\u001f")
        }
        return (listOf(entry) + rest).joinToString("\n")
    }

    /** 返回 (时间戳, 轮数, 是否确认, 内容);从未跑过返回 null。 */
    fun last(context: Context): Last? {
        val p = context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
        val at = p.getLong(KEY_AT, 0L)
        if (at == 0L) return null
        return Last(
            at = at,
            rounds = p.getInt(KEY_ROUNDS, 0),
            acked = p.getBoolean(KEY_ACKED, false),
            text = p.getString(KEY_TEXT, "").orEmpty(),
        )
    }

    data class Last(val at: Long, val rounds: Int, val acked: Boolean, val text: String)
}
