package com.wangzan101.mika.wechat


import com.wangzan101.mika.i18n.tr

import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import androidx.core.app.NotificationCompat
import com.wangzan101.mika.R

/** 「微信来电」入口通知:用户点一下才让 AI 接(半自动,不做全自动)。 */
object WeChatCallNotifier {
    private const val CHANNEL = "mika_wechat_call"
    const val ID = 0x0ac6

    fun prompt(context: Context, title: String, text: String) {
        val nm = context.getSystemService(NotificationManager::class.java) ?: return
        if (nm.getNotificationChannel(CHANNEL) == null) {
            nm.createNotificationChannel(NotificationChannel(CHANNEL, tr(R.string.ch_wechat_call), NotificationManager.IMPORTANCE_HIGH))
        }
        val target = Intent(context, WeChatCallService::class.java)
            .setAction(WeChatCallService.ACTION_ARM)
            .putExtra(WeChatCallService.EXTRA_TITLE, title)
            .putExtra(WeChatCallService.EXTRA_TEXT, text)
        val pi = PendingIntent.getService(
            context, ID, target,
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT,
        )
        val notification = NotificationCompat.Builder(context, CHANNEL)
            .setSmallIcon(R.drawable.ic_notification)
            .setContentTitle(tr(R.string.sweep_ui_wechat_call_notif_title))
            .setContentText(title)
            .setStyle(NotificationCompat.BigTextStyle().bigText(title + if (text.isBlank()) "" else " · " + text))
            .setContentIntent(pi)
            .addAction(R.drawable.ic_notification, tr(R.string.sweep_ui_wechat_call_notif_action), pi)
            .setAutoCancel(true)
            .setPriority(NotificationCompat.PRIORITY_HIGH)
            .setCategory(NotificationCompat.CATEGORY_CALL)
            .build()
        runCatching { nm.notify(ID, notification) }
    }

    fun cancel(context: Context) {
        runCatching { context.getSystemService(NotificationManager::class.java)?.cancel(ID) }
    }
}