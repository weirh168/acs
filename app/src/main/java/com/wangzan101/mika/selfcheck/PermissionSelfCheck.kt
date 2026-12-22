package com.wangzan101.mika.selfcheck

import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.provider.Settings
import androidx.core.app.NotificationCompat
import androidx.core.app.NotificationManagerCompat
import com.wangzan101.mika.i18n.tr
import com.wangzan101.mika.R

/**
 * 启动自检:通知使用权 / 无障碍是「AI 接听」的前置条件,反复 adb install -r 后可能被系统重置。
 * 缺失时在通知栏提醒并一键跳到对应系统设置页;恢复后自动撤掉提醒。
 * 通知复用 App 已在用的 mika_self 通道(验证过能显示),不用自建通道。
 */
object PermissionSelfCheck {
    private const val CHANNEL = "mika_self"
    private const val ID = 0x0ac5

    fun run(context: Context) {
        val app = context.applicationContext
        val nls = notificationListenerEnabled(app)
        val a11y = accessibilityEnabled(app)
        dbg(app, "run nls=" + nls + " a11y=" + a11y + " nlsVal=" + nlsRaw(app).take(80) + " a11yVal=" + a11yRaw(app).take(80))
        if (nls && a11y) {
            runCatching { NotificationManagerCompat.from(app).cancel(ID) }
            return
        }
        post(app, nls, a11y)
    }

    private fun nlsRaw(ctx: Context): String =
        Settings.Secure.getString(ctx.contentResolver, "enabled_notification_listeners").orEmpty()

    private fun a11yRaw(ctx: Context): String =
        Settings.Secure.getString(ctx.contentResolver, Settings.Secure.ENABLED_ACCESSIBILITY_SERVICES).orEmpty()

    fun notificationListenerEnabled(ctx: Context): Boolean = nlsRaw(ctx).contains("NoticeListenerService")

    fun accessibilityEnabled(ctx: Context): Boolean {
        // 两条路任一为准:设置字符串(稳定)或 AccessibilityManager 的实时列表。
        // 系统重新绑定无障碍的一两秒里两者都可能短暂为空,所以 App 启动后还会延迟再核一次。
        if (a11yRaw(ctx).contains("MikaAccessibilityService")) return true
        val am = ctx.getSystemService(android.view.accessibility.AccessibilityManager::class.java) ?: return false
        return runCatching {
            am.getEnabledAccessibilityServiceList(android.accessibilityservice.AccessibilityServiceInfo.FEEDBACK_ALL_MASK)
                .any { it.resolveInfo?.serviceInfo?.packageName == ctx.packageName }
        }.getOrDefault(false)
    }

    private fun post(ctx: Context, nls: Boolean, a11y: Boolean) {
        val nm = ctx.getSystemService(NotificationManager::class.java) ?: return
        if (nm.getNotificationChannel(CHANNEL) == null) {
            nm.createNotificationChannel(NotificationChannel(CHANNEL, ctx.getString(R.string.self_notify_channel), NotificationManager.IMPORTANCE_DEFAULT))
        }
        val missing = buildList {
            if (!nls) add(tr(R.string.sweep_ui_perm_notification_access))
            if (!a11y) add(tr(R.string.sweep_ui_perm_accessibility))
        }
        val body = tr(R.string.sweep_ui_perm_missing_body, missing.joinToString(tr(R.string.list_sep)))
        val target = if (!nls) Settings.ACTION_NOTIFICATION_LISTENER_SETTINGS else Settings.ACTION_ACCESSIBILITY_SETTINGS
        val pi = PendingIntent.getActivity(
            ctx, ID,
            Intent(target).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK),
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT,
        )
        val notification = NotificationCompat.Builder(ctx, CHANNEL)
            .setSmallIcon(R.drawable.ic_notification)
            .setContentTitle(ctx.getString(R.string.selfcheck_perms_title))
            .setContentText(body)
            .setStyle(NotificationCompat.BigTextStyle().bigText(body))
            .setContentIntent(pi)
            .addAction(R.drawable.ic_notification, tr(R.string.sweep_ui_perm_restore_action), pi)
            .setAutoCancel(true)
            .setPriority(NotificationCompat.PRIORITY_DEFAULT)
            .build()
        val allowed = android.os.Build.VERSION.SDK_INT < 33 ||
            androidx.core.content.ContextCompat.checkSelfPermission(
                ctx, android.Manifest.permission.POST_NOTIFICATIONS,
            ) == android.content.pm.PackageManager.PERMISSION_GRANTED
        val r = runCatching {
            if (allowed) NotificationManagerCompat.from(ctx).notify(ID, notification)
        }
        dbg(ctx, "notify ok=" + r.isSuccess + " err=" + r.exceptionOrNull()?.javaClass?.simpleName + ":" + r.exceptionOrNull()?.message)
        val active = runCatching { nm.activeNotifications }.getOrDefault(emptyArray())
        dbg(ctx, "active=" + active.size + " hasId=" + active.any { it.id == ID } + " channel=" + nm.getNotificationChannel(CHANNEL)?.id)
    }

    private fun dbg(ctx: Context, line: String) {
        runCatching {
            val dir = ctx.getExternalFilesDir(null) ?: ctx.filesDir
            java.io.File(dir, "selfcheck.log").appendText(System.currentTimeMillis().toString() + " " + line + "\n")
        }
    }
}
