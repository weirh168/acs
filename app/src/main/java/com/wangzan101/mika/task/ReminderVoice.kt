package com.wangzan101.mika.task

import android.content.Context
import android.content.Intent
import android.os.Build

/**
 * 「仅提醒」类定时任务的语音播报。
 *
 * 开关存在本机偏好里;真正的播放在 [ReminderVoiceService] 里做——闹钟是广播唤起的,
 * 在广播里直接连实时语音再播八秒会 ANR,所以要起一个前台服务把这段活接过去。
 */
object ReminderVoice {
    private const val PREFS = "reminder_voice"
    private const val KEY_ENABLED = "speak_enabled"
    private const val EXTRA_TEXT = "text"
    private const val EXTRA_PREVIEW = "preview"
    private const val KEY_RINGTONE = "ringtone_uri"
    private const val KEY_ACK_UNLOCK = "ack_on_unlock"

    /** 指定「不响铃」时的取值。 */
    const val SILENT = "silent"

    /** 默认开:用户要的就是「到点念出来」,不念就只是个通知。 */
    fun enabled(context: Context): Boolean =
        prefs(context).getBoolean(KEY_ENABLED, true)

    fun setEnabled(context: Context, on: Boolean) {
        prefs(context).edit().putBoolean(KEY_ENABLED, on).apply()
    }

    /** 解锁手机就算「已收到」:闹钟式提醒里这是最顺手的确认方式,默认开。 */
    fun ackOnUnlock(context: Context): Boolean =
        prefs(context).getBoolean(KEY_ACK_UNLOCK, true)

    fun setAckOnUnlock(context: Context, on: Boolean) {
        prefs(context).edit().putBoolean(KEY_ACK_UNLOCK, on).apply()
    }

    /** 提醒铃声:null=跟随系统闹钟铃声;[SILENT]=不响铃,直接念。 */
    fun ringtoneUri(context: Context): String? =
        prefs(context).getString(KEY_RINGTONE, null)

    fun setRingtoneUri(context: Context, uri: String?) {
        prefs(context).edit().apply {
            if (uri == null) remove(KEY_RINGTONE) else putString(KEY_RINGTONE, uri)
        }.apply()
    }

    /** 念一遍;失败会在服务里退回系统 TTS。[preview] 只播一轮,用来试跑链路。 */
    fun speak(context: Context, text: String, preview: Boolean = false) {
        if (text.isBlank()) return
        val intent = Intent(context.applicationContext, ReminderVoiceService::class.java)
            .putExtra(EXTRA_TEXT, text)
            .putExtra(EXTRA_PREVIEW, preview)
        runCatching {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
                context.applicationContext.startForegroundService(intent)
            } else {
                context.applicationContext.startService(intent)
            }
        }
    }

    internal fun textOf(intent: Intent): String? = intent.getStringExtra(EXTRA_TEXT)

    /** 是不是「试跑」:只播一轮、不等确认,播完自己停。 */
    internal fun previewOf(intent: Intent): Boolean = intent.getBooleanExtra(EXTRA_PREVIEW, false)

    private fun prefs(context: Context) =
        context.applicationContext.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
}
