package com.wangzan101.mika.calls

import com.wangzan101.mika.compat.AndroidCompat

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.Context
import android.content.Intent
import android.content.pm.ServiceInfo
import android.net.Uri
import android.os.Build
import android.os.IBinder
import com.wangzan101.mika.MikaApp
import com.wangzan101.mika.R
import com.wangzan101.mika.ui.MainActivity
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import com.wangzan101.mika.cap.phone.PhoneServices
import com.wangzan101.mika.core.shell.BuiltinShellStatus
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.launch

/** Keeps an explicitly enabled phone standby visible. Telecom still owns the actual call. */
private const val HEAL_INTERVAL_MS = 60_000L

class CallStandbyService : Service() {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
    private var runtime: CallRuntime? = null
    private var statusJob: Job? = null
    private var healJob: Job? = null
    private var promoted = false
    internal var stickyAutoAnswer = false
        private set

    internal fun revokeIncomingAuthorization() {
        stickyAutoAnswer = false
    }

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        val calls = (application as? MikaApp)?.calls
        runtime = calls
        val boot = intent?.action == ACTION_BOOT && calls?.hasAuthorizedIncomingStandby() == true
        if (boot) stickyAutoAnswer = true
        val explicit = boot || (intent?.action == ACTION_START &&
            calls?.isStandbyStartRequested(intent.getStringExtra(EXTRA_REQUEST_ID)) == true)
        // Always acknowledge the OS start before rejecting a stale or cancelled request. Android may
        // crash the process if we stop before acknowledging a startForegroundService delivery.
        val notificationAllowed = notificationsAvailable(this, create = true)
        if (!promoted) promoted = runCatching {
            val notification = notification(Notice(getString(R.string.calls_standby_checking), null))
            if (AndroidCompat.needsForegroundServiceType()) {
                startForeground(NOTIFICATION_ID, notification, AndroidCompat.foregroundServiceTypeSpecialUse())
            } else {
                startForeground(NOTIFICATION_ID, notification)
            }
        }.isSuccess
        if (!promoted) {
            if (explicit || intent == null) calls?.onStandbyStartFailed(getString(R.string.calls_standby_start_blocked))
            stopSelf(startId)
            return START_NOT_STICKY
        }
        if (calls == null || (intent != null && !explicit)) {
            if (calls != null && stickyAutoAnswer && calls.hasAuthorizedIncomingStandby()) return START_STICKY
            if (calls?.hasLockedDialForegroundWork() != true || statusJob == null) stopSelf(startId)
            return START_NOT_STICKY
        }
        val incoming = calls.hasAuthorizedIncomingStandby() && (intent == null || calls.isIncomingStandbyStartRequested() || stickyAutoAnswer)
        if (!notificationAllowed || (!incoming && (intent == null || !calls.hasLockedDialForegroundWork()))) {
            calls.onStandbyStartFailed(getString(
                if (notificationAllowed) R.string.calls_standby_not_ready else R.string.calls_standby_notifications_required,
            ))
            stopSelf(startId)
            return START_NOT_STICKY
        }

