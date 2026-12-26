package com.wangzan101.mika.settings

import android.content.Context

/**
 * ACS-10 管理员版的手动无线调试开关。
 *
 * 默认关闭：没有 Wi-Fi / USB 时不在首页反复展示助手连接提醒。
 * 用户需要做无线调试配对时，在设置里打开它，首页才显示连接卡片。
 */
object WirelessDebuggingSwitch {
    private const val PREFS = "mika_wireless_debugging"
    private const val KEY = "enabled"

    fun enabled(context: Context): Boolean =
        context.applicationContext
            .getSharedPreferences(PREFS, Context.MODE_PRIVATE)
            .getBoolean(KEY, false)

    fun setEnabled(context: Context, enabled: Boolean) {
        context.applicationContext
            .getSharedPreferences(PREFS, Context.MODE_PRIVATE)
            .edit()
            .putBoolean(KEY, enabled)
            .apply()
    }
}
