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

    fun remember(context: Context, rounds: Int, acked: Boolean, text: String) {
        context.getSharedPreferences(PREFS, Context.MODE_PRIVATE).edit()
            .putInt(KEY_ROUNDS, rounds)
            .putBoolean(KEY_ACKED, acked)
            .putString(KEY_TEXT, text)
            .putLong(KEY_AT, System.currentTimeMillis())
            .apply()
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