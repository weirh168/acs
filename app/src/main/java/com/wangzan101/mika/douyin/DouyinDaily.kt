package com.wangzan101.mika.douyin

import com.wangzan101.mika.compat.AndroidCompat


import com.wangzan101.mika.i18n.tr
import com.wangzan101.mika.R

import android.app.AlarmManager
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.os.Build
import android.os.PowerManager
import com.wangzan101.mika.task.ReminderLog
import kotlinx.coroutines.runBlocking
import org.json.JSONObject
import java.io.File
import java.text.SimpleDateFormat
import java.util.Calendar
import java.util.Date
import java.util.Locale

/**
 * 每天定时跑一次全流程,并写一份日报。
 *
 * 为什么要放在手机里:采评论、关注、点赞、评论全都要在抖音界面上操作,
 * 挂在电脑上跑就没意义了(电脑关了就没了)。这里用 AlarmManager 定点唤醒,
 * 醒来后跑 [DouyinPipeline],把结果写成 markdown 日报并发一条通知。
 *
 * 配置存在 files/douyin-daily.json:
 *   hour     几点跑(0-23,默认 20)
 *   video    要采评论的视频 id(空 = 只做关注,不点赞不评论)
 *   max      这次关注几个人(默认 2)
 *   text     评论文案(空 = 不评论)
 *   enabled  开关
 */
object DouyinDaily {

    private const val PREFS = "douyin_daily"
    private const val FILE = "douyin-daily.json"
    private const val CHANNEL_ID = "douyin_daily"
    private const val ALARM_REQUEST = 0x0D01
    const val ACTION_FIRE = "com.wangzan101.mika.action.DOUYIN_DAILY"

