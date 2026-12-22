package com.wangzan101.mika.task

import com.wangzan101.mika.compat.AndroidCompat

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.os.Build
import com.wangzan101.mika.BuildConfig
import java.io.File

/**
 * 提醒播报的测试入口,只给电脑用(adb):
 *
 *   adb shell am broadcast -a com.wangzan101.mika.action.TEST_REMINDER_VOICE \
 *       -f 0x00000020 --es text '吃药提醒'
 *
 * 只接受 shell(uid 2000)或 root 发来的广播,普通应用发不过来。
 * 这台 ROM 把 logcat 对 shell 关了(0 B readable),所以探针结果同时写到
 * Android/data/<pkg>/files/voice-probe.txt,用 adb 读:
 *
 *   adb shell cat /sdcard/Android/data/com.wangzan101.mika.mod.a3/files/voice-probe.txt
 *
 * 探针只在测试广播之后写一次,正常到点的提醒不产生这个文件。
 */
class ReminderVoiceTestReceiver : BroadcastReceiver() {
override fun onReceive(context: Context, intent: Intent) {
if (BuildConfig.HARDENED) return
// 测试钩子:强制「没有 Wi-Fi」,用来验证只有流量时的手机操作回退
        if (intent.action == ACTION_FORCE_NO_WIFI) {
            val on = intent.getBooleanExtra("on", true)
            WifiProbe.setForcedOff(context, on)
            ReminderLog.append(context, "test: force no-wifi=" + on)
            return
        }

        // --ei followUp 1 把「没确认就再提醒」的间隔改成 1 分钟,方便验证;不带 text 时只改设置
        if (intent.hasExtra("followUp")) {
            ReminderVoice.setFollowUpMinutes(context, intent.getIntExtra("followUp", ReminderVoice.DEFAULT_FOLLOW_UP_MINUTES))
            ReminderLog.append(context, "test: followUpMinutes=" + ReminderVoice.followUpMinutes(context))
        }

        if (intent.getStringExtra("ack") == "true") {
            // 模拟机主点「已收到」:停掉正在重复的服务
            // 和通知上的「已收到」完全同一条路径
            context.startService(android.content.Intent(context, ReminderVoiceService::class.java).setAction(ReminderVoiceService.ACTION_ACK))
            return
        }
        val text = intent.getStringExtra("text")?.takeIf { it.isNotBlank() } ?: return
        armed = true
        probe(context, "test: sentFromUid=${senderUid()} action=${intent.action}")
        // --ez preview true 走「试跑」:只播一轮,和计划页那个按钮同一条路径
        val preview = intent.getBooleanExtra("preview", false)
        runCatching { ReminderVoice.speak(context, text, preview = preview) }
            .onFailure { probe(context, "speak threw: ${it.javaClass.simpleName}: ${it.message}") }
    }

    private fun senderUid(): Int =
        if (Build.VERSION.SDK_INT >= 34 && AndroidCompat.supportsBroadcastSenderUid()) sentFromUid else -1

    private fun fromShell(): Boolean =
        if (AndroidCompat.supportsBroadcastSenderUid()) senderUid() in intArrayOf(0, 2000) else false

    companion object {
        const val ACTION_FORCE_NO_WIFI = "com.wangzan101.mika.action.FORCE_NO_WIFI"
        /** 只有测试广播之后才写探针,免得给正常提醒留下文件。 */
        @Volatile var armed: Boolean = false

        fun probe(context: Context, line: String) {
            // 先无条件写进常开日志:正常提醒也要留痕,否则事后无法解释「没响」
            ReminderLog.append(context, line)
            if (!armed) return
            runCatching {
                val dir = context.getExternalFilesDir(null) ?: context.filesDir
                File(dir, "voice-probe.txt").appendText(line + "\n")
            }
        }

        fun disarm() { armed = false }
    }
}
