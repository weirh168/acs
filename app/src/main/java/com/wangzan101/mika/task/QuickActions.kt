package com.wangzan101.mika.task

import android.content.Context
import android.content.Intent
import android.hardware.camera2.CameraManager
import android.media.AudioManager
import android.net.Uri
import android.provider.AlarmClock
import android.provider.ContactsContract
import android.provider.MediaStore
import android.provider.Settings
import android.view.KeyEvent
import com.wangzan101.mika.core.agent.LatencyTrace
import java.util.Calendar

/**
 * P1 快路径:明确的单步指令直接调系统 API,不进主循环(模型首 token 要 1 秒以上)。
 * 规则判断在 [QuickRules](纯函数、可单测);这里只负责把判定结果落到系统 API 上。
 */
object QuickActions {
    /**
     * 快路径的结果。
     *
     * [verified] 只能由**探针**写成 true：动作发出去了不等于做成了，
     * 以前这里一律当成功（TaskRun 里写死 verified = true），正是"执行者自己填成功"。
     * 没有判据的动作一律 verified=false，如实标成"未核实"。
     */
    data class Hit(
        val answer: String,
        val action: String,
        val verified: Boolean = false,
        val note: String? = null,
    )

    private val SETTINGS_ACTION = mapOf(
        "wlan" to Settings.ACTION_WIFI_SETTINGS, "无线网络" to Settings.ACTION_WIFI_SETTINGS, "无线" to Settings.ACTION_WIFI_SETTINGS,
        "wifi" to Settings.ACTION_WIFI_SETTINGS, "蓝牙" to Settings.ACTION_BLUETOOTH_SETTINGS, "显示" to Settings.ACTION_DISPLAY_SETTINGS,
        "亮度" to Settings.ACTION_DISPLAY_SETTINGS, "声音" to Settings.ACTION_SOUND_SETTINGS, "音量" to Settings.ACTION_SOUND_SETTINGS,
        "电池" to Settings.ACTION_BATTERY_SAVER_SETTINGS, "存储" to Settings.ACTION_INTERNAL_STORAGE_SETTINGS,
        "位置" to Settings.ACTION_LOCATION_SOURCE_SETTINGS, "定位" to Settings.ACTION_LOCATION_SOURCE_SETTINGS,
        "应用管理" to Settings.ACTION_APPLICATION_SETTINGS, "通知" to Settings.ACTION_SETTINGS,
        "勿扰" to Settings.ACTION_SETTINGS, "免打扰" to Settings.ACTION_SETTINGS,
        "日期" to Settings.ACTION_DATE_SETTINGS, "时间" to Settings.ACTION_DATE_SETTINGS,
        "语言" to Settings.ACTION_LOCALE_SETTINGS, "输入法" to Settings.ACTION_INPUT_METHOD_SETTINGS,
        "辅助功能" to Settings.ACTION_ACCESSIBILITY_SETTINGS, "开发者选项" to Settings.ACTION_APPLICATION_DEVELOPMENT_SETTINGS,
        "飞行模式" to Settings.ACTION_AIRPLANE_MODE_SETTINGS,
    )

    fun tryRun(ctx: Context, goal: String): Hit? {
        val m = QuickRules.match(goal) ?: return null
        return runCatching { perform(ctx, m) }.getOrNull()
    }

