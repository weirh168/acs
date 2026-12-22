package com.wangzan101.mika.douyin


import com.wangzan101.mika.i18n.tr
import com.wangzan101.mika.R

import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import androidx.core.app.NotificationCompat
import androidx.core.app.NotificationManagerCompat
import com.wangzan101.mika.MikaApp
import com.wangzan101.mika.task.ReminderLog
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

/**
 * 抖音授权的守护:快到期或已经过期时提醒,并且**提前把二维码生成好**。
 *
 * 为什么不能真"全自动扫码":二维码必须由另一台设备扫,手机扫不了自己的屏幕。
 * 抖音扫一扫有「相册」入口,但实测(2026-12-04)选相册里的登录码不会完成授权——
 * 它会当成普通图片回到信息流。所以能做到的最省事就是:
 * 提前出码 + 提前提醒 + 把码送到电脑屏幕上,人只需扫一下。
 */
object DouyinAuthGuard {

    private const val CHANNEL = "mika_self"
    private const val ID = 0x0d70
    /** 剩余时间少于这个就提醒。 */
    private const val WARN_BEFORE_MS = 3 * 60 * 60 * 1000L

    suspend fun check(context: Context) {
        val app = context.applicationContext
        val client = DouyinClient(app)
        if (!client.hasToken()) return
        val st = client.status()
        if (!st.reachable) {
            dbg(app, "guard: 桥连不上(" + st.detail + ")")
            return
        }
        if (st.loggedIn) {
            val left = remainingMs(st.expiresAt)
            if (left == null || left > WARN_BEFORE_MS) {
                cancel(app)
                return
            }
            dbg(app, "guard: 授权剩 " + (left / 60000) + " 分钟,准备提前出码并提醒")
            prepareQr(app, client)
            post(
                app,
                tr(R.string.sweep_ui_douyin_expiry_title, left / 60000),
                tr(R.string.sweep_ui_douyin_expiry_body),
            )
            return
        }
        // 已过期:直接跑自动授权(在抖音里点「确认登录」),不需要人扫
        dbg(app, "guard: 抖音授权已过期,开始自动授权")
        val ok = DouyinAutoAuth.run(app) { step -> dbg(app, "guard step: " + step) }
        if (ok) {
            dbg(app, "guard: 自动授权成功")
            cancel(app)
        } else {
            prepareQr(app, client)
            post(app, tr(R.string.sweep_ui_douyin_expired_title), tr(R.string.sweep_ui_douyin_expired_body))
        }
    }

    /** 先把二维码生成好,人点进来就能扫,不用等 CLI 现生成。 */
    private fun prepareQr(app: Context, client: DouyinClient) {
        kotlinx.coroutines.runBlocking {
            runCatching { client.loginBegin() }
                .onSuccess { dbg(app, "guard: 预生成二维码 hasQr=" + it.hasQr + " reused=" + it.reused) }
                .onFailure { dbg(app, "guard: 预生成失败 " + it.message) }
        }
    }

    private fun remainingMs(expiresAt: String?): Long? {
        val raw = expiresAt ?: return null
        return runCatching {
            val cleaned = raw.substringBefore('.').replace('T', ' ') + "+08:00"
            val fmt = SimpleDateFormat("yyyy-MM-dd HH:mm:ssXXX", Locale.US)
            val at = fmt.parse(cleaned) ?: return null
            at.time - System.currentTimeMillis()
        }.getOrNull()
    }

    private fun post(app: Context, title: String, body: String) {
        runCatching {
            if (android.os.Build.VERSION.SDK_INT >= 33 &&
                androidx.core.content.ContextCompat.checkSelfPermission(
                    app, android.Manifest.permission.POST_NOTIFICATIONS,
                ) != android.content.pm.PackageManager.PERMISSION_GRANTED
            ) return@runCatching
            val manager = app.getSystemService(NotificationManager::class.java) ?: return
            manager.createNotificationChannel(
                NotificationChannel(CHANNEL, tr(R.string.ch_douyin_reminder), NotificationManager.IMPORTANCE_DEFAULT),
            )
            val open = app.packageManager.getLaunchIntentForPackage(app.packageName)
            val pending = open?.let {
                PendingIntent.getActivity(
                    app, ID, it,
                    PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
                )
            }
            val n = NotificationCompat.Builder(app, CHANNEL)
                .setSmallIcon(android.R.drawable.stat_notify_sync)
                .setContentTitle(title)
                .setContentText(body)
                .setStyle(NotificationCompat.BigTextStyle().bigText(body))
                .setAutoCancel(true)
                .apply { if (pending != null) setContentIntent(pending) }
                .build()
            NotificationManagerCompat.from(app).notify(ID, n)
            dbg(app, "guard: 已发通知「" + title + "」")
        }
    }

    private fun cancel(app: Context) {
        runCatching { NotificationManagerCompat.from(app).cancel(ID) }
    }

    private fun dbg(app: Context, line: String) {
        ReminderLog.append(app, "douyin " + line)
    }
}
