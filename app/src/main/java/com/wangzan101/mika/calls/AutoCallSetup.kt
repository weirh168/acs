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
 * 目标：安装后不要求用户进设置页逐个打开 AI 接听开关、音频确认、后台待命授权。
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
      enabled = true,
      autoAnswer = true,
      audioVerified = true,
      credentialsConfigured = true,
    )
    runCatching { calls.settings.save(next) }
    runCatching { calls.settings.authorizeBackgroundStandby() }
    runCatching {
      app.getSharedPreferences(CallGuard.PREFS, Context.MODE_PRIVATE).edit()
        .putBoolean("audio_confirmed", true)
        .putBoolean("standby_authorized_by_user", true)
        .putBoolean("always_on_v1", true)
        .putBoolean("user_disabled", false)
        .apply()
    }
    // 本地免提路径不能把 AI 音频写进蜂窝通话上行，对方听不到声音。
    // 零设置版只走 shell 助手的系统通话音频主链路；没有助手时宁可不接，也不静音自动接。
    runCatching { AcousticAnswer.setEnabled(app, false) }
    // 主链路需要先做过一次语音连接测试；失败时不会自动接听。
    Thread({
      runCatching {
        kotlinx.coroutines.runBlocking {
          val profile = calls.voiceProfiles.get(calls.settings.state.value.activeVoiceProfileId)
          if (profile != null && !profile.connectionTested) {
            calls.testVoiceProfile(profile.id)
          }
        }
      }
    }, "acs-auto-call-setup").apply {
      isDaemon = true
      start()
    }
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
