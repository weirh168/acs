package com.wangzan101.mika.douyin

import com.wangzan101.mika.compat.AndroidCompat


import com.wangzan101.mika.i18n.tr
import com.wangzan101.mika.R

import android.app.AlarmManager
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.os.Build
import com.wangzan101.mika.task.ReminderLog
import org.json.JSONObject
import java.io.File
import java.text.SimpleDateFormat
import java.util.Calendar
import java.util.Date
import java.util.Locale

/**
 * 小红书每日定时:定点打开某个作者的最新笔记 → 点赞 → 采评论 →(可选)评论 → 写日报 + 发通知。
 *
 * 和抖音那套(douyin.DouyinDaily)是同一套路子:AlarmManager 定点唤醒 + wakelock + 失败补跑 + 日报落盘。
 * 好处是小��书全程节点驱动,失败的每一步都能说明原因(不像抖音要靠 OCR 猜)。
 *
 * 配置 files/xhs-daily.json:{hour, minute, author, text, limit, enabled, retryMin, maxRetries}
 */
object XhsDaily {

    private const val PREFS = "xhs_daily"
    private const val FILE = "xhs-daily.json"
    private const val CHANNEL_ID = "xhs_daily"
    private const val ALARM_REQUEST = 0x0E01
    const val ACTION_FIRE = "com.wangzan101.mika.action.XHS_DAILY"

    data class Config(
        val hour: Int = 20,
        val minute: Int = 30,
        val author: String = "",
        val text: String = "",
        val limit: Int = 20,
        val enabled: Boolean = true,
        val retryMin: Int = 30,
        val maxRetries: Int = 2,
    )

    private fun file(context: Context): File {
        val dir = context.getExternalFilesDir(null) ?: context.filesDir
        dir.mkdirs()
        return File(dir, FILE)
    }

    fun config(context: Context): Config {
        val f = file(context)
        if (!f.exists()) return Config()
        return runCatching {
            val o = JSONObject(f.readText())
            Config(
                hour = o.optInt("hour", 20),
                minute = o.optInt("minute", 30),
                author = o.optString("author", ""),
                text = o.optString("text", ""),
                limit = o.optInt("limit", 20),
                enabled = o.optBoolean("enabled", true),
                retryMin = o.optInt("retryMin", 30),
                maxRetries = o.optInt("maxRetries", 2),
            )
        }.getOrDefault(Config())
    }

    fun saveConfig(context: Context, c: Config) {
        runCatching {
            file(context).writeText(
                JSONObject()
                    .put("hour", c.hour)
                    .put("minute", c.minute)
                    .put("author", c.author)
                    .put("text", c.text)
                    .put("limit", c.limit)
                    .put("enabled", c.enabled)
                    .put("retryMin", c.retryMin)
                    .put("maxRetries", c.maxRetries)
                    .toString(),
            )
        }
    }

    // ---------- 定时 ----------

    fun schedule(context: Context): String {
        val c = config(context)
        if (!c.enabled) {
            cancel(context)
            return "小红书每日任务已关闭"
        }
        val cal = Calendar.getInstance().apply {
            set(Calendar.HOUR_OF_DAY, c.hour)
            set(Calendar.MINUTE, c.minute)
            set(Calendar.SECOND, 0)
            set(Calendar.MILLISECOND, 0)
            if (timeInMillis <= System.currentTimeMillis()) add(Calendar.DAY_OF_YEAR, 1)
        }
        return scheduleAt(context, cal.timeInMillis)
    }

    fun scheduleAt(context: Context, whenMs: Long): String {
        val am = context.getSystemService(Context.ALARM_SERVICE) as AlarmManager
        val pi = pending(context)
        am.cancel(pi)
        val ok = runCatching { am.setExactAndAllowWhileIdle(AlarmManager.RTC_WAKEUP, whenMs, pi) }.isSuccess
        if (!ok) runCatching { am.setAndAllowWhileIdle(AlarmManager.RTC_WAKEUP, whenMs, pi) }
        val desc = SimpleDateFormat("MM-dd HH:mm", Locale.US).format(Date(whenMs))
        ReminderLog.append(context.applicationContext, "xhs daily: 下一次 " + desc + " exact=" + ok)
        return "下一次运行:" + desc
    }

    fun cancel(context: Context) {
        val am = context.getSystemService(Context.ALARM_SERVICE) as AlarmManager
        runCatching { am.cancel(pending(context)) }
    }

    fun resetRetries(context: Context) = setRetryAttempts(context.applicationContext, 0)

