package com.wangzan101.mika.task

import android.content.BroadcastReceiver
import android.content.Context
import kotlinx.coroutines.launch
import android.content.Intent
import android.os.Binder
import android.util.Log

/**
 * 1.55:从电脑/自动化直接触发一次任务(adb shell am broadcast -a com.wangzan101.mika.TASK --es text "…")。
 * 只接受 shell(2000)、root(0)、系统(1000) 发来的广播;别的 App 发的一律忽略。
 * 用来在真机上快速验证「任务 → 录路线 → 做法页」这条链,不用手点输入框。
 */
class TaskTriggerReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        note(context, "recv action=" + intent.action + " uid=" + Binder.getCallingUid())
        // ACS-6 HARDENED 构建关闭这条 ADB 调试桥；清单里也会同时把 exported 置为 false。
        if (com.wangzan101.mika.BuildConfig.HARDENED) return
        // 闸门必须放在最前面:下面的分支都会提前 return,校验放在后面等于没校验
        // (曾经的样子:任意应用发一条 TASK_FIRE 就能起任务/触发无线配对)
        val caller = Binder.getCallingUid()
        if (caller != 2000 && caller != 0 && caller != 1000 && caller != android.os.Process.myUid()) {
            note(context, "reject uid=" + caller)
            return
        }
        // 1.81:开关「看图定位已验证」——跳过红框复看,快一倍;也用来做接地对照实验
        if (intent.action == GROUND_VERIFIED) {
            val on = intent.getBooleanExtra("on", true)
            val ok = runCatching { com.wangzan101.mika.settings.ProviderStore.get(context).setVisionGroundingVerified(on) }.isSuccess
            note(context, "ground_verified=" + on + " ok=" + ok)
            return
        }
        // 2.1:实测过一通真实通话后,允许用广播记下「双向音频已验证」
        if (intent.getStringExtra("cmd") == "call_audio_verified") {
            val on = intent.getBooleanExtra("on", true)
            val app = context.applicationContext as? com.wangzan101.mika.MikaApp
            if (app == null) { note(context, "call_audio_verified=no-app"); return }
            kotlinx.coroutines.CoroutineScope(kotlinx.coroutines.Dispatchers.Main).launch {
                val res = runCatching { app.calls.setAudioVerified(on) }
                note(context, "call_audio_verified=" + on + " ok=" + res.isSuccess)
            }
            return
        }
        // 2.2:无线调试配对走广播(code/port),这样能用 adb 把配对做完,不依赖 UI 点击
        if (intent.getStringExtra("cmd") == "pair_wireless") {
            val code = intent.getStringExtra("code")?.trim().orEmpty()
            if (code.isEmpty()) { note(context, "pair_wireless=no-code"); return }
            val port = intent.getIntExtra("port", 0).takeIf { it > 0 }
            val services = com.wangzan101.mika.cap.phone.PhoneServices.of(context)
            if (services == null) { note(context, "pair_wireless=no-services"); return }
            kotlinx.coroutines.CoroutineScope(kotlinx.coroutines.Dispatchers.Main).launch {
                runCatching {
                    services.pairing.begin()
                    services.pairing.pair(code, port)
                    note(context, "pair_wireless ok code=" + code + " port=" + (port ?: 0))
                }.onFailure { note(context, "pair_wireless failed: " + it) }
            }
            return
        }
        if (intent.action == FIRE) {
            val text = intent.getStringExtra("text")?.trim().orEmpty()
            if (text.isEmpty()) return
            runCatching { TaskService.start(context, text) }
                .onSuccess { note(context, "task submitted from alarm") }
                .onFailure { note(context, "task start failed: " + it) }
            return
        }
        val uid = Binder.getCallingUid()
        val goal = intent.getStringExtra("text")?.trim().orEmpty()
        Log.i(TAG, "trigger uid=" + uid + " goal=" + goal.take(60))
        // 1.73:HONOR 上 shell 发来的广播在 onReceive 里 getCallingUid() 报的是本应用自己的 uid,也放行;其他 App 的 uid 仍拒。
        if (uid != 2000 && uid != 0 && uid != 1000 && uid != android.os.Process.myUid()) {
            Log.w(TAG, "ignored: sender uid " + uid)
            return
        }
        if (intent.getStringExtra("cmd") == "ground_verified") {
            val on = intent.getBooleanExtra("on", true)
            val ok = runCatching { com.wangzan101.mika.settings.ProviderStore.get(context).setVisionGroundingVerified(on) }.isSuccess
            note(context, "ground_verified=" + on + " ok=" + ok)
            return
        }
        if (goal.isEmpty()) return
        // 1.68:后台广播里直接 startForegroundService 在 Android 12+ 会被拒;
        // 先挂一个 1 秒后的闹钟,再从闹钟广播里起服务(闹钟属于系统豁免场景)。
        // 2.14:先直接起服务(前台/预热时能成),失败再退到闹钟。闹钟在 Doze 下会拖到 2 分钟以上。
        if (runCatching { TaskService.start(context, goal); true }.getOrElse { false }) {
            note(context, "task started directly")
            return
        }

        val fire = Intent(context, TaskTriggerReceiver::class.java).setAction(FIRE).putExtra("text", goal)
        val pi = android.app.PendingIntent.getBroadcast(
            context, goal.hashCode(), fire,
            android.app.PendingIntent.FLAG_UPDATE_CURRENT or android.app.PendingIntent.FLAG_IMMUTABLE,
        )
        val am = context.getSystemService(Context.ALARM_SERVICE) as android.app.AlarmManager
        note(context, "scheduling alarm uid=" + uid)
        runCatching { am.setExactAndAllowWhileIdle(android.app.AlarmManager.RTC_WAKEUP, System.currentTimeMillis() + 1000, pi) }
            .onSuccess { note(context, "exact alarm set") }
            .onFailure {
                note(context, "exact failed: " + it)
                runCatching { am.setAndAllowWhileIdle(android.app.AlarmManager.RTC_WAKEUP, System.currentTimeMillis() + 1000, pi) }
                    .onSuccess { note(context, "inexact alarm set") }
                    .onFailure { e2 -> note(context, "alarm failed: " + e2) }
            }
    }

    /** 1.72:收到广播/闹钟/起服务失败都写进外部文件;HONOR 上 logcat 是空的也能查。 */
    private fun note(context: Context, text: String) {
        runCatching {
            val dir = context.getExternalFilesDir(null) ?: context.filesDir
            java.io.File(dir, "trigger.log").appendText(System.currentTimeMillis().toString() + " " + text + "\n")
        }
    }

    private companion object {
        const val TAG = "MikaTaskTrigger"
        const val FIRE = "com.wangzan101.mika.TASK_FIRE"
        const val GROUND_VERIFIED = "com.wangzan101.mika.GROUND_VERIFIED"
    }
}