    private fun perform(ctx: Context, m: QuickRules.Match): Hit? = when (m.kind) {
        "link" -> {
            ctx.startActivity(Intent(Intent.ACTION_VIEW, Uri.parse(m.arg)).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
            LatencyTrace.markOnce("fastpath.link")
            Hit("已打开链接", "link")
        }
        "nav" -> {
            ctx.startActivity(
                Intent(Intent.ACTION_VIEW, Uri.parse("geo:0,0?q=" + Uri.encode(m.arg))).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK),
            )
            LatencyTrace.markOnce("fastpath.nav")
            Hit("正在导航到" + m.arg, "nav")
        }
        "alarm" -> {
            val parts = m.arg.split(":")
            val hour = parts[0].toInt()
            val minute = parts.getOrElse(1) { "0" }.toInt()
            val at = Calendar.getInstance().apply {
                set(Calendar.HOUR_OF_DAY, hour); set(Calendar.MINUTE, minute); set(Calendar.SECOND, 0)
                if (timeInMillis <= System.currentTimeMillis()) add(Calendar.DAY_OF_YEAR, 1)
            }
            ctx.startActivity(
                Intent(AlarmClock.ACTION_SET_ALARM)
                    .putExtra(AlarmClock.EXTRA_HOUR, at.get(Calendar.HOUR_OF_DAY))
                    .putExtra(AlarmClock.EXTRA_MINUTES, at.get(Calendar.MINUTE))
                    .putExtra(AlarmClock.EXTRA_SKIP_UI, true)
                    .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK),
            )
            LatencyTrace.markOnce("fastpath.alarm")
            val h = at.get(Calendar.HOUR_OF_DAY)
            val min = at.get(Calendar.MINUTE)
            val criteria = com.wangzan101.mika.core.macro.Criteria.Alarm(h, min)

            // 验一次：最多等约 2 秒（闹钟是异步落库的）
            fun attempt(): com.wangzan101.mika.core.macro.CriteriaJudge.Report {
                var r = com.wangzan101.mika.macro.CriteriaProbe.check(ctx, criteria)
                repeat(4) {
                    if (r.verdict == com.wangzan101.mika.core.macro.CriteriaJudge.Verdict.Done) return@repeat
                    Thread.sleep(500)
                    r = com.wangzan101.mika.macro.CriteriaProbe.check(ctx, criteria)
                }
                return r
            }
            var report = attempt()

            // 复核没过 → **换条路子重试一次**（重新发一次请求，而不是原地干等）
            if (report.verdict != com.wangzan101.mika.core.macro.CriteriaJudge.Verdict.Done) {
                com.wangzan101.mika.core.agent.LatencyTrace.markOnce("fastpath.alarm.retry")
                ctx.startActivity(
                    Intent(AlarmClock.ACTION_SET_ALARM)
                        .putExtra(AlarmClock.EXTRA_HOUR, h)
                        .putExtra(AlarmClock.EXTRA_MINUTES, min)
                        .putExtra(AlarmClock.EXTRA_SKIP_UI, true)
                        .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK),
                )
                Thread.sleep(800)
                report = attempt()
            }
            val ok = report.verdict == com.wangzan101.mika.core.macro.CriteriaJudge.Verdict.Done
            Hit(
                answer = if (ok) {
                    "闹钟已设为 " + String.format("%02d:%02d", h, min)
                } else {
                    "闹钟没设上：" + report.detail
                },
                action = "alarm",
                verified = ok,
                note = if (ok) null else report.retryHint,
            )
        }
        "timer" -> {
            ctx.startActivity(
                Intent(AlarmClock.ACTION_SET_TIMER)
                    .putExtra(AlarmClock.EXTRA_LENGTH, m.arg.toInt())
                    .putExtra(AlarmClock.EXTRA_SKIP_UI, true)
                    .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK),
            )
            LatencyTrace.markOnce("fastpath.timer")
            Hit("计时器已设为 " + m.arg + " 秒", "timer")
        }
        "settings" -> {
            val action = SETTINGS_ACTION[m.arg] ?: Settings.ACTION_SETTINGS
            ctx.startActivity(Intent(action).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
            LatencyTrace.markOnce("fastpath.settings")
            Hit("已打开设置页", "settings")
        }
        "media" -> {
            val key = when (m.arg) {
                "play" -> KeyEvent.KEYCODE_MEDIA_PLAY
                "pause" -> KeyEvent.KEYCODE_MEDIA_PAUSE
                "next" -> KeyEvent.KEYCODE_MEDIA_NEXT
                else -> KeyEvent.KEYCODE_MEDIA_PREVIOUS
            }
            val am = ctx.getSystemService(Context.AUDIO_SERVICE) as AudioManager
            am.dispatchMediaKeyEvent(KeyEvent(KeyEvent.ACTION_DOWN, key))
            am.dispatchMediaKeyEvent(KeyEvent(KeyEvent.ACTION_UP, key))
            LatencyTrace.markOnce("fastpath.media")
            Hit("已执行", "media")
        }
        "torch" -> {
            val cm = ctx.getSystemService(Context.CAMERA_SERVICE) as CameraManager
            val id = cm.cameraIdList.firstOrNull { cid ->
                cm.getCameraCharacteristics(cid).get(android.hardware.camera2.CameraCharacteristics.FLASH_INFO_AVAILABLE) == true
            } ?: return null
            cm.setTorchMode(id, m.arg == "on")
            LatencyTrace.markOnce("fastpath.torch")
            Hit(if (m.arg == "on") "手电筒已打开" else "手电筒已关闭", "torch")
        }
        "volume" -> {
            val am = ctx.getSystemService(Context.AUDIO_SERVICE) as AudioManager
            val max = am.getStreamMaxVolume(AudioManager.STREAM_MUSIC)
            val now = am.getStreamVolume(AudioManager.STREAM_MUSIC)
            val next = m.arg.toIntOrNull()?.let { Math.round(max * it / 100f) } ?: when (m.arg) {
                "调大" -> (now + max / 5).coerceAtMost(max)
                "调小" -> (now - max / 5).coerceAtLeast(0)
                "最大" -> max
                else -> 0
            }
            am.setStreamVolume(AudioManager.STREAM_MUSIC, next, 0)
            LatencyTrace.markOnce("fastpath.volume")
            val got = am.getStreamVolume(AudioManager.STREAM_MUSIC)
            Hit(
                answer = if (got == next) "媒体音量已调到 $got" else "音量没调到位（现在是 $got，想调成 $next）",
                action = "volume",
                verified = got == next,
            )
        }
        "camera" -> {
            ctx.startActivity(Intent(MediaStore.INTENT_ACTION_STILL_IMAGE_CAMERA).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
            LatencyTrace.markOnce("fastpath.camera")
            Hit("已打开相机", "camera")
        }
        "contact" -> {
            val uri = Uri.withAppendedPath(ContactsContract.CommonDataKinds.Phone.CONTENT_FILTER_URI, Uri.encode(m.arg))
            var number: String? = null
            ctx.contentResolver.query(uri, arrayOf(ContactsContract.CommonDataKinds.Phone.NUMBER), null, null, null)?.use { c ->
                if (c.moveToFirst()) number = c.getString(0)
            }
            val n = number ?: return null
            ctx.startActivity(Intent(Intent.ACTION_DIAL, Uri.parse("tel:" + n.replace(" ", ""))).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
            LatencyTrace.markOnce("fastpath.call")
            Hit("正在呼叫" + m.arg, "call")
        }
        "dial" -> {
            ctx.startActivity(Intent(Intent.ACTION_DIAL, Uri.parse("tel:" + m.arg)).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
            LatencyTrace.markOnce("fastpath.dial")
            Hit("正在拨号 " + m.arg, "dial")
        }
        "open" -> {
            val pm = ctx.packageManager
            val apps = pm.getInstalledApplications(0)
            val hit = apps.firstOrNull { it.loadLabel(pm).toString().equals(m.arg, ignoreCase = true) }
                ?: apps.firstOrNull { it.loadLabel(pm).toString().contains(m.arg, ignoreCase = true) }
                ?: return null
            val launch = pm.getLaunchIntentForPackage(hit.packageName) ?: return null
            ctx.startActivity(launch.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
            LatencyTrace.markOnce("fastpath.open")
            // 点开不等于打开了：读前台包名，最多等 2 秒
            fun waitFront(): String? {
                var f: String? = null
                repeat(10) {
                    f = com.wangzan101.mika.cap.phone.a11y.ScreenAccessibility.instance.value
                        ?.rootInActiveWindow?.packageName?.toString()
                    if (f == hit.packageName) return@repeat
                    Thread.sleep(200)
                }
                return f
            }
            var front = waitFront()
            if (front != hit.packageName) {
                // 换条路子：再启动一次（有些机型第一次启动会被系统拦）
                runCatching { ctx.startActivity(launch.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)) }
                Thread.sleep(600)
                front = waitFront()
            }
            val opened = front == hit.packageName
            Hit(
                answer = if (opened) "已打开" + hit.loadLabel(pm) else "没打开" + hit.loadLabel(pm) + "（前台是 " + front + "）",
                action = "open",
                verified = opened,
                note = if (opened) null else "换条路子：确认该应用可启动，或先回到桌面再点",
            )
        }
        else -> null
    }
}