        stickyAutoAnswer = incoming
        calls.onStandbyStarted(this)
        startHelperSelfHeal()
        if (statusJob == null) statusJob = scope.launch {
            calls.state.map { state ->
                val lockedDial = calls.hasLockedDialForegroundWork()
                val receive = stickyAutoAnswer && calls.hasAuthorizedIncomingStandby()
                if ((!receive && !lockedDial) || !notificationsAvailable(this@CallStandbyService)) return@map null
                Notice(when {
                    state.lockedDialPreparing ->
                        getString(R.string.calls_standby_locked_dial_preparing, state.lockedDialRemainingSeconds ?: 0)
                    state.lockedDialRequestId != null ->
                        getString(R.string.calls_device_locked_dial_remaining, state.lockedDialRemainingSeconds ?: 0)
                    lockedDial -> getString(R.string.calls_device_locked_dial_preparing)
                    state.autoAnswerStage == CallAutoAnswerStage.PAUSED -> getString(R.string.calls_auto_paused)
                    state.backgroundStandbyBlockedReason != null -> getString(R.string.calls_standby_unavailable)
                    state.aiActive -> getString(R.string.calls_standby_ai_active)
                    else -> getString(R.string.calls_standby_running)
                }, state.lockedDialRequestId)
            }.distinctUntilChanged().collect { notice ->
                if (notice == null) stopSelf()
                else if (runCatching {
                    checkNotNull(getSystemService(NotificationManager::class.java)).notify(NOTIFICATION_ID, notification(notice))
                }.isFailure) stopSelf()
            }
        }
        // A null Intent is only accepted when Android restarts this already opted-in service.
        // Our other recovery path runs only with the unlocked app visible and an existing grant.
        return if (incoming) START_STICKY else START_NOT_STICKY
    }

    /**
     * 助手自愈:待命服务活着的时候,每分钟看一眼内置助手还在不在。
     * 只要这台手机已经用「无线调试」配过对,就算开机恢复没赶上(开机广播被系统压掉、
     * Wi-Fi 还没连上),这里也会自己把助手拉起来,不用用户插线、也不用点按钮。
     */
    /** 上次尝试重连内置助手的时间（毫秒），配合 CallStability 的冷却判定。 */
    private var lastHelperRetryAt = 0L

    private fun startHelperSelfHeal() {
        if (healJob != null) return
        val phone = runCatching { PhoneServices.of(applicationContext) }.getOrNull() ?: return
        healJob = scope.launch {
            while (true) {
                delay(HEAL_INTERVAL_MS)
                val control = runCatching { phone.shellControl }.getOrNull() ?: continue
                val running = control.status.value == BuiltinShellStatus.Running
                val action = CallStability.helperAction(
                    CallStability.HelperState(
                        paired = control.paired,
                        running = running,
                        lastRetryAtMs = lastHelperRetryAt,
                    ),
                    System.currentTimeMillis(),
                )
                if (action != CallStability.HelperAction.RETRY) continue
                lastHelperRetryAt = System.currentTimeMillis()
                CallDebugLog.note(applicationContext, "heal", "helper retry status=${control.status.value}")
                runCatching { control.retry() }
                    .onFailure { CallDebugLog.note(applicationContext, "heal", "helper retry failed ${it.message}") }
            }
        }
    }

    override fun onDestroy() {
        // 待命服务一没就立刻补（不等 30 秒/15 分钟）。
        // 但**不能和用户对着干**：用户亲手关掉（user_disabled）或把自动接听关掉时，绝不重启。
        runCatching { healStandbyAfterDeath("onDestroy") }
        healJob?.cancel()
        scope.cancel()
        runtime?.onStandbyStopped(this)
        runtime = null
        stopForeground(STOP_FOREGROUND_REMOVE)
        super.onDestroy()
    }

    override fun onTaskRemoved(rootIntent: Intent?) {
        // 用户上滑清后台：系统也会走 onDestroy，但某些 ROM 只给这条 → 同样立刻补
        runCatching { healStandbyAfterDeath("onTaskRemoved") }
        super.onTaskRemoved(rootIntent)
    }

    /**
     * 待命服务消失后的立刻自愈。
     *
     * 规则（都在真机上踩过）：
     * - 用户关掉的（user_disabled）或自动接听关掉的 → 不重启，否则"我明明关了它还在跑"
     * - 没授权后台待命 → 不重启（重启也会被系统挡，白费）
     * - 10 秒内已经重启过一次 → 不重启，改用 30 秒急救巡检（防止服务反复死 → 重启风暴）
     */
    private fun healStandbyAfterDeath(reason: String) {
        val app = applicationContext as? com.wangzan101.mika.MikaApp ?: return
        val calls = app.calls
        val prefs = app.getSharedPreferences(CallGuard.PREFS, android.content.Context.MODE_PRIVATE)
        val cfg = calls.settings.state.value
        val now = System.currentTimeMillis()
        val action = CallStability.standbyAction(
            authorized = calls.hasAuthorizedIncomingStandby(),
            userDisabled = prefs.getBoolean("user_disabled", false),
            enabled = cfg.enabled,
            autoAnswer = cfg.autoAnswer,
            sinceLastRestartMs = now - prefs.getLong("standby_restart_at", 0L),
        )
        when (action) {
            CallStability.StandbyAction.NONE -> return
            CallStability.StandbyAction.THROTTLE -> {
                CallDebugLog.note(app, "heal", "standby $reason → throttle, schedule soon")
                CallGuard.scheduleSoon(app, delayMs = 30_000L)
            }
            CallStability.StandbyAction.RESTART -> {
                prefs.edit().putLong("standby_restart_at", now).apply()
                CallDebugLog.note(app, "heal", "standby $reason → immediate restart")
                runCatching { app.startForegroundService(bootIntent(app)) }
                    .onFailure { CallDebugLog.note(app, "heal", "standby restart failed ${it.message}") }
            }
        }
    }

    private data class Notice(val summary: String, val requestId: String?)

    private fun notification(notice: Notice): Notification {
        val open = PendingIntent.getActivity(this, NOTIFICATION_ID, Intent(this, MainActivity::class.java)
            .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            .putExtra(MainActivity.EXTRA_OPEN_CALLS, true), PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT)
        return Notification.Builder(this, CHANNEL)
            .setSmallIcon(android.R.drawable.sym_action_call)
            .setContentTitle(getString(R.string.app_name))
            .setContentText(notice.summary)
            .setContentIntent(open)
            .setCategory(Notification.CATEGORY_SERVICE)
            .setVisibility(if (notice.requestId == null) Notification.VISIBILITY_PRIVATE else Notification.VISIBILITY_PUBLIC)
            .setOnlyAlertOnce(true)
            .setOngoing(true)
            .apply {
                if (AndroidCompat.supportsForegroundServiceBehavior()) setForegroundServiceBehavior(Notification.FOREGROUND_SERVICE_IMMEDIATE)
                notice.requestId?.let { id ->
                    val cancel = PendingIntent.getBroadcast(this@CallStandbyService, 0,
                        Intent(this@CallStandbyService, CallNotificationAction::class.java)
                            .setAction(CallNotifications.ACTION_CANCEL_LOCKED_DIAL)
                            .setData(Uri.fromParts(CallNotifications.LOCKED_DIAL_SCHEME, id, null)), PendingIntent.FLAG_IMMUTABLE)
                    addAction(Notification.Action.Builder(null, getString(R.string.calls_device_locked_dial_cancel), cancel).build())
                }
            }
            .build()
    }

    companion object {
        const val CHANNEL = "mika_call_standby"
        private const val ACTION_START = "com.wangzan101.mika.calls.START_STANDBY"
        private const val ACTION_BOOT = "com.wangzan101.mika.calls.BOOT_STANDBY"
        private const val EXTRA_REQUEST_ID = "standby_start_id"
        private const val NOTIFICATION_ID = 90_118

        /** 开机自启：用户已授权后台待命且自动接听开着时，用这条动作恢复常驻。 */
        internal fun bootIntent(context: Context): Intent =
            Intent(context, CallStandbyService::class.java).setAction(ACTION_BOOT)

        internal fun startIntent(context: Context, requestId: String? = null): Intent =
            Intent(context, CallStandbyService::class.java).setAction(ACTION_START).putExtra(EXTRA_REQUEST_ID, requestId)

        internal fun notificationsAvailable(context: Context, create: Boolean = false): Boolean = runCatching {
            val manager = context.getSystemService(NotificationManager::class.java) ?: return false
            if (create) manager.createNotificationChannel(NotificationChannel(CHANNEL, context.getString(R.string.calls_background_service), NotificationManager.IMPORTANCE_LOW).apply {
                setSound(null, null)
                enableVibration(false)
                setShowBadge(false)
                lockscreenVisibility = Notification.VISIBILITY_PRIVATE
            })
            manager.areNotificationsEnabled() &&
                manager.getNotificationChannel(CHANNEL)?.let { it.importance != NotificationManager.IMPORTANCE_NONE } == true
        }.getOrDefault(false)
    }
}

