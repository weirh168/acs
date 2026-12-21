package com.wangzan101.mika.task

import android.content.Context
import android.content.SharedPreferences
import android.net.ConnectivityManager
import android.net.NetworkCapabilities

/**
 * 现在有没有 Wi-Fi。
 *
 * ACS 的手机助手走**无线调试**(本机 adbd + TLS),Android 只在有 Wi-Fi 时把它拉起来;
 * 只剩移动数据时助手连不上。手机操作本身不一定要助手:无障碍直读主屏这条路和网络无关。
 *
 * 所以各处用这个判断决定「要不要自动退回主屏操作」,让用户在外面只有流量时也能用。
 */
object WifiProbe {
    private const val PREFS = "wifi_probe"
    private const val KEY_FORCE_OFF = "force_off"

    fun available(context: Context): Boolean {
        // 测试用的强制开关:置为 true 时假装没有 Wi-Fi,用来验证「只有流量」那条路,
        // 而不用真的断掉无线调试(否则 adb 自己先掉了,没法看证据)。
        if (forcedOff(context)) return false
        return runCatching {
            val cm = context.getSystemService(ConnectivityManager::class.java) ?: return true
            @Suppress("DEPRECATION")
            cm.allNetworks.any {
                cm.getNetworkCapabilities(it)?.hasTransport(NetworkCapabilities.TRANSPORT_WIFI) == true
            }
        }.getOrDefault(true)
    }

    internal fun forcedOff(context: Context): Boolean = prefs(context).getBoolean(KEY_FORCE_OFF, false)

    /** 只给 adb 测试钩子用。 */
    internal fun setForcedOff(context: Context, on: Boolean) {
        prefs(context).edit().putBoolean(KEY_FORCE_OFF, on).apply()
    }

    private fun prefs(context: Context): SharedPreferences =
        context.applicationContext.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
}
