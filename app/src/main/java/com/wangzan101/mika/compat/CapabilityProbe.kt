package com.wangzan101.mika.compat

import android.app.NotificationManager
import android.content.Context
import android.content.pm.PackageManager
import android.os.Build
import android.provider.Settings

/**
 * 设备画像 + 能力探测。
 *
 * 用来回答"这台设备、这个 Android 版本上,ACS 依赖的能力到底行不行",而不是按版本号猜:
 * 新版本(Android 15/16/17)或 OEM 定制可能让某一项失效,自愈/自检/排障都需要一份可读的结论。
 * 结果写进 reminder.log(guard 每次运行时一行),用户报障时能直接看出是哪一项不满足。
 */
data class DeviceCapabilities(
    val sdk: Int,
    val pageSizeBytes: Long,
    val is16KbPage: Boolean,
    val notificationPermission: Boolean,
    val notificationsEnabled: Boolean,
    val exactAlarms: Boolean,
    val overlayAllowed: Boolean,
    val accessibilityEnabled: Boolean,
) {
    /** 一行可读摘要(reminder.log / selfcheck.log 用)。 */
    fun summary(): String = buildString {
        append("cap: sdk=").append(sdk)
        append(" page=").append(pageSizeBytes).append(if (is16KbPage) "(16K)" else "")
        append(" notifPerm=").append(notificationPermission)
        append(" notifOn=").append(notificationsEnabled)
        append(" exactAlarm=").append(exactAlarms)
        append(" overlay=").append(overlayAllowed)
        append(" a11y=").append(accessibilityEnabled)
    }
}

object CapabilityProbe {
    fun probe(context: Context): DeviceCapabilities {
        val page = AndroidCompat.pageSizeBytes()
        val notificationPermission = if (AndroidCompat.sdkInt >= Build.VERSION_CODES.TIRAMISU) {
            context.checkSelfPermission("android.permission.POST_NOTIFICATIONS") == PackageManager.PERMISSION_GRANTED
        } else true
        val notificationsEnabled = runCatching {
            context.getSystemService(NotificationManager::class.java).areNotificationsEnabled()
        }.getOrDefault(false)
        val overlayAllowed = runCatching { Settings.canDrawOverlays(context) }.getOrDefault(false)
        val accessibilityEnabled = runCatching {
            Settings.Secure.getInt(context.contentResolver, Settings.Secure.ACCESSIBILITY_ENABLED, 0) == 1
        }.getOrDefault(false)
        return DeviceCapabilities(
            sdk = AndroidCompat.sdkInt,
            pageSizeBytes = page,
            is16KbPage = page == 16384L,
            notificationPermission = notificationPermission,
            notificationsEnabled = notificationsEnabled,
            exactAlarms = runCatching { AndroidCompat.canScheduleExactAlarms(context) }.getOrDefault(false),
            overlayAllowed = overlayAllowed,
            accessibilityEnabled = accessibilityEnabled,
        )
    }
}