    private fun pending(context: Context): PendingIntent {
        val i = Intent(context, DouyinDailyReceiver::class.java).setAction(ACTION_FIRE)
        return PendingIntent.getBroadcast(
            context, ALARM_REQUEST, i,
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
        )
    }

    // ---------- 执行 ----------

    fun runNow(context: Context): String = runOnce(context).second

    fun runOnce(context: Context): Pair<Boolean, String> {
        val app = context.applicationContext
        val c = config(app)
        fun log(s: String) = ReminderLog.append(app, "xhs daily: " + s)
        if (c.author.isBlank()) {
            return false to "小红书日报:没配置作者,跳过"
        }
        log("开跑 author=" + c.author + " limit=" + c.limit)
        val r = kotlinx.coroutines.runBlocking {
            XhsPipeline.run(
                app,
                author = c.author,
                commentText = c.text.ifBlank { null },
                doLike = true,
                limit = c.limit,
            )
        }
        val report = buildReport(app, r.summary)
        val path = writeReport(app, report)
        log("日报已写:" + path)
        notify(app, r.summary)
        return r.ok to report
    }

    fun runAndReschedule(context: Context): String {
        val app = context.applicationContext
        val c = config(app)
        val (ok, report) = runOnce(app)
        val attempts = retryAttempts(app)
        return if (!ok && attempts < c.maxRetries) {
            val next = attempts + 1
            setRetryAttempts(app, next)
            val at = System.currentTimeMillis() + c.retryMin * 60_000L
            val desc = SimpleDateFormat("HH:mm", Locale.US).format(Date(at))
            scheduleAt(app, at)
            ReminderLog.append(app, "xhs daily: 这轮没效果,补跑第 " + next + " 次(" + desc + ")")
            report + "\n[补跑] 第 " + next + "/" + c.maxRetries + " 次排在 " + desc
        } else {
            if (!ok) ReminderLog.append(app, "xhs daily: 补跑 " + attempts + " 次仍没效果")
            setRetryAttempts(app, 0)
            report + "\n[下一次] " + schedule(app)
        }
    }

    private fun retryAttempts(context: Context): Int =
        context.getSharedPreferences(PREFS, Context.MODE_PRIVATE).getInt("retry_attempts", 0)

    private fun setRetryAttempts(context: Context, n: Int) {
        context.getSharedPreferences(PREFS, Context.MODE_PRIVATE).edit().putInt("retry_attempts", n).apply()
    }

    private fun buildReport(context: Context, summary: String): String {
        val day = SimpleDateFormat("yyyy-MM-dd", Locale.US).format(Date())
        val c = config(context)
        return buildString {
            append("# 小红书日报 ").append(day).append("\n\n")
            append("## 本次运行\n\n```\n").append(summary).append("\n```\n\n")
            append("## 配置\n\n")
            append("- 作者:").append(c.author).append('\n')
            append("- 时间:").append(String.format(Locale.US, "%02d:%02d", c.hour, c.minute)).append('\n')
            append("- 评论:").append(c.text.ifBlank { "(不发评论)" }).append('\n')
            append("- 采集上限:").append(c.limit).append(" 条\n")
        }
    }

    private fun writeReport(context: Context, report: String): String {
        val day = SimpleDateFormat("yyyy-MM-dd", Locale.US).format(Date())
        val dir = context.getExternalFilesDir(null) ?: context.filesDir
        dir.mkdirs()
        val f = File(dir, "xhs-daily-" + day + ".md")
        runCatching { f.writeText(report) }
        return f.absolutePath
    }

    private fun notify(context: Context, summary: String) {
        runCatching {
            val nm = context.getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager
            if (AndroidCompat.supportsNotificationChannels()) {
                nm.createNotificationChannel(
                    NotificationChannel(CHANNEL_ID, tr(R.string.ch_xhs_daily), NotificationManager.IMPORTANCE_DEFAULT),
                )
            }
            val builder = if (AndroidCompat.supportsNotificationChannels()) {
                android.app.Notification.Builder(context, CHANNEL_ID)
            } else {
                @Suppress("DEPRECATION")
                android.app.Notification.Builder(context)
            }
            val body = summary.lines().filter { it.isNotBlank() }.take(6).joinToString("\n")
            builder
                .setSmallIcon(android.R.drawable.stat_notify_chat)
                .setContentTitle(tr(R.string.ch_xhs_daily))
                .setContentText(summary.lines().firstOrNull { it.isNotBlank() } ?: "已跑完")
                .setStyle(android.app.Notification.BigTextStyle().bigText(body))
                .setAutoCancel(true)
                .setWhen(System.currentTimeMillis())
            nm.notify(0x0E02, builder.build())
        }
    }
}