package com.wangzan101.mika.calls

import com.wangzan101.mika.compat.AndroidCompat

import android.app.AlarmManager
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.os.Build
import com.wangzan101.mika.MikaApp
import com.wangzan101.mika.task.ReminderLog
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/**
 * AI 接电话的常开保护。
 *
 * AI 接听是要能接住真实来电的功能,任何一环掉了用户只会在"电话没接"的时候才发现,
 * 所以这里把它做成可自愈的:以下四处任何一处触发都跑一次 [ensure]。
 *
 * - 开机([CallGuardReceiver] 收到 BOOT_COMPLETED)
 * - 解锁(ACTION_USER_PRESENT):锁屏时进程被杀留下的坑,解锁后补
 * - 进程重建([MikaApp] 启动时)
 * - 每 15 分钟巡检一次(alarm):前面三条都可能被系统拦,这条是最后的兜底
 *
 * [ensure] 只做三件事:把两个开关摆回开、把后台待命拉起来、把结果写一行日志。
 * 不做任何"接电话"的动作,来电仍然由 [CallStandbyService] 按规则处理。
 *
 * 每一步都单独兜住异常:任何一步失败都要留下日志,否则下次又变成"电话没接且不知道为什么"。
 */
object CallGuard {

    internal const val PREFS = "mika_call_settings"
    private const val ACTION_CHECK = "com.wangzan101.mika.calls.GUARD_CHECK"
    private const val REQUEST = 90_119
    /** 急救巡检用独立 requestCode：和 15 分钟巡检共用同一个 PendingIntent 时，
     *  后写的会把先写的闹钟时间覆盖掉（实测被覆盖成 15 分钟后）。 */
    private const val REQUEST_SOON = 90_120
    private const val INTERVAL_MS = 15 * 60 * 1000L

    suspend fun ensure(context: Context): String {
        val app = context.applicationContext as? MikaApp ?: return "not-app"
        return withContext(Dispatchers.IO) {
            var prefs = "?"
            var switches = "?"
            var authorized = false
            var standby = false
            var creds = false
            var helper = "?"
            var tries = 0
            var failure: String? = null
            var userDisabled = false
            try {
                // 语音凭据/测试连接是从加密档案派生的,冷启动时还没算出来:先刷新一次再判断,
                // 免得在这个 false 窗口里把"锁屏后自愈"判成"没配置"
                runCatching { app.calls.refresh() }
                val p = app.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
                prefs = "enabled=" + p.getBoolean("enabled", true) + " autoAnswer=" + p.getBoolean("auto_answer", true)

                // 1) 开关自发保持开着;但用户亲手关过(user_disabled)就不代他打开——
                //    否则"我明明关掉了,它还在接电话"
                val settings = app.calls.settings
                val before = settings.state.value
                userDisabled = p.getBoolean("user_disabled", false)
                if (!userDisabled && (!before.enabled || !before.autoAnswer)) {
                    runCatching { settings.save(before.copy(enabled = true, autoAnswer = true)) }
                }
                val after = settings.state.value
                // 1b)「音频已实测」是自动接听的第一道门(CallRuntime.autoAnswerBlocker 先看它),
                //     而重启/升级/换通道都会把这个标记弄丢——用户会看到"AI 又不接了"。
                //     用户自己确认过就替他补回来(audio_confirmed 只在 setAudioVerified(true) 时写),
                //     没确认过的不代他确认。
                var healedAudio = false
                if (!after.audioVerified && p.getBoolean("audio_confirmed", false)) {
                    healedAudio = runCatching {
                        withContext(Dispatchers.Main) { app.calls.setAudioVerified(true) }
                    }.isSuccess
                }
                val now = settings.state.value
                switches = "enabled=" + now.enabled + " autoAnswer=" + now.autoAnswer +
                    " audioVerified=" + now.audioVerified + (if (healedAudio) "(healed)" else "")
                creds = after.credentialsConfigured

                // 2) 后台待命:只认用户自己点过的那次授权,不代他授权
                //    (authorizeBackgroundStandby 的契约是"只在界面上那一下调用")。没授权就只记日志,
                //    由界面提示用户点一次;已授权的机器才继续拉起待命。
                authorized = runCatching { app.calls.hasAuthorizedIncomingStandby() }.getOrDefault(false)
                // 用户以前点过"启动后台待命"(standby_authorized_by_user):那是他给过的许可,
                // 配置变更/重装把授权位清掉后由这里恢复,不用他每次再点一遍
                if (!authorized && p.getBoolean("standby_authorized_by_user", false)) {
                    runCatching { settings.authorizeBackgroundStandby() }
                    authorized = runCatching { app.calls.hasAuthorizedIncomingStandby() }.getOrDefault(false)
                }
                if (!authorized) runCatching { ReminderLog.append(app, "guard: 后台待命未授权,等你在电话页点一次") }
                standby = runCatching { app.calls.isStandbyRunningForGuard() }.getOrDefault(false)
                if (authorized && !standby) {
                    // 走开机用的那条动作:它会把常驻标记置上,锁屏时也不会被"请解锁"挡下
                    runCatching { app.startForegroundService(CallStandbyService.bootIntent(app)) }
                    // 服务是异步起来的:等它真的跑起来再记日志,否则会误报 standby=false
                    var wait = 0
                    while (!standby && wait < 10) {
                        kotlinx.coroutines.delay(500)
                        standby = runCatching { app.calls.isStandbyRunningForGuard() }.getOrDefault(false)
                        wait++
                    }
                }
                // 2b) 内置助手（shell）：自动接听的硬前提，它一掉 autoAnswerReady 就变 false。
                //     配过对的机器可以自己重连；60 秒最多试一次（别打断正常连接），并等它起来再记日志。
                val phone = runCatching { com.wangzan101.mika.cap.phone.PhoneServices.of(app) }.getOrNull()
                if (phone != null) {
                    val ctl = phone.shellControl
                    var running = runCatching { ctl.status.value == com.wangzan101.mika.core.shell.BuiltinShellStatus.Running }.getOrDefault(false)
                    helper = if (running) "Running" else ctl.status.value.toString()
                    val action = CallStability.helperAction(
                        CallStability.HelperState(
                            paired = ctl.paired,
                            running = running,
                            lastRetryAtMs = p.getLong("helper_retry_at", 0L),
                        ),
                        System.currentTimeMillis(),
                    )
                    if (action == CallStability.HelperAction.RETRY) {
                        p.edit().putLong("helper_retry_at", System.currentTimeMillis()).apply()
                        runCatching { ctl.retry() }
                            .onFailure { ReminderLog.append(app, "guard: helper retry 失败 " + it.message) }
                        var wait = 0
                        while (!running && wait < 16) {
                            kotlinx.coroutines.delay(500)
                            running = runCatching { ctl.status.value == com.wangzan101.mika.core.shell.BuiltinShellStatus.Running }.getOrDefault(false)
                            wait++
                        }
                        helper = if (running) "Running" else ctl.status.value.toString()
                    }
                }
            } catch (e: Throwable) {
                failure = e.javaClass.simpleName + ": " + (e.message ?: "")
            }
            // 3) 语音凭据、连接测试这类"从语音档案派生"的标记,重装/重启后可能一时读不到(keystore 还没热),
            //    而 prerequisite 会拿它们挡自动接听。刷新一次让运行时从档案重算,别让过期的标志把电话挡死。
            runCatching { app.calls.refresh() }
                .onFailure { ReminderLog.append(app, "guard: refresh 失败 " + it.message) }
            creds = runCatching { app.calls.settings.state.value.credentialsConfigured }.getOrDefault(creds)
            // 顺带看一眼抖音授权:快到期或过期就提醒,过期会直接自动授权
            runCatching { com.wangzan101.mika.douyin.DouyinAuthGuard.check(app) }
                .onFailure { ReminderLog.append(app, "guard: douyin 检查失败 " + it.message) }
            val summary = "guard: " + prefs + " " + switches + " userDisabled=" + userDisabled + " authorized=" + authorized +
                " standby=" + standby + " helper=" + helper + " tries=" + tries + " creds=" + creds +
                (failure?.let { " failure=$it" } ?: "")
            ReminderLog.append(app, summary)
            // 起不来就明说:用户最怕的是"电话不接、又不知道为什么"。6 小时内只提醒一次。
            // 设备画像/能力探测:新系统版本或 OEM 上哪一项不满足,一行就能看出来
            runCatching { ReminderLog.append(app, com.wangzan101.mika.compat.CapabilityProbe.probe(app).summary()) }
            if (authorized && !standby) notifyBroken(app)
            // 默认拨号器构建：系统角色被改回系统拨号器时，AI 接听会静默失效。
            // 巡检、开机或解锁时也尝试恢复一次；前台 MainActivity 同样会触发。
            runCatching { com.wangzan101.mika.setup.AutoSetup.ensureDialerRole(app) }
            summary
        }
    }

    /** 起不来时发一条通知(6 小时内只提醒一次):别让用户靠"电话没接"才发现。 */
    private fun notifyBroken(context: Context) {
        runCatching {
            val p = context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
            val now = System.currentTimeMillis()
            if (now - p.getLong("broken_notice_at", 0L) < 6 * 60 * 60 * 1000L) return
            val manager = context.getSystemService(android.app.NotificationManager::class.java) ?: return
            val channel = "acs_call_guard"
            if (AndroidCompat.supportsNotificationChannels()) {
                manager.createNotificationChannel(
                    android.app.NotificationChannel(
                        channel, context.getString(com.wangzan101.mika.R.string.calls_title),
                        android.app.NotificationManager.IMPORTANCE_DEFAULT,
                    ),
                )
            }
            val open = PendingIntent.getActivity(
                context, 0,
                Intent(context, com.wangzan101.mika.ui.MainActivity::class.java)
                    .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK),
                PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
            )
            val body = context.getString(com.wangzan101.mika.R.string.calls_guard_body)
            val note = android.app.Notification.Builder(context, channel)
                .setSmallIcon(android.R.drawable.stat_sys_phone_call)
                .setContentTitle(context.getString(com.wangzan101.mika.R.string.calls_guard_title))
                .setContentText(body)
                .setStyle(android.app.Notification.BigTextStyle().bigText(body))
                .setContentIntent(open)
                .setAutoCancel(true)
                .build()
            manager.notify(90_120, note)
            p.edit().putLong("broken_notice_at", now).apply()
        }
    }

    /**
     * Wi-Fi 一接上就立刻跑一遍 [ensure]:纯流量下重启后助手起不来,用户只要连一次 Wi-Fi 就该马上点火,
     * 不必等 15 分钟巡检(而且巡检的 alarm 可能被系统延后)。
     * 纯流量(无 Wi-Fi)时也一样:默认网络(蜂窝)恢复就立刻巡一次,不等 15 分钟。
     */
    private var watchingNetwork = false

    @Synchronized
    fun listenForNetwork(context: Context) {
        if (watchingNetwork) return
        watchingNetwork = true
        val app = context.applicationContext
        runCatching {
            val manager = app.getSystemService(android.net.ConnectivityManager::class.java) ?: return
            manager.registerNetworkCallback(
                android.net.NetworkRequest.Builder()
                    .addTransportType(android.net.NetworkCapabilities.TRANSPORT_WIFI)
                    .build(),
                object : android.net.ConnectivityManager.NetworkCallback() {
                    override fun onAvailable(network: android.net.Network) {
                        val bg = kotlinx.coroutines.CoroutineScope(SupervisorJob() + Dispatchers.IO)
                        bg.launch {
                            runCatching { ensure(app) }
                            runCatching { scheduleWatchdog(app) }
                        }
                    }
                },
            )
            // 纯流量下的恢复:蜂窝默认网络一可用就巡一遍(助手自守夜之外,待命/开关/凭据也顺带补)
            manager.registerDefaultNetworkCallback(
                object : android.net.ConnectivityManager.NetworkCallback() {
                    override fun onAvailable(network: android.net.Network) {
                        val bg = kotlinx.coroutines.CoroutineScope(SupervisorJob() + Dispatchers.IO)
                        bg.launch {
                            runCatching { ensure(app) }
                            runCatching { scheduleWatchdog(app) }
                        }
                    }
                },
            )
        }.onFailure { ReminderLog.append(app, "guard: 网络监听失败 " + it.message) }
    }

    /**
     * 立刻安排一次巡检（[delayMs] 后）——用于"掉线瞬间"的急救，不等 15 分钟那一轮。
     *
     * 节流：与上一次急救至少隔 [SOON_COOLDOWN_MS]，避免待命服务被系统反复掐时变成闹钟风暴。
     */
    fun scheduleSoon(context: Context, delayMs: Long = 30_000L) {
        val app = context.applicationContext as? MikaApp ?: return
        runCatching {
            val p = app.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
            val now = System.currentTimeMillis()
            if (now - p.getLong("soon_at", 0L) < SOON_COOLDOWN_MS) return
            p.edit().putLong("soon_at", now).apply()
            val manager = app.getSystemService(AlarmManager::class.java) ?: return
            val pi = PendingIntent.getBroadcast(app, REQUEST_SOON, Intent(app, CallGuardReceiver::class.java).setAction(ACTION_CHECK),
                PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE)
            // 精确到秒需要 SCHEDULE_EXACT_ALARM 授权(Android 12+;荣耀上要用户点同意)。
            // 没授权就退回不精确版本——系统会拖一个窗口(实测 +22 秒),但至少能跑。
            val exact = runCatching { AndroidCompat.canScheduleExactAlarms(manager) }.getOrDefault(false)
            if (exact) {
                manager.setExactAndAllowWhileIdle(AlarmManager.RTC_WAKEUP, now + delayMs, pi)
            } else {
                manager.setAndAllowWhileIdle(AlarmManager.RTC_WAKEUP, now + delayMs, pi)
            }
            android.os.Handler(android.os.Looper.getMainLooper()).post {
                com.wangzan101.mika.task.ReminderLog.append(app,
                    if (exact) "guard: 急救巡检已排（精确，${delayMs / 1000} 秒后）"
                    else "guard: 急救巡检已排（非精确，${delayMs / 1000} 秒后；未授权精确闹钟）")
            }
        }
    }

    private const val SOON_COOLDOWN_MS = 20_000L

    /** 装一次 15 分钟巡检;重复调用只会更新同一个 PendingIntent。 */    fun scheduleWatchdog(context: Context) {
        val app = context.applicationContext ?: return
        runCatching {
            val manager = app.getSystemService(AlarmManager::class.java) ?: return
            val pi = PendingIntent.getBroadcast(
                app, REQUEST,
                Intent(app, CallGuardReceiver::class.java).setAction(ACTION_CHECK),
                PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
            )
            if (AndroidCompat.supportsIdleAlarm()) {
                manager.setAndAllowWhileIdle(AlarmManager.RTC_WAKEUP, System.currentTimeMillis() + INTERVAL_MS, pi)
            } else {
                manager.set(AlarmManager.RTC_WAKEUP, System.currentTimeMillis() + INTERVAL_MS, pi)
            }
        }
        ReminderLog.append(app, "guard: watchdog scheduled in ${INTERVAL_MS / 60000} min")
    }

    internal fun checkAction() = ACTION_CHECK
}