internal object CallStandbyPolicy {
    /**
     * 常驻待命算不算"用户真的开了"。
     *
     * 必须和 [com.wangzan101.mika.calls.CallRuntime] 里挡自动接听的那几道门同口径
     * (autoAnswerBlocker:音频已实测 → 有可接的号码来源 → 其余前置),
     * 否则会出现"待机显示在跑、来电却每一通都被挡"的空转,用户只会以为功能坏了。
     */
    fun optedIn(config: CallConfig, userUnlocked: Boolean): Boolean =
        userUnlocked && CallReadiness.configReady(config)

    fun interactiveForeground(visible: Boolean, interactive: Boolean, keyguardShowing: Boolean): Boolean =
        visible && interactive && !keyguardShowing

    fun allowsAutomaticAnswer(userUnlocked: Boolean, interactiveForeground: Boolean, serviceRunning: Boolean, notificationsAllowed: Boolean): Boolean =
        userUnlocked && (interactiveForeground || serviceRunning && notificationsAllowed)

    fun activeWakeBudgetMs(maxCallSeconds: Int): Long = maxCallSeconds.coerceIn(15, CallPolicy.MAX_SECONDS) * 1_000L + 10_000L
}

/** A failed automatic restore must not spin; user retry is always available. */
internal class CallStandbyResumeGate {
    private var attemptedWhileVisible = false

    fun take(visible: Boolean, eligible: Boolean): Boolean {
        if (!visible) attemptedWhileVisible = false
        if (!visible || !eligible || attemptedWhileVisible) return false
        attemptedWhileVisible = true
        return true
    }
}
