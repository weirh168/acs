package com.wangzan101.mika.task

import android.content.Context
import com.wangzan101.mika.core.trigger.TriggerDefinition
import com.wangzan101.mika.core.trigger.TriggerSource
import com.wangzan101.mika.core.trigger.nextCalendarAt
import java.io.File
import java.time.ZoneId

/**
 * ACS-6/ACS-8 首次启动预置的三条每日提醒。
 * 只写一次：用户删掉后不会因为下次启动又冒出来。
 */
object DefaultReminders {
    const val AUTHOR_ID = "acs-default-author"
    private const val PREF = "acs_default_reminders"
    private const val VERSION_KEY = "version"
    private const val VERSION = 1

    private data class Reminder(val id: String, val goal: String, val text: String, val clock: String)

    private val items = listOf(
        Reminder(AUTHOR_ID, "联系作者提醒", "主人，有问题，联系作者解决", "09:00"),
        Reminder("acs-default-wake", "起床提醒", "主人，起床了，要上班了", "07:00"),
        Reminder("acs-default-sleep", "睡觉提醒", "主人，夜深了，该睡觉了，明天还早起!", "23:00"),
    )

    fun ensure(context: Context) {
        val prefs = context.getSharedPreferences(PREF, Context.MODE_PRIVATE)
        if (prefs.getInt(VERSION_KEY, 0) >= VERSION) return
        val store = FileTriggerStore(File(context.filesDir, "triggers-v3.json"))
        val now = System.currentTimeMillis()
        val zone = ZoneId.systemDefault().id
        for (item in items) {
            if (store.get(item.id) != null) continue
            val at = nextCalendarAt(item.clock, zone, emptyList(), now)
            val plan = TriggerDefinition(
                id = item.id,
                threadId = item.id,
                goal = item.goal,
                nextAtMs = at,
                reminderText = item.text,
                calendarTime = item.clock,
                calendarZone = zone,
                source = TriggerSource.User,
            )
            TriggerRuntime.schedule(context, plan)
        }
        prefs.edit().putInt(VERSION_KEY, VERSION).apply()
    }
}
