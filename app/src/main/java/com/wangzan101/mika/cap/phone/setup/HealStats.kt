package com.wangzan101.mika.cap.phone.setup

import android.content.Context

/** 自愈记录:次数、上次时间、来源(boot/manual)。「运行与稳定」里显示,让用户知道它有没有在工作。 */
object HealStats {
    private const val PREFS = "acs-heal-stats"

    data class Snapshot(val count: Int, val lastAt: Long?, val lastSource: String?)

    fun record(context: Context, source: String) {
        val p = context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
        p.edit()
            .putInt("count", p.getInt("count", 0) + 1)
            .putLong("last", System.currentTimeMillis())
            .putString("lastSource", source)
            .apply()
    }

    fun read(context: Context): Snapshot {
        val p = context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
        val last = p.getLong("last", 0L)
        return Snapshot(p.getInt("count", 0), last.takeIf { it > 0 }, p.getString("lastSource", null))
    }
}