    data class Config(
        val hour: Int = 20,
        val minute: Int = 0,
        val video: String = "",
        val max: Int = 2,
        val text: String = "",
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
                minute = o.optInt("minute", 0),
                video = o.optString("video", ""),
                max = o.optInt("max", 2),
                text = o.optString("text", ""),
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
                    .put("video", c.video)
                    .put("max", c.max)
                    .put("text", c.text)
                    .put("enabled", c.enabled)
                    .put("retryMin", c.retryMin)
                    .put("maxRetries", c.maxRetries)
                    .toString(),
            )
        }
    }

    // ---------- 定时 ----------

    /** 排出下一次(今天或明天)的闹钟。 */
    fun schedule(context: Context): String {
        val c = config(context)
        if (!c.enabled) {
            cancel(context)
            return "每日任务已关闭,不再定时"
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

    /** 排到指定时刻(补跑用)。 */
    fun scheduleAt(context: Context, whenMs: Long): String {
        val am = context.getSystemService(Context.ALARM_SERVICE) as AlarmManager
        val pi = pending(context)
        am.cancel(pi)
        val at = whenMs
        val ok = runCatching {
            am.setExactAndAllowWhileIdle(AlarmManager.RTC_WAKEUP, at, pi)
        }.isSuccess
        if (!ok) {
            runCatching { am.setAndAllowWhileIdle(AlarmManager.RTC_WAKEUP, at, pi) }
        }
        val desc = SimpleDateFormat("MM-dd HH:mm", Locale.US).format(Date(at))
        ReminderLog.append(context.applicationContext, "douyin daily: 下一次 " + desc + " exact=" + ok)
        return "下一次运行:" + desc + (if (ok) "(精确闹钟)" else "(系统只允许非精确,可能延后几分钟)")
    }

    fun cancel(context: Context) {
        val am = context.getSystemService(Context.ALARM_SERVICE) as AlarmManager
        runCatching { am.cancel(pending(context)) }
    }

    private fun pending(context: Context): PendingIntent {
        val i = Intent(context, DouyinDailyReceiver::class.java).setAction(ACTION_FIRE)
        return PendingIntent.getBroadcast(
            context, ALARM_REQUEST, i,
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
        )
    }

    // ---------- 执行 ----------

    /** 真跑一次,写日报 + 发通知,返回汇总文本。 */
    fun runNow(context: Context): String = runOnce(context).second

    /**
     * 跑一次并返回 (是否有效果, 汇总)。
     * "有效果"指至少一步真的做成了(关注到人/点赞/评论/采到评论)。
     */
    fun runOnce(context: Context): Pair<Boolean, String> {
        val app = context.applicationContext
        val c = config(app)
        fun log(s: String) = ReminderLog.append(app, "douyin daily: " + s)
        log("开跑 hour=" + c.hour + " video=" + (c.video.ifBlank { "-" }) + " max=" + c.max)

        val res = runBlocking {
            DouyinPipeline.run(
                app,
                video = c.video.ifBlank { null },
                maxFollow = c.max,
                commentText = c.text.ifBlank { null },
                doLike = c.video.isNotBlank(),
                doComment = c.video.isNotBlank() && c.text.isNotBlank(),
            )
        }
        val summary = res.summary

        val report = buildReport(app, summary)
        val path = writeReport(app, report)
        log("日报已写:" + path)
        notify(app, summary)
        return res.ok to report
    }

    /**
     * 闹钟醒来走这条路:跑一次;没效果就补跑(默认 +30 分钟,最多 2 次),否则排明天。
     * 补跑的意义:定时点常常正好赶上手机闭屏/在通话/抖音被杀,一次失败不代表今天白跑。
     */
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
            val s = scheduleAt(app, at)
            ReminderLog.append(app, "douyin daily: 这轮没效果,补跑第 " + next + " 次(" + desc + ")")
            report + "\n[补跑] 第 " + next + "/" + c.maxRetries + " 次排在 " + desc + " —— " + s
        } else {
            if (!ok) {
                ReminderLog.append(app, "douyin daily: 补跑 " + attempts + " 次仍没效果,今天到此为止")
            }
            setRetryAttempts(app, 0)
            report + "\n[下一次] " + schedule(app)
        }
    }

    /** 手动改配置时归零补跑计数,避免上次失败的计数带到新配置。 */
    fun resetRetries(context: Context) = setRetryAttempts(context.applicationContext, 0)

    private fun retryAttempts(context: Context): Int =
        context.getSharedPreferences(PREFS, Context.MODE_PRIVATE).getInt("retry_attempts", 0)

    private fun setRetryAttempts(context: Context, n: Int) {
        context.getSharedPreferences(PREFS, Context.MODE_PRIVATE).edit().putInt("retry_attempts", n).apply()
    }

    private fun buildReport(context: Context, summary: String): String {
        val app = context.applicationContext
        val day = SimpleDateFormat("yyyy-MM-dd", Locale.US).format(Date())
        val watched = DouyinWatch.all(app)
        val sb = StringBuilder()
        sb.append("# 抖音日报 ").append(day).append("\n\n")
        sb.append("## 本次运行\n\n```\n").append(summary).append("\n```\n\n")
        sb.append("## 关注名单(").append(watched.size).append(" 人)\n\n")
        for (w in watched) {
            sb.append("- ").append(w.name)
            sb.append(":今日赞 ").append(w.likeCount).append(" / 评论 ").append(w.commentCount)
            sb.append('\n')
        }
        // 今天的关注台账
        val ledger = File((app.getExternalFilesDir(null) ?: app.filesDir), "douyin-follow.jsonl")
        if (ledger.exists()) {
            val today = runCatching { ledger.readLines().filter { it.contains("\"at\":\"" + day) } }
                .getOrDefault(emptyList())
            if (today.isNotEmpty()) {
                sb.append("\n## 今天关注的动作\n\n")
                for (line in today) {
                    val o = runCatching { JSONObject(line) }.getOrNull() ?: continue
                    sb.append("- ").append(o.optString("name"))
                    sb.append(if (o.optBoolean("followed")) ":已关注" else ":没关注")
                    val id = o.optString("id")
                    if (id.isNotBlank()) sb.append("(").append(id).append(")")
                    sb.append('\n')
                }
            }
        }
        return sb.toString()
    }

    private fun writeReport(context: Context, report: String): String {
        val day = SimpleDateFormat("yyyy-MM-dd", Locale.US).format(Date())
        val dir = context.getExternalFilesDir(null) ?: context.filesDir
        dir.mkdirs()
        val f = File(dir, "douyin-daily-" + day + ".md")
        runCatching { f.writeText(report) }
        return f.absolutePath
    }

    private fun notify(context: Context, summary: String) {
        runCatching {
            val nm = context.getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager
            if (AndroidCompat.supportsNotificationChannels()) {
                val ch = NotificationChannel(CHANNEL_ID, tr(R.string.ch_douyin_daily), NotificationManager.IMPORTANCE_DEFAULT)
                nm.createNotificationChannel(ch)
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
                .setContentTitle(tr(R.string.ch_douyin_daily))
                .setContentText(summary.lines().firstOrNull { it.isNotBlank() } ?: "已跑完")
                .setStyle(android.app.Notification.BigTextStyle().bigText(body))
                .setAutoCancel(true)
                .setWhen(System.currentTimeMillis())
            nm.notify(0x0D02, builder.build())
        }
    }
}

/** 每日闹钟醒来这里:拿 wakelock 跑完,再排明天的。 */
class DouyinDailyReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        val isXhs = intent.action == XhsDaily.ACTION_FIRE
        if (intent.action != DouyinDaily.ACTION_FIRE && !isXhs) return
        val app = context.applicationContext
        val pm = app.getSystemService(Context.POWER_SERVICE) as PowerManager
        val lock = runCatching {
            pm.newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, "mika:douyin-daily").apply {
                setReferenceCounted(false)
                acquire(10 * 60 * 1000L)
            }
        }.getOrNull()
        Thread {
            try {
                if (isXhs) XhsDaily.runAndReschedule(app) else DouyinDaily.runAndReschedule(app)
            } finally {
                runCatching { lock?.release() }
            }
        }.start()
    }
}