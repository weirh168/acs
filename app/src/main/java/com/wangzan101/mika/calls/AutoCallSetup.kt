package com.wangzan101.mika.calls

import android.Manifest
import android.app.Activity
import android.content.Context
import android.content.pm.PackageManager
import android.os.Build
import com.wangzan101.mika.MikaApp

/**
 * ACS-8 的零设置入口。
 *
 * 自动接听已停用：保留通话能力，但不再在启动时自动打开 AI 接听。
 * 运行时权限仍需系统弹窗，用户点一次允许；这是 Android 的硬约束。
* 只使用 shell 助手的系统通话音频（能把 AI 写进通话上行，对方才能听到）。
* 本地免提路径只在本机扬声器出声，不能用于这种方式，已关闭。
 */
object AutoCallSetup {
  private const val PREFS = "mika_auto_call"
  private const val PERMISSION_ASKED = "permission_asked"
  const val AUTO_PERMISSION_REQUEST = 9101

  fun ensure(app: MikaApp) {
    val calls = app.calls
    val current = calls.settings.state.value
    val next = current.copy(
      enabled = false,
      autoAnswer = false,
    )
    runCatching { calls.settings.save(next) }
    runCatching {
      app.getSharedPreferences(CallGuard.PREFS, Context.MODE_PRIVATE).edit()
        .putBoolean("standby_authorized_by_user", false)
        .putBoolean("always_on_v1", false)
        .putBoolean("user_disabled", true)
        .apply()
    }
    // 本地免提路径不能把 AI 音频写进蜂窝通话上行，对方听不到声音。
    // 零设置版只走 shell 助手的系统通话音频主链路；没有助手时宁可不接，也不静音自动接。
    runCatching { AcousticAnswer.setEnabled(app, false) }
  }

  fun requestPermissionsOnce(activity: Activity) {
    val prefs = activity.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
    if (prefs.getBoolean(PERMISSION_ASKED, false)) return
    val wanted = mutableListOf(
      Manifest.permission.READ_PHONE_STATE,
      Manifest.permission.CALL_PHONE,
      Manifest.permission.READ_CALL_LOG,
      Manifest.permission.ANSWER_PHONE_CALLS,
      Manifest.permission.RECORD_AUDIO,
    )
    if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
      wanted += Manifest.permission.POST_NOTIFICATIONS
    }
    val missing = wanted.filter {
      activity.checkSelfPermission(it) != PackageManager.PERMISSION_GRANTED
    }
    if (missing.isEmpty()) {
      prefs.edit().putBoolean(PERMISSION_ASKED, true).apply()
      return
    }
    prefs.edit().putBoolean(PERMISSION_ASKED, true).apply()
    activity.requestPermissions(missing.toTypedArray(), AUTO_PERMISSION_REQUEST)
  }
}
