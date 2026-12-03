package com.wangzan101.mika.task

import android.app.AlarmManager
import android.app.PendingIntent
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent

/**
 * 「没确认就再提醒一次」的定时入口。
 *
 * 一轮提醒响完(最多 [ReminderVoiceService] 那几轮)仍没人确认时,服务在
 * [ReminderVoice.FOLLOW_UP_MINUTES] 分钟后把它再拉起来响一轮;这次带上
 * [EXTRA_FOLLOW_UP],服务就知道自己是补的那次,不再继续排下一次。
 */
class ReminderFollowUpReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent?) {
        if (intent?.action != ACTION_FOLLOW_UP) return
        val text = intent.getStringExtra("text").orEmpty()
        ReminderLog.append(context, "follow-up fired text=$text")
        if (text.isBlank()) return
        runCatching {
            ReminderVoice.speak(context, text, followUp = true)
        }.onFailure { ReminderLog.append(context, "follow-up failed: " + it.javaClass.simpleName) }
    }

    companion object {
        const val ACTION_FOLLOW_UP = "com.wangzan101.mika.action.REMINDER_FOLLOW_UP"

        /** 排一次补响;排队失败只记日志,不影响已经响过的提醒。 */
        fun schedule(context: Context, text: String, minutes: Int) {
            if (minutes <= 0 || text.isBlank()) return
            val fire = Intent(context, ReminderFollowUpReceiver::class.java)
                .setAction(ACTION_FOLLOW_UP)
                .putExtra("text", text)
            val pi = PendingIntent.getBroadcast(
                context, text.hashCode(), fire,
                PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
            )
            val at = System.currentTimeMillis() + minutes * 60_000L
            val am = context.getSystemService(Context.ALARM_SERVICE) as AlarmManager
            runCatching { am.setExactAndAllowWhileIdle(AlarmManager.RTC_WAKEUP, at, pi) }
                .onSuccess { ReminderLog.append(context, "follow-up scheduled in ${minutes}min") }
                .onFailure {
                    // 精确闹钟被系统卡住时退回不精确的,晚几分钟总比不响好
                    runCatching { am.setAndAllowWhileIdle(AlarmManager.RTC_WAKEUP, at, pi) }
                        .onSuccess { ReminderLog.append(context, "follow-up scheduled (inexact) in ${minutes}min") }
                        .onFailure { e -> ReminderLog.append(context, "follow-up schedule failed: " + e.javaClass.simpleName) }
                }
        }
    }
}
