package com.wangzan101.mika.task

import com.wangzan101.mika.compat.AndroidCompat

import android.app.NotificationChannel
import android.app.NotificationManager
import android.content.Context
import android.content.Intent
import android.os.Build
import com.wangzan101.mika.R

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
    private const val EXTRA_FOLLOW_UP = "follow_up"
    private const val KEY_RINGTONE = "ringtone_uri"
    private const val KEY_ACK_UNLOCK = "ack_on_unlock"
    private const val KEY_CHIME = "chime_seconds"
    private const val KEY_GAP = "gap_seconds"
    private const val KEY_ROUNDS = "rounds"
    private const val KEY_FOLLOW_UP = "follow_up_minutes"

    /** 指定「不响铃」时的取值。 */
    const val SILENT = "silent"

    /** 默认 10 分钟后再补一次。 */
    const val DEFAULT_FOLLOW_UP_MINUTES = 10
    const val DEFAULT_CHIME_SECONDS = 15
    const val DEFAULT_GAP_SECONDS = 20
    const val DEFAULT_ROUNDS = 5

    /** 默认开:用户要的就是「到点念出来」,不念就只是个通知。 */
    fun enabled(context: Context): Boolean =
        prefs(context).getBoolean(KEY_ENABLED, true)

fun setEnabled(context: Context, on: Boolean) {
prefs(context).edit().putBoolean(KEY_ENABLED, on).apply()
}

/** 系统是否允许本 App 修改免打扰策略（允许「提醒播报」在静音/震动时打扰）。 */
fun dndAccessGranted(context: Context): Boolean = runCatching {
if (Build.VERSION.SDK_INT < Build.VERSION_CODES.M) return@runCatching false
context.getSystemService(NotificationManager::class.java)?.isNotificationPolicyAccessGranted == true
}.getOrDefault(false)

/** 「提醒播报」通知类别当前是否允许打扰。 */
fun bypassDnd(context: Context): Boolean = runCatching {
if (Build.VERSION.SDK_INT < Build.VERSION_CODES.O) return@runCatching false
context.getSystemService(NotificationManager::class.java)
?.getNotificationChannel(ReminderVoiceService.CHANNEL_ID)?.canBypassDnd() == true
}.getOrDefault(false)

/**
* 打开/关闭「提醒播报」类别的允许打扰。
* 系统要求先授予 DND 访问权限；没权限时返回 false，界面应先引导到系统授权页。
*/
fun setBypassDnd(context: Context, enabled: Boolean): Boolean = runCatching {
if (Build.VERSION.SDK_INT < Build.VERSION_CODES.O) return@runCatching false
val manager = context.getSystemService(NotificationManager::class.java) ?: return@runCatching false
var channel = manager.getNotificationChannel(ReminderVoiceService.CHANNEL_ID)
if (channel == null) {
channel = NotificationChannel(
ReminderVoiceService.CHANNEL_ID,
context.getString(R.string.reminder_voice_channel),
NotificationManager.IMPORTANCE_HIGH,
).apply { setShowBadge(false) }
manager.createNotificationChannel(channel)
}
channel.setBypassDnd(enabled)
manager.createNotificationChannel(channel)
manager.getNotificationChannel(ReminderVoiceService.CHANNEL_ID)?.canBypassDnd() == enabled
}.getOrDefault(false)

    /** 解锁手机就算「已收到」:闹钟式提醒里这是最顺手的确认方式,默认开。 */
    fun ackOnUnlock(context: Context): Boolean =
        prefs(context).getBoolean(KEY_ACK_UNLOCK, true)

    fun setAckOnUnlock(context: Context, on: Boolean) {
        prefs(context).edit().putBoolean(KEY_ACK_UNLOCK, on).apply()
    }

    /** 每轮开头响多久铃声(秒)。 */
    fun chimeSeconds(context: Context): Int = prefs(context).getInt(KEY_CHIME, DEFAULT_CHIME_SECONDS)

    fun setChimeSeconds(context: Context, seconds: Int) {
        prefs(context).edit().putInt(KEY_CHIME, seconds.coerceIn(1, 60)).apply()
    }

    /** 两轮之间隔多久(秒)。 */
    fun gapSeconds(context: Context): Int = prefs(context).getInt(KEY_GAP, DEFAULT_GAP_SECONDS)

    fun setGapSeconds(context: Context, seconds: Int) {
        prefs(context).edit().putInt(KEY_GAP, seconds.coerceIn(5, 300)).apply()
    }

    /** 最多重复几轮。 */
    fun rounds(context: Context): Int = prefs(context).getInt(KEY_ROUNDS, DEFAULT_ROUNDS)

    fun setRounds(context: Context, rounds: Int) {
        prefs(context).edit().putInt(KEY_ROUNDS, rounds.coerceIn(1, 10)).apply()
    }

    /** 提醒铃声:null=跟随系统闹钟铃声;[SILENT]=不响铃,直接念。 */
    fun ringtoneUri(context: Context): String? =
        prefs(context).getString(KEY_RINGTONE, null)

    fun setRingtoneUri(context: Context, uri: String?) {
        prefs(context).edit().apply {
            if (uri == null) remove(KEY_RINGTONE) else putString(KEY_RINGTONE, uri)
        }.apply()
    }

    /** 没确认就再提醒一次:分钟后补响一轮;0 表示不补。 */
    fun followUpMinutes(context: Context): Int =
        prefs(context).getInt(KEY_FOLLOW_UP, DEFAULT_FOLLOW_UP_MINUTES)

    fun setFollowUpMinutes(context: Context, minutes: Int) {
        prefs(context).edit().putInt(KEY_FOLLOW_UP, minutes.coerceIn(0, 60)).apply()
    }

    /** 念一遍;失败会在服务里退回系统 TTS。[preview] 只播一轮,用来试跑链路。 */
    fun speak(context: Context, text: String, preview: Boolean = false, followUp: Boolean = false) {
        if (text.isBlank()) return
        val intent = Intent(context.applicationContext, ReminderVoiceService::class.java)
            .putExtra(EXTRA_TEXT, text)
            .putExtra(EXTRA_PREVIEW, preview)
            .putExtra(EXTRA_FOLLOW_UP, followUp)
        runCatching {
            if (AndroidCompat.supportsForegroundServiceStart()) {
                context.applicationContext.startForegroundService(intent)
            } else {
                context.applicationContext.startService(intent)
            }
        }
    }

    internal fun textOf(intent: Intent): String? = intent.getStringExtra(EXTRA_TEXT)

    /** 是不是「试跑」:只播一轮、不等确认,播完自己停。 */
    internal fun previewOf(intent: Intent): Boolean = intent.getBooleanExtra(EXTRA_PREVIEW, false)

    /** 这次是不是「补响」的那次:补响不再继续排下一次。 */
    internal fun followUpOf(intent: Intent): Boolean = intent.getBooleanExtra(EXTRA_FOLLOW_UP, false)

    private fun prefs(context: Context) =
        context.applicationContext.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
}
