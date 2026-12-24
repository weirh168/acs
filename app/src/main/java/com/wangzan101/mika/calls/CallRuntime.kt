package com.wangzan101.mika.calls

import com.wangzan101.mika.compat.AndroidCompat

import com.wangzan101.mika.i18n.tr

import android.annotation.SuppressLint
import android.app.KeyguardManager
import android.media.AudioManager
import android.net.Uri
import android.os.Binder
import android.os.Build
import android.os.Bundle
import android.os.ParcelFileDescriptor
import android.os.PowerManager
import android.os.SystemClock
import android.os.UserManager
import android.telecom.Call
import android.telecom.PhoneAccount
import android.telecom.PhoneAccountHandle
import android.telecom.TelecomManager
import android.telecom.VideoProfile
import android.telephony.SubscriptionManager
import android.telephony.TelephonyManager
import android.util.Log
import com.wangzan101.mika.BuildConfig
import com.wangzan101.mika.MikaApp
import com.wangzan101.mika.R
import com.wangzan101.mika.calls.instructions.CallInstructionStore
import com.wangzan101.mika.shell.IMikaShell
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import com.wangzan101.mika.core.model.ModelRole
import java.util.UUID

data class CallActionResult(val ok: Boolean, val message: String)

data class CallRuntimeState(
    val prepared: Boolean = false,
    val phase: CallPhase = CallPhase.IDLE,
    val direction: CallDirection? = null,
    val callId: String? = null,
    val number: String? = null,
    val aiActive: Boolean = false,
    val detail: String? = null,
    val pendingAutoAnswer: Boolean = false,
    val autoAnswerStage: CallAutoAnswerStage = CallAutoAnswerStage.OFF,
    val autoAnswerRemainingSeconds: Int? = null,
    val autoAnswerPauseRemainingSeconds: Long? = null,
    val autoAnswerBlockedReason: String? = null,
    val liveTranscript: List<CallTranscriptLine> = emptyList(),
    val historyWriteFailed: Boolean = false,
    val simOptions: List<CallSim> = emptyList(),
    val shellConnected: Boolean = false,
    val notificationsAvailable: Boolean = false,
    val audioReady: Boolean = false,
    val serviceReady: Boolean = false,
    val deviceReady: Boolean = false,
    val manualReady: Boolean = false,
    val dialReady: Boolean = false,
    val autoAnswerReady: Boolean = false,
    val audioDetail: String? = null,
    val canAnswer: Boolean = false,
    val canHangUp: Boolean = false,
    val canTakeOver: Boolean = false,
    val backgroundStandbyRunning: Boolean = false,
    val backgroundStandbyStarting: Boolean = false,
    val backgroundStandbyBlockedReason: String? = null,
    val lockedDialRequestId: String? = null,
    val lockedDialRemainingSeconds: Int? = null,
    val lockedDialPreparing: Boolean = false,
    val lockedDialDetail: String? = null,
) {
    override fun toString(): String =
        "CallRuntimeState(prepared=$prepared, phase=$phase, direction=$direction, aiActive=$aiActive, pendingAutoAnswer=$pendingAutoAnswer)"
}

/** Owns one AI attempt at a time; the default dialer continues to own all carrier calls. */
@SuppressLint("MissingPermission") // audited: telecom/telephony calls are gated by CallTelecomAccess and call permission checks.
@Suppress("DEPRECATION")
class CallRuntime(private val app: MikaApp) {
    val settings = CallSettings.create(app)
    val voiceProfiles = CallVoiceProfileStore.create(app)
    val instructions = CallInstructionStore.create(app)
    private val access = CallTelecomAccess(app)
    private val realtimeProvider: CallRealtimeProvider = VolcRealtimeProvider()
    private val telecom get() = app.getSystemService(TelecomManager::class.java)
    private val telephony get() = app.getSystemService(TelephonyManager::class.java)
    private val notifications = CallNotifications(app)
    private val records = CallHistory(app)
    val history = records.state
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
    private val accessLock = Mutex()
    private val mutable = MutableStateFlow(CallRuntimeState())
    val state = mutable.asStateFlow()
    private val changes = MutableStateFlow(0L)
    private val tracked = linkedMapOf<Call, Tracked>()
    private var sims: List<CarrierSim> = emptyList()
    private var shell: IMikaShell? = null
    private var armed = false
    /** 每次进程启动只自愈一次，避免和用户的显式操作抢。 */
    private var rearmAttempted = false
    private var configuring = false
    private var detail: String? = null
    private var work: Work? = null
    private var audioReady = false
    private var audioDetail: String? = null
    private var probeEpoch = 0
    private var unobservedManagedCall = false
    private var autoPauseWriting = false
    private var standbyService: CallStandbyService? = null
    private var standbyStarting = false
    private var standbyStartError: String? = null
    private var standbyIncomingRequested = false
    private var standbyStartId: String? = null
    private var standbyStartTimeout: Job? = null
    private val standbyRunning = MutableStateFlow(false)
    private val lockedDialGate = LockedDialGate(SystemClock::elapsedRealtime)
    private var lockedDial: PendingLockedDial? = null
    private var lockedDialDetail: String? = null
    private var liveTranscriptCallId: String? = null
    private val liveTranscript = mutableListOf<CallTranscriptLine>()


    init {
        scope.launch { loadVoiceProfiles() }
        scope.launch {
            var previousRevision = -1L
            voiceProfiles.revision.collect { current ->
                if (previousRevision >= 0 && current > previousRevision) {
                    lockedDial?.let { finishLockedDial(it, tr(R.string.calls_more_rt_voice_profile_changed_locked)) }
                    cancelWork(tr(R.string.calls_more_rt_voice_profile_changed_system))
                }
                previousRevision = current
            }
        }
        scope.launch {
            app.phone.hub.shell.collect { current ->
                if (shell != null && shell !== current) {
                    lockedDial?.let { finishLockedDial(it, tr(R.string.calls_more_rt_helper_gone_locked)) }
                    cancelWork(tr(R.string.calls_more_rt_helper_gone_system))
                }
                shell = current
                audioReady = false
                audioDetail = null
                if (current != null) rearmAttempted = false
                publish()
                if (settings.state.value.enabled && current != null) probeAudio()
                rearmIfNeeded()
                maybeStartAutoAnswer()
                // 助手一掉：别等 15 分钟那一轮，马上排一次急救巡检（guard 负责把助手拉回来）
                if (current == null) {
                    CallDebugLog.note(app, "heal", "shell lost → immediate retry + schedule quick guard")
                    // 兜底：30 秒后的急救巡检（万一立刻这次也没成功）
                    runCatching { CallGuard.scheduleSoon(app, delayMs = 30_000L) }
                    // 立刻救：先给助手自己的守护 2 秒窗口，还在掉就直接 retry；
                    // 冷却 60 秒（和 guard 共用 helper_retry_at），避免和守护互相打断。
                    scope.launch {
                        delay(2_000)
                        if (app.phone.hub.shell.value != null) return@launch
                        val ctl = runCatching { app.phone.shellControl }.getOrNull() ?: return@launch
                        val prefs = app.getSharedPreferences(CallGuard.PREFS, android.content.Context.MODE_PRIVATE)
                        val now = System.currentTimeMillis()
                        val action = CallStability.helperAction(
                            CallStability.HelperState(
                                paired = ctl.paired,
                                running = ctl.status.value == com.wangzan101.mika.core.shell.BuiltinShellStatus.Running,
                                lastRetryAtMs = prefs.getLong("helper_retry_at", 0L),
                            ),
                            now,
                        )
                        if (action != CallStability.HelperAction.RETRY) {
                            CallDebugLog.note(app, "heal", "immediate helper retry skipped (paired=${ctl.paired} status=${ctl.status.value})")
                            return@launch
                        }
                        prefs.edit().putLong("helper_retry_at", now).apply()
                        CallDebugLog.note(app, "heal", "immediate helper retry")
                        runCatching { ctl.retry() }
                            .onFailure { CallDebugLog.note(app, "heal", "immediate helper retry failed ${it.message}") }
                    }
                }
            }
        }
        scope.launch {
            var previousMode: CallAudioMode? = null
            var previousEnabled = false
            settings.state.collect { config ->
                lockedDial?.takeIf { !config.enabled || !config.credentialsConfigured || config.audioMode != it.config.audioMode ||
                    config.activeVoiceProfileId != it.config.activeVoiceProfileId }
                    ?.let { finishLockedDial(it, tr(R.string.calls_more_rt_settings_changed_locked)) }
                if (!hasAuthorizedIncomingStandby()) standbyService?.revokeIncomingAuthorization()
                stopBackgroundStandbyIfUnneeded()
                val active = work
                if (active != null && (!config.enabled || !config.credentialsConfigured ||
                        config.audioMode != active.config.audioMode || config.activeVoiceProfileId != active.config.activeVoiceProfileId ||
                        (active.automatic && !active.answerSent &&
                            !CallPolicy.callerAllowed(config, active.track?.number, facts = active.track?.facts)))) {
                    cancelWork(tr(R.string.calls_more_rt_ai_settings_changed_system))
                }
                if (config.audioMode != previousMode || config.enabled != previousEnabled) {
                    audioReady = false
                    audioDetail = null
                    previousMode = config.audioMode
                    previousEnabled = config.enabled
                    publish()
                    if (config.enabled && shell != null) probeAudio()
                }
                publish()
                maybeStartAutoAnswer()
            }
        }
        scope.launch {
            var previous = settings.credentialsRevision.value
            settings.credentialsRevision.collect { current ->
                if (previous != current) {
                    lockedDial?.let { finishLockedDial(it, tr(R.string.calls_more_rt_credentials_changed_locked)) }
                    cancelWork(tr(R.string.calls_more_rt_credentials_changed_system))
                }
                previous = current
            }
        }
        scope.launch {
            records.load()
            if (!records.writeFailed.value) {
                records.state.value.filter { it.summaryStatus == SummaryStatus.PENDING }
                    .forEach { summarizeCall(it.id, it.transcript) }
            }
        }
        scope.launch { records.writeFailed.collect { publish() } }
        scope.launch(Dispatchers.IO) { instructions.load() }
        scope.launch {
            // While the UI is hidden, only one expiry wake-up is needed for the standby notification.
            val pause = settings.state.map { config ->
                config.autoAnswerPausedUntilMs.takeIf { config.enabled && config.autoAnswer }
            }.distinctUntilChanged()
            combine(pause, app.foreground.visible, standbyRunning) { until, visible, running -> Triple(until, visible, running) }
                .collectLatest { (until, visible, running) ->
                    cancelPendingIfStandbyLost()
                    publish()
                    if (until == null) return@collectLatest
                    if (!visible) {
                        if (running) {
                            delay((until - System.currentTimeMillis()).coerceAtLeast(0L))
                            publish()
                        }
                        return@collectLatest
                    }
                    while (true) {
                        val remaining = until - System.currentTimeMillis()
                        if (remaining <= 0L) {
                            publish()
                            break
                        }
                        mutable.value = mutable.value.copy(autoAnswerPauseRemainingSeconds = 1L + (remaining - 1L) / 1000L)
                        delay((remaining - 1L) % 1000L + 1L)
                    }
                }
        }
        scope.launch {
            accessLock.withLock { armed = withContext(Dispatchers.IO) { access.ready() } }
            rearmIfNeeded()
            readSims()
            publish()
            maybeStartAutoAnswer()
        }
        scope.launch {
            val resume = CallStandbyResumeGate()
            // The app can reopen before the on-device audio helper finishes reconnecting.
            // Reevaluate when readiness changes; Android only permits this start while visible.
            combine(app.foreground.visible, state) { visible, _ -> visible }.collect { visible ->
                val eligible = visible && !standbyStarting && standbyService?.stickyAutoAnswer != true &&
                    work == null && lockedDial == null && !unobservedManagedCall && liveCalls().isEmpty() &&
                    hasAuthorizedIncomingStandby() && interactiveForeground() &&
                    autoAnswerBlocker(settings.state.value) == null &&
                    CallStandbyService.notificationsAvailable(app, create = true)
                if (resume.take(visible, eligible)) requestCallForegroundService(incoming = true)
            }
        }
    }

    /** Initial authorization comes only from this explicit action in the unlocked phone UI. */
    suspend fun startBackgroundStandby(): CallActionResult = onMain {
        val config = settings.state.value
        if (!interactiveForeground() || !userUnlocked()) return@onMain fail(tr(R.string.calls_more_rt_standby_unlock_first))
        if (!CallStandbyPolicy.optedIn(config, userUnlocked())) return@onMain fail(tr(R.string.calls_more_rt_standby_need_auto_answer))
        autoAnswerBlocker(config)?.let { return@onMain fail(it) }
        if (!CallStandbyService.notificationsAvailable(app, create = true)) return@onMain fail(tr(R.string.calls_standby_notifications_required))
        if (isIncomingStandbyRunning()) return@onMain ok(tr(R.string.calls_more_rt_standby_started))
        if (standbyStarting) return@onMain fail(tr(R.string.calls_more_rt_standby_starting_android))
        if (!settings.authorizeBackgroundStandby()) return@onMain fail(tr(R.string.calls_more_rt_standby_authorize_failed))
        if (!requestCallForegroundService(incoming = true)) return@onMain fail(standbyStartError ?: tr(R.string.calls_more_rt_standby_not_started))
        state.first { !it.backgroundStandbyStarting }
        if (isIncomingStandbyRunning()) ok(tr(R.string.calls_more_rt_standby_started)) else fail(standbyStartError ?: tr(R.string.calls_more_rt_standby_not_started))
    }

    private fun requestCallForegroundService(incoming: Boolean): Boolean {
        if (standbyStarting) return !incoming || standbyIncomingRequested
        standbyIncomingRequested = incoming
        standbyStarting = true
        standbyStartError = null
        val startId = UUID.randomUUID().toString()
        standbyStartId = startId
        publish()
        if (runCatching {
            val intent = CallStandbyService.startIntent(app, startId)
            if (standbyService != null) app.startService(intent) else app.startForegroundService(intent)
        }.getOrNull() == null) {
            onStandbyStartFailed(tr(R.string.calls_standby_start_blocked))
            return false
        }
        // This deadline belongs to the runtime, even if the initiating screen is dismissed.
        standbyStartTimeout = scope.launch {
            delay(STANDBY_START_MS)
            if (standbyStarting) {
                standbyStartTimeout = null
                onStandbyStartFailed(tr(R.string.calls_more_rt_standby_unconfirmed))
            }
        }
        return true
    }

    private fun isStandbyOptedIn(): Boolean = CallStandbyPolicy.optedIn(settings.state.value, userUnlocked())

    internal fun hasAuthorizedIncomingStandby(): Boolean = isStandbyOptedIn() && settings.state.value.backgroundStandbyAuthorized

    /** 常开保护用:后台待命此刻是否常驻着(只读,不起服务)。 */
    internal fun isStandbyRunningForGuard(): Boolean = isIncomingStandbyRunning()

    private fun isIncomingStandbyRunning(): Boolean = standbyService?.stickyAutoAnswer == true && hasAuthorizedIncomingStandby()

    internal fun hasLockedDialForegroundWork(): Boolean = userUnlocked() && settings.state.value.enabled &&
        (lockedDial != null || work?.lockedDialTicket != null)

    internal fun isStandbyStartRequested(requestId: String?): Boolean = standbyStarting && requestId != null && requestId == standbyStartId

    internal fun isIncomingStandbyStartRequested(): Boolean = standbyIncomingRequested

    internal fun onStandbyStarted(service: CallStandbyService) {
        standbyStartTimeout?.cancel()
        standbyStartTimeout = null
        standbyService = service
        standbyStarting = false
        standbyIncomingRequested = false
        standbyStartId = null
        standbyStartError = null
        standbyRunning.value = true
        publish()
    }

    internal fun onStandbyStartFailed(reason: String) {
        standbyStartTimeout?.cancel()
        standbyStartTimeout = null
        standbyStarting = false
        standbyIncomingRequested = false
        standbyStartId = null
        standbyStartError = reason
        lockedDial?.let { finishLockedDial(it, tr(R.string.calls_more_rt_service_not_started_locked)) }
        publish()
    }

    internal fun onStandbyStopped(service: CallStandbyService) {
        if (standbyService !== service) return
        standbyService = null
        standbyRunning.value = false
        lockedDial?.let { finishLockedDial(it, tr(R.string.calls_more_rt_service_stopped_locked)) }
        if (work?.let { (it.lockedDialTicket != null && it.placed) || (it.automatic && it.answerSent) } == true && !interactiveForeground()) {
            cancelWork(tr(R.string.calls_more_rt_service_stopped_system))
        }
        cancelPendingIfStandbyLost()
        publish()
    }

    // ---------- 伴侣（InCallService）绑定断了：立刻重新绑定 ----------

    /** 上次尝试重新绑定伴侣的时间（毫秒）：20 秒内只补一次，避免系统反复解绑时打成死循环。 */
    private var companionRebindAt = 0L

    /** 系统把 InCallService 绑上（服务创建）时记一行。 */
    internal fun onCompanionBound() {
        CallDebugLog.note(app, "heal", "companion bound (service created)")
    }

    /**
     * 伴侣绑定断了（[MikaInCallService.onUnbind] / onDestroy）。
     *
     * 系统通常要等到下一次来电才重新绑，这段空窗里自动接听是瘫痪的。
     * 这里立刻补一次：armed 置回 false（界面当场能看出"现在接不了"），
     * 然后走 [rearmIfNeeded] 重发 companion 注册；同时排 30 秒急救巡检兜底。
     */
    internal fun onCompanionBindingLost(reason: String) {
        CallDebugLog.note(app, "heal", "companion binding lost ($reason)")
        armed = false
        publish()
        val prefs = app.getSharedPreferences(CallGuard.PREFS, android.content.Context.MODE_PRIVATE)
        if (prefs.getBoolean("user_disabled", false)) {
            CallDebugLog.note(app, "heal", "companion rebind skipped: user disabled")
            return
        }
        if (!settings.state.value.enabled) {
            CallDebugLog.note(app, "heal", "companion rebind skipped: ai off")
            return
        }
        val now = System.currentTimeMillis()
        if (now - companionRebindAt < 20_000L) {
            CallDebugLog.note(app, "heal", "companion rebind throttled")
            runCatching { CallGuard.scheduleSoon(app, delayMs = 30_000L) }
            return
        }
        companionRebindAt = now
        CallDebugLog.note(app, "heal", "companion rebind -> prepare")
        runCatching { CallGuard.scheduleSoon(app, delayMs = 30_000L) }
        scope.launch {
            if (shell == null) {
                CallDebugLog.note(app, "heal", "companion rebind waits for helper")
                return@launch
            }
            rearmAttempted = false
            rearmIfNeeded()
        }
    }

    private fun stopBackgroundStandby() {
        val running = standbyService != null
        standbyStartTimeout?.cancel()
        standbyStartTimeout = null
        standbyStarting = false
        standbyIncomingRequested = false
        standbyStartId = null
        standbyService = null
        standbyRunning.value = false
        // Android can crash the process if a startForegroundService request is stopped before
        // it is acknowledged with startForeground. An in-flight request acknowledges then stops itself.
        if (running) runCatching { app.stopService(CallStandbyService.startIntent(app)) }
        cancelPendingIfStandbyLost()
    }

    private fun stopBackgroundStandbyIfUnneeded() {
        if (!hasLockedDialForegroundWork() && (standbyService != null || standbyStarting) &&
            !(hasAuthorizedIncomingStandby() && (standbyService?.stickyAutoAnswer == true || standbyIncomingRequested))) {
            stopBackgroundStandby()
        }
    }

    private fun cancelPendingIfStandbyLost() {
        if (!canAutomaticallyAnswerHere() && work?.let { it.automatic && !it.answerSent && it.stopReason.value == null } == true) {
            cancelWork(tr(R.string.calls_more_rt_standby_unavailable))
        }
    }

    private fun userUnlocked(): Boolean =
        runCatching { app.getSystemService(UserManager::class.java)?.isUserUnlocked == true }.getOrDefault(false)

    private fun interactiveForeground(): Boolean = runCatching {
        CallStandbyPolicy.interactiveForeground(
            visible = app.foreground.visible.value,
            interactive = app.getSystemService(PowerManager::class.java)?.isInteractive == true,
            keyguardShowing = app.getSystemService(KeyguardManager::class.java)?.isKeyguardLocked != false,
        )
    }.getOrDefault(false)

    private fun keyguardLocked(): Boolean =
        runCatching { app.getSystemService(KeyguardManager::class.java)?.isDeviceLocked == true }.getOrDefault(false)

    private fun canAutomaticallyAnswerHere(): Boolean = CallStandbyPolicy.allowsAutomaticAnswer(
        userUnlocked = userUnlocked(), interactiveForeground = interactiveForeground(), serviceRunning = isIncomingStandbyRunning(),
        notificationsAllowed = standbyService != null && CallStandbyService.notificationsAvailable(app),
    )

    suspend fun pauseAutoAnswer(minutes: Int): CallActionResult = onMain {
        if (minutes !in 1..CallPolicy.MAX_AUTO_ANSWER_PAUSE_MINUTES) {
            return@onMain fail(tr(R.string.calls_more_rt_pause_range))
        }
        if (!settings.state.value.enabled || !settings.state.value.autoAnswer) {
            return@onMain fail(tr(R.string.calls_more_rt_auto_answer_not_on))
        }
        saveAutoPause(System.currentTimeMillis() + minutes * 60_000L)
    }

    suspend fun resumeAutoAnswer(): CallActionResult = onMain { saveAutoPause(null) }

    private suspend fun saveAutoPause(until: Long?): CallActionResult {
        if (autoPauseWriting) return fail(tr(R.string.calls_more_rt_auto_answer_saving))
        autoPauseWriting = true
        if (until != null) {
            // Existing calls handled by AI stay connected; a pending auto-answer is left alone.
            if (work?.let { it.automatic && !it.answerSent } == true) {
                cancelWork(tr(R.string.calls_more_rt_auto_answer_paused_call))
            }
            liveCalls().filter { it.phase == CallPhase.RINGING }.forEach { it.autoTried = true }
        }
        val saved = try {
            withContext(NonCancellable + Dispatchers.IO) {
                runCatching {
                    synchronized(settings) {
                        settings.save(settings.state.value.copy(autoAnswerPausedUntilMs = until))
                    }
                }.isSuccess
            }
        } finally {
            autoPauseWriting = false
            publish()
        }
        return if (!saved) fail(tr(R.string.calls_more_rt_pause_save_failed))
        else ok(if (until == null) tr(R.string.calls_more_rt_pause_resumed) else tr(R.string.calls_more_rt_pause_set))
    }

    suspend fun setHistoryHandled(id: String, handled: Boolean): CallActionResult = onMain {
        historyResult(records.setHandled(id, handled), if (handled) tr(R.string.calls_more_rt_record_marked_done) else tr(R.string.calls_more_rt_record_marked_pending))
    }

    suspend fun deleteHistory(id: String): CallActionResult = onMain {
        historyResult(records.delete(id), tr(R.string.calls_more_rt_record_deleted))
    }

    suspend fun clearHistory(): CallActionResult = onMain {
        historyResult(records.clear(), tr(R.string.calls_more_rt_records_cleared))
    }

    private fun historyResult(result: CallHistory.Result, message: String): CallActionResult = when (result) {
        CallHistory.Result.SAVED -> ok(message)
        CallHistory.Result.NOT_FOUND -> fail(tr(R.string.calls_more_rt_record_missing))
        CallHistory.Result.WRITE_FAILED -> fail(tr(R.string.calls_more_rt_record_save_failed))
    }

    fun activeVoiceProfile(): CallVoiceProfile {
        val config = settings.state.value
        return voiceProfiles.get(config.activeVoiceProfileId) ?: CallVoiceProfile(
            id = config.activeVoiceProfileId,
            name = tr(R.string.calls_voice_default_name),
            speaker = config.speaker,
            credentialsConfigured = config.credentialsConfigured,
            connectionTested = config.credentialsConfigured,
        )
    }

    private suspend fun loadVoiceProfiles() {
        val migrated = withContext(Dispatchers.IO) {
            try {
                voiceProfiles.migrateLegacy(settings.state.value, settings::readLegacyCredentials)
            } catch (e: CancellationException) {
                throw e
            } catch (_: Exception) {
                false
            }
        }
        if (!migrated) return
        val config = settings.state.value
        val profile = voiceProfiles.get(config.activeVoiceProfileId)
        val next = config.copy(
            credentialsConfigured = profile?.credentialsConfigured == true,
            audioVerified = profile != null && voiceProfiles.isAudioVerified(profile.id, config.audioMode),
        )
        if (next != config) runCatching { settings.save(next) }
    }

    suspend fun selectVoiceProfile(id: String): CallActionResult = onMain {
        if (work != null || lockedDial != null) return@onMain fail(tr(R.string.calls_more_rt_end_call_first))
        val profile = voiceProfiles.get(id) ?: return@onMain fail(tr(R.string.calls_more_profiles_not_found))
        settings.save(settings.state.value.copy(
            activeVoiceProfileId = profile.id,
            speaker = profile.speaker,
            credentialsConfigured = profile.credentialsConfigured,
            audioVerified = voiceProfiles.isAudioVerified(profile.id, settings.state.value.audioMode),
            autoAnswer = false,
        ))
        publish()
        ok(tr(R.string.calls_more_rt_profile_selected, profile.name))
    }

    suspend fun saveVoiceProfile(profile: CallVoiceProfile, credentials: VolcRealtimeCredentials? = null): CallActionResult = onMain {
        if (work != null || lockedDial != null) return@onMain fail(tr(R.string.calls_more_rt_end_call_first))
        val previous = voiceProfiles.get(profile.id)
        val saved = withContext(Dispatchers.IO) { voiceProfiles.save(profile, credentials) }
        if (settings.state.value.activeVoiceProfileId == saved.id) {
            val serviceChanged = credentials != null || previous != null &&
                (previous.protocol != saved.protocol || previous.endpoint != saved.endpoint || previous.model != saved.model)
            settings.save(settings.state.value.copy(
                speaker = saved.speaker,
                credentialsConfigured = saved.credentialsConfigured,
                audioVerified = voiceProfiles.isAudioVerified(saved.id, settings.state.value.audioMode),
                autoAnswer = if (serviceChanged) false else settings.state.value.autoAnswer,
            ))
        }
        publish()
        ok(tr(R.string.calls_more_rt_profile_saved))
    }

    suspend fun deleteVoiceProfile(id: String): CallActionResult = onMain {
        if (work != null || lockedDial != null) return@onMain fail(tr(R.string.calls_more_rt_end_call_first))
        withContext(Dispatchers.IO) { voiceProfiles.delete(id, settings.state.value.activeVoiceProfileId) }
        publish()
        ok(tr(R.string.calls_more_rt_profile_deleted))
    }

    suspend fun testVoiceProfile(id: String): CallActionResult = onMain {
        if (work != null || lockedDial != null) return@onMain fail(tr(R.string.calls_more_rt_end_call_first))
        val profile = voiceProfiles.get(id) ?: return@onMain fail(tr(R.string.calls_more_profiles_not_found))
        val credentials = voiceProfiles.credentials(id) ?: return@onMain fail(tr(R.string.calls_more_readiness_no_credentials))
        voiceProfiles.markConnectionTested(id, false)
        publish()
        try {
            val session = realtimeProvider.connect(profile, credentials, tr(R.string.calls_more_rt_test_connect_prompt))
            session.close()
            voiceProfiles.markConnectionTested(id, true)
            if (settings.state.value.activeVoiceProfileId == id) publish()
            ok(tr(R.string.calls_more_rt_test_ok))
        } catch (error: Exception) {
            if (error is CancellationException) throw error
            val reason = when ((error as? VolcRealtimeException)?.kind) {
                VolcRealtimeException.Kind.AUTH -> tr(R.string.calls_more_rt_test_auth_failed)
                VolcRealtimeException.Kind.RATE_LIMITED -> tr(R.string.calls_more_rt_test_rate_limited)
                VolcRealtimeException.Kind.TIMEOUT -> tr(R.string.calls_more_rt_test_timeout)
                else -> tr(R.string.calls_more_rt_test_unreachable)
            }
            fail(reason)
        }
    }

    suspend fun setAudioVerified(verified: Boolean): CallActionResult = onMain {
        if (work != null || lockedDial != null) return@onMain fail(tr(R.string.calls_more_rt_end_call_first))
        val config = settings.state.value
        val id = config.activeVoiceProfileId
        withContext(Dispatchers.IO) { voiceProfiles.markAudioVerified(id, config.audioMode, verified) }
        // 取消实测只清掉「已实测」这个标记,自动接听开关留给用户:关掉的话升级后用户会以为功能坏了
        settings.save(config.copy(audioVerified = verified))
        // 用户亲手确认过的才记这条:重启/升级后 CallGuard 靠它把「已实测」补回来(见 CallGuard.ensure),
        // 否则每升一次级、每重启一次,自动接听就会静默变成"永远不接"。
        runCatching {
            app.getSharedPreferences(CallGuard.PREFS, android.content.Context.MODE_PRIVATE).edit()
                .putBoolean("audio_confirmed", verified).apply()
        }
        publish()
        ok(if (verified) tr(R.string.calls_more_rt_audio_verified) else tr(R.string.calls_more_rt_audio_unverified))
    }

    suspend fun refresh(): CallActionResult = onMain {
        loadVoiceProfiles()
        accessLock.withLock { armed = withContext(Dispatchers.IO) { access.ready() } }
        readSims()
        if (settings.state.value.enabled && work == null && liveCalls().isEmpty()) probeAudio()
        unobservedManagedCall = settings.state.value.enabled && liveCalls().isEmpty() && managedCallPresent() == true
        publish()
        maybeStartAutoAnswer()
        if (state.value.prepared) ok(tr(R.string.calls_more_rt_manage_permission_ok))
        else fail(tr(R.string.calls_more_rt_not_ready))
    }

    /**
     * 升级、重装或重启会让「本 boot 已准备」的日记对不上，自动接听就会静默变成不可用。
     * 只要自动接听是开着的、内置助手也在，就自己补一次配置，不再等用户去点。
     */
    private suspend fun rearmIfNeeded() {
        if (armed || rearmAttempted) return
        val helper = shell ?: return
        val config = settings.state.value
        // 只要求「AI 电话」开着:自动接听关着时也要把电话伴侣配好,否则页面永远显示「尚未就绪」,
        // 用户还得自己去点「检查并准备」。
        if (!config.enabled) return
        rearmAttempted = true
        accessLock.withLock {
            if (armed) return@withLock
            val error = withContext(Dispatchers.IO) { access.prepare(helper) }
            if (error == null || access.ready()) {
                armed = true
                detail = tr(R.string.calls_more_rt_companion_restored)
                publish()
                CallDebugLog.note(app, "heal", "companion rearm ok (armed=true)")
            } else {
                CallDebugLog.note(app, "heal", "companion rearm failed: ${error ?: "not-ready"}")
                // 这轮没补上(通话中、Telecom 还没准备好):过一会儿再试一次
                scope.launch {
                    delay(REARM_RETRY_MS)
                    rearmAttempted = false
                    if (settings.state.value.enabled) {
                        rearmIfNeeded()
                        maybeStartAutoAnswer()
                    }
                }
            }
        }
    }

    suspend fun prepare(): CallActionResult = onMain {
        accessLock.withLock {
            if (!settings.state.value.enabled) return@withLock report(tr(R.string.calls_more_rt_enable_ai_first))
            if (work != null || liveCalls().isNotEmpty()) return@withLock report(tr(R.string.calls_more_rt_prepare_when_idle))
            if (!access.supported) return@withLock report(tr(R.string.calls_more_telecom_unsupported))
            if (!access.hasPhonePermissions()) return@withLock report(tr(R.string.calls_more_rt_need_phone_permission))
            if (managedCallPresent() != false) return@withLock report(tr(R.string.calls_more_rt_busy_retry_later))
            val helper = shell
            if (helper == null && !com.wangzan101.mika.settings.DialerMode.enabled(app)) {
                return@withLock report(tr(R.string.calls_more_rt_connect_helper_first))
            }
            configuring = true
            publish()
            try {
                // The small transaction must run its rollback even when its UI caller leaves.
                val error = withContext(NonCancellable + Dispatchers.IO) { access.prepare(helper) }
                if (!settings.state.value.enabled) {
                    withContext(NonCancellable + Dispatchers.IO) { access.rollback(helper) }
                    armed = false
                    return@withLock report(tr(R.string.calls_more_readiness_disabled))
                }
                armed = error == null && access.ready()
                readSims()
                if (error != null) return@withLock report(error)
                probeAudio()
                detail = tr(R.string.calls_more_rt_companion_configured)
                ok(detail.orEmpty())
            } finally {
                configuring = false
                publish()
                maybeStartAutoAnswer()
            }
        }
    }

    /**
     * 关掉 AI 电话。
     *
     * `byUser` 只表示"用户在界面上亲手关的"——只有这种才写 user_disabled 标记,让自愈路径尊重它。
     * 内部/服务侧(微信服务、退出等)调用的 stop 不该把"用户选择"写死,否则一次自动停止就让 AI 电话
     * 在之后的开机/解锁/巡检里永远起不来(这正是线上"自动接听不正常"的一个原因)。
     */
    suspend fun stop(byUser: Boolean = false): CallActionResult = onMain {
        if (byUser) {
            runCatching {
                app.getSharedPreferences(CallGuard.PREFS, android.content.Context.MODE_PRIVATE).edit()
                    .putBoolean("user_disabled", true).apply()
            }
        }
        accessLock.withLock {
            armed = false
            configuring = true
            val active = cancelWork(tr(R.string.calls_more_rt_ai_off_system))
            lockedDial?.let { finishLockedDial(it, tr(R.string.calls_more_rt_ai_off_locked)) }
            stopBackgroundStandby()
            publish()
            val saved: Boolean
            val audioRestored: Boolean
            val restored: Boolean
            try {
                val stopped = withContext(NonCancellable) {
                    val savedSettings = withContext(Dispatchers.IO) {
                        runCatching { settings.save(settings.state.value.copy(enabled = false, autoAnswer = false)) }.isSuccess
                    }
                    val cleanedAudio = awaitCleanup(active)
                    val restoredAccess = withContext(Dispatchers.IO) { access.rollback(shell) }
                    Triple(savedSettings, cleanedAudio, restoredAccess)
                }
                saved = stopped.first
                audioRestored = stopped.second
                restored = stopped.third
            } finally {
                configuring = false
                publish()
            }
            if (!saved || !restored || !audioRestored) {
                report(tr(R.string.calls_more_rt_ai_off_unconfirmed))
            } else {
                detail = tr(R.string.calls_more_rt_ai_off_dialer_ok)
                publish()
                ok(detail.orEmpty())
            }
        }
    }

    suspend fun dial(number: String, simId: String? = null, task: CallTaskBrief? = null): CallActionResult = onMain {
        val taskSnapshot = try {
            task?.validatedSnapshot()
        } catch (e: IllegalArgumentException) {
            return@onMain report(e.message ?: tr(R.string.calls_more_rt_brief_invalid))
        }
        prerequisite()?.let { return@onMain report(it) }
        if (lockedDial != null) return@onMain report(tr(R.string.calls_more_rt_cancel_locked_first))
        val normalized = CallPolicy.outgoingNumber(number) ?: return@onMain report(tr(R.string.calls_more_rt_number_kind))
        if (isEmergency(normalized) != false) return@onMain report(tr(R.string.calls_more_rt_number_unsafe))
        if (liveCalls().isNotEmpty() || work != null || managedCallPresent() != false) {
            return@onMain report(tr(R.string.calls_more_rt_busy_no_dial))
        }
        readSims()
        prerequisite()?.let { return@onMain report(it) }
        if (lockedDial != null) return@onMain report(tr(R.string.calls_more_rt_cancel_locked_first))
        if (liveCalls().isNotEmpty() || work != null || managedCallPresent() != false) {
            return@onMain report(tr(R.string.calls_more_rt_busy_no_dial))
        }
        val config = settings.state.value
        val picked = CallPolicy.chooseOutgoingSim(sims.map { it.info }, simId, config.defaultOutgoingSimId)
            ?: return@onMain report(when {
                simId == null && config.defaultOutgoingSimId != null -> tr(R.string.calls_more_rt_sim_gone)
                sims.isEmpty() -> tr(R.string.calls_more_rt_no_sim_calls)
                else -> tr(R.string.calls_more_rt_choose_sim)
            })
        val sim = sims.single { it.info.id == picked.id }
        val attempt = Work(CallDirection.OUTGOING, config, requestedNumber = normalized, sim = sim, task = taskSnapshot)
        startWork(attempt)
        awaitResult(attempt)
    }

    /** Takes effect only after the owner confirms this specific task while the app is visible. */
    suspend fun queueLockedDial(number: String, simId: String? = null, task: CallTaskBrief): CallActionResult = onMain {
        if (!interactiveForeground() || !userUnlocked()) return@onMain fail(tr(R.string.calls_more_rt_unlock_confirm_dial))
        if (!secureDeviceLock()) return@onMain fail(tr(R.string.calls_more_rt_need_lock_screen))
        if (lockedDial != null) return@onMain fail(tr(R.string.calls_more_rt_locked_pending))
        val snapshot = try { task.validatedSnapshot() } catch (e: IllegalArgumentException) {
            return@onMain fail(e.message ?: tr(R.string.calls_more_rt_brief_invalid))
        }
        prerequisite()?.let { return@onMain fail(it) }
        val normalized = CallPolicy.outgoingNumber(number) ?: return@onMain fail(tr(R.string.calls_more_rt_number_kind))
        if (isEmergency(normalized) != false) return@onMain fail(tr(R.string.calls_more_rt_number_unsafe))
        if (!lockedDialIdle()) return@onMain fail(tr(R.string.calls_more_rt_busy_no_schedule))
        readSims()
        if (!withContext(Dispatchers.IO) { access.ready() }) return@onMain fail(tr(R.string.calls_more_rt_manage_unavailable))
        if (!interactiveForeground() || !userUnlocked() || !secureDeviceLock()) {
            return@onMain fail(tr(R.string.calls_more_rt_confirm_while_unlocked))
        }
        prerequisite()?.let { return@onMain fail(it) }
        if (lockedDial != null || !lockedDialIdle()) return@onMain fail(tr(R.string.calls_more_rt_already_scheduled))
        val config = settings.state.value
        val picked = CallPolicy.chooseOutgoingSim(sims.map { it.info }, simId, config.defaultOutgoingSimId)
            ?: return@onMain fail(if (simId == null && config.defaultOutgoingSimId != null) tr(R.string.calls_more_rt_sim_gone)
                else tr(R.string.calls_more_rt_choose_sim_safe))
        val sim = sims.single { it.info.id == picked.id }
        if (!CallStandbyService.notificationsAvailable(app, create = true)) return@onMain fail(tr(R.string.calls_more_rt_allow_standby_notification))
        val ticket = lockedDialGate.arm(normalized, picked.id, snapshot) ?: return@onMain fail(tr(R.string.calls_more_rt_schedule_failed))
        val pending = PendingLockedDial(ticket, config, sim, settings.credentialsRevision.value)
        lockedDial = pending
        lockedDialDetail = tr(R.string.calls_more_rt_scheduled_lock_in_45)
        // A short one-shot lock keeps the confirmation window ticking as the screen turns off.
        // There is no indefinite standby wake lock and no attempt to wake or unlock the display.
        pending.wakeLock = runCatching {
            val power = checkNotNull(app.getSystemService(PowerManager::class.java))
            power.newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, "ACS:LockedDial").apply {
                setReferenceCounted(false)
                acquire((ticket.expiresAtMs - SystemClock.elapsedRealtime() + 1_000L).coerceIn(1L, 46_000L))
            }
        }.getOrNull()
        if (pending.wakeLock == null) {
            finishLockedDial(pending, tr(R.string.calls_more_rt_confirm_window_lost))
            return@onMain fail(lockedDialDetail.orEmpty())
        }
        if (standbyService == null && !requestCallForegroundService(incoming = false)) {
            return@onMain fail(lockedDialDetail ?: tr(R.string.calls_more_rt_service_not_started))
        }
        pending.job = scope.launch(start = CoroutineStart.LAZY) { observeLockedDial(pending) }
        pending.job?.start()
        publish()
        if (lockedDial === pending) ok(tr(R.string.calls_more_rt_scheduled_android_pending))
        else fail(lockedDialDetail ?: tr(R.string.calls_more_rt_not_scheduled))
    }

    suspend fun cancelLockedDial(requestId: String): CallActionResult = onMain {
        val pending = lockedDial?.takeIf { it.ticket.id == requestId }
            ?: return@onMain fail(tr(R.string.calls_more_rt_locked_finished))
        finishLockedDial(pending, tr(R.string.calls_more_rt_locked_cancelled))
        ok(tr(R.string.calls_more_rt_locked_cancelled))
    }

    private fun secureDeviceLock(): Boolean =
        runCatching { app.getSystemService(KeyguardManager::class.java)?.isDeviceSecure == true }.getOrDefault(false)

    private fun lockedDialIdle(pending: PendingLockedDial? = null): Boolean =
        (work == null || pending != null && work?.lockedDialTicket === pending.ticket) &&
            liveCalls().isEmpty() && managedCallPresent() == false

    private fun lockedDialEligible(pending: PendingLockedDial): Boolean = userUnlocked() && secureDeviceLock() &&
        (standbyService != null || standbyStarting) && settings.state.value.audioMode == pending.config.audioMode &&
        settings.credentialsRevision.value == pending.credentialsRevision &&
        prerequisite(ignoreWork = true) == null && CallStandbyService.notificationsAvailable(app) && lockedDialIdle(pending)

    private suspend fun observeLockedDial(pending: PendingLockedDial) {
        while (lockedDial === pending) {
            val remaining = pending.ticket.expiresAtMs - SystemClock.elapsedRealtime()
            if (remaining <= 0L) {
                finishLockedDial(pending, tr(R.string.calls_more_rt_locked_expired))
                return
            }
            val deviceLocked = keyguardLocked()
            val eligible = lockedDialEligible(pending)
            if (pending.claimed) {
                if (!deviceLocked || !eligible || standbyService == null) {
                    finishLockedDial(pending, tr(R.string.calls_more_rt_locked_unlocked))
                    return
                }
            } else when (val decision = lockedDialGate.poll(pending.ticket, deviceLocked && standbyService != null, eligible)) {
                LockedDialGate.Decision.WaitingForLock -> Unit
                is LockedDialGate.Decision.Rejected -> {
                    finishLockedDial(pending, if (decision.reason == LockedDialGate.Rejection.EXPIRED) tr(R.string.calls_more_rt_locked_expired)
                        else tr(R.string.calls_more_rt_locked_conditions_changed))
                    return
                }
                is LockedDialGate.Decision.Claimed -> {
                    pending.claimed = true
                    lockedDialDetail = tr(R.string.calls_more_rt_locked_preparing)
                    val request = decision.request
                    startWork(Work(CallDirection.OUTGOING, pending.config, requestedNumber = request.number,
                        sim = pending.sim, task = request.task, lockedDialTicket = pending.ticket))
                }
            }
            if (mutable.value.lockedDialRemainingSeconds != remainingSeconds(pending)) publish()
            delay(minOf(250L, remaining))
        }
    }

    private fun remainingSeconds(pending: PendingLockedDial): Int =
        ((pending.ticket.expiresAtMs - SystemClock.elapsedRealtime()).coerceAtLeast(0L) + 999L).div(1_000L).toInt()

    private fun finishLockedDial(pending: PendingLockedDial, reason: String, cancelUnplacedWork: Boolean = true) {
        if (lockedDial !== pending) return
        lockedDial = null
        lockedDialGate.cancel(pending.ticket)
        pending.job?.cancel()
        runCatching { pending.wakeLock?.takeIf { it.isHeld }?.release() }
        pending.wakeLock = null
        lockedDialDetail = reason
        if (cancelUnplacedWork && work?.let { it.lockedDialTicket === pending.ticket && !it.placed } == true) cancelWork(reason)
        stopBackgroundStandbyIfUnneeded()
        publish()
    }

    private fun validateLockedDial(w: Work) {
        val ticket = w.lockedDialTicket ?: return
        val pending = lockedDial?.takeIf { it.ticket === ticket && it.claimed }
            ?: throw CallProblem(tr(R.string.calls_more_rt_locked_cancelled_no_dial))
        when (lockedDialGate.submissionRejection(ticket) {
            standbyService != null && lockedDialEligible(pending) && keyguardLocked()
        }) {
            LockedDialGate.Rejection.EXPIRED -> throw CallProblem(tr(R.string.calls_more_rt_locked_expired))
            null -> Unit
            else -> throw CallProblem(tr(R.string.calls_more_rt_locked_unlocked))
        }
    }

    suspend fun answer(expectedCallId: String? = null): CallActionResult = onMain {
        prerequisite()?.let { return@onMain report(it) }
        val call = liveCalls().singleOrNull()
        if (expectedCallId != null && call?.id != expectedCallId) return@onMain report(CALL_CHANGED)
        if (call == null || call.direction != CallDirection.INCOMING || call.phase != CallPhase.RINGING ||
            call.suppressed || !carrierCall(call.call)) {
            return@onMain report(tr(R.string.calls_more_rt_no_incoming_to_answer))
        }
        work?.let {
            if (it.track === call && it.direction == CallDirection.INCOMING && it.stopReason.value == null) {
                // An explicit answer for this exact call takes priority over a scheduled answer.
                if (!it.answerSent) {
                    it.manualAnswerRequested = true
                    it.autoDelayEndsAt = null
                    it.skipAutoDelay.complete(Unit)
                    detail = app.getString(R.string.calls_notification_answer_preparing)
                    publish()
                }
                return@onMain awaitResult(it)
            }
            return@onMain report(tr(R.string.calls_more_rt_ai_call_in_progress))
        }
        val attempt = Work(CallDirection.INCOMING, settings.state.value, track = call, expectedCallId = expectedCallId)
        startWork(attempt)
        awaitResult(attempt)
    }

    suspend fun hangup(expectedCallId: String? = null): CallActionResult = onMain {
        if (!settings.state.value.enabled || !armed) return@onMain report(tr(R.string.calls_more_rt_not_ready))
        val call = liveCalls().singleOrNull()
        if (expectedCallId != null && call?.id != expectedCallId) return@onMain report(CALL_CHANGED)
        if (call == null || call.phase == CallPhase.DISCONNECTING || !carrierCall(call.call)) {
            return@onMain report(tr(R.string.calls_more_rt_no_call_to_hangup))
        }
        call.suppressed = true
        val active = cancelWork(tr(R.string.calls_more_rt_user_hung_up))
        val cleaned = awaitCleanup(active)
        val endedMessage = if (cleaned) tr(R.string.calls_more_rt_ended_confirmed) else tr(R.string.calls_more_rt_ended_audio_unconfirmed)
        if (confirmedEnded(call)) return@onMain ok(endedMessage)
        if (!isCurrentCall(call, expectedCallId) || call.phase == CallPhase.DISCONNECTING) return@onMain report(CALL_CHANGED)
        if (runCatching {
                if (call.phase == CallPhase.RINGING) call.call.reject(false, null) else call.call.disconnect()
            }.isFailure) return@onMain report(tr(R.string.calls_more_rt_hangup_failed))
        val ended = waitFor(CallPolicy.CONTROL_TIMEOUT_MS) { confirmedEnded(call) } || confirmedEnded(call)
        if (ended) ok(endedMessage) else report(tr(R.string.calls_more_rt_end_unconfirmed))
    }

    suspend fun cancelAutoAnswer(expectedCallId: String? = null): CallActionResult = onMain {
        val current = work
        val target = current?.track
        if (current == null || target == null || !isPendingAutoAnswer(current, target) ||
            !isCurrentCall(target, expectedCallId)) {
            return@onMain fail(tr(R.string.calls_more_rt_nothing_to_cancel))
        }
        val active = cancelWork(tr(R.string.calls_more_rt_ai_answer_cancelled))
        if (!awaitCleanup(active)) return@onMain fail(tr(R.string.calls_more_rt_ai_answer_cancelled_unconfirmed))
        if (isCurrentCall(target, expectedCallId) && target.phase == CallPhase.RINGING) ok(tr(R.string.calls_more_rt_ai_answer_cancelled_ringing))
        else ok(tr(R.string.calls_more_rt_ai_answer_cancelled))
    }

    suspend fun takeover(): CallActionResult = takeover(null)

    internal suspend fun takeover(callId: String?): CallActionResult = onMain {
        val current = work
        if (current == null || (callId != null && callId != current.id)) return@onMain fail(tr(R.string.calls_more_rt_ai_call_ended))
        current.track?.suppressed = true
        val active = cancelWork(if (current.pendingRing) tr(R.string.calls_more_rt_ai_answer_cancelled) else tr(R.string.calls_more_rt_ai_stopped_to_dialer))
        if (awaitCleanup(active)) ok(detail ?: tr(R.string.calls_more_rt_ai_stopped))
        else report(tr(R.string.calls_more_rt_ai_stopped_audio_unconfirmed))
    }

    internal fun onCallAdded(service: MikaInCallService, call: Call) {
        CallDebugLog.note(app, "runtime", "onCallAdded state=${call.state}")
        unobservedManagedCall = false
        tracked.getOrPut(call) { Tracked(call, service) }
        onCallChanged(service, call)
    }

    internal fun onCallChanged(service: MikaInCallService, call: Call) {
        val t = tracked[call]?.takeIf { it.service === service } ?: return
        if (t.phase == CallPhase.RINGING && t.initialRingPolicy == null) {
            val initial = settings.state.value
            t.initialRingPolicy = initial
            // 这通电话「是什么号码」查一次留在这通电话上,后面几处规则判断都用同一份事实
            t.simKey = t.call.details?.accountHandle?.id
            t.facts = callerFacts(initial, t.number)
            t.ringObservedAt = SystemClock.elapsedRealtime()
            t.ringObservedWallMs = System.currentTimeMillis()
            // 只在"规则上确定不该接"时才钉死(那属于用户选择);"暂时不可接"(待命刚起、助手重连中、
            // 通知还没就绪)不能钉死,否则这通电话即使 1 秒后条件满足也永远不接了
            if (autoPauseWriting) t.autoTried = true
        }
        val calls = liveCalls()
        if (calls.isNotEmpty()) lockedDial?.takeUnless { work?.lockedDialTicket === it.ticket && work?.placed == true }
            ?.let { finishLockedDial(it, tr(R.string.calls_more_rt_other_call_locked)) }
            // 多路来电(呼叫等待)不要把每一路都标成"试过了":原本符合规则的那一路会因此永远不接
            if (calls.size > 1) CallDebugLog.note(app, "auto", "multi-call n=" + calls.size + ", 不整体标记")
        val active = work
        if (active != null) {
            if (active.track == null && active.placed && matchesOutgoing(active, t)) {
                active.track = t
            }
            val target = active.track
            if (target === t && active.direction == CallDirection.OUTGOING &&
                call.state in setOf(Call.STATE_DIALING, Call.STATE_CONNECTING, Call.STATE_ACTIVE)) {
                if (active.lockedDialTicket != null) lockedDialDetail = tr(R.string.calls_more_rt_locked_dial_confirmed)
                active.result.complete(ok(tr(R.string.calls_more_rt_dial_confirmed)))
            }
            when {
                calls.size > 1 -> cancelWork(tr(R.string.calls_more_rt_multi_call_to_dialer))
                target === t && disconnected(call) -> cancelWork(callEndMessage(t))
                target === t && active.direction == CallDirection.INCOMING && !active.answerSent && t.phase != CallPhase.RINGING ->
                    cancelWork(if (t.phase == CallPhase.ACTIVE || t.phase == CallPhase.CONNECTING || t.phase == CallPhase.HOLDING)
                        tr(R.string.calls_more_rt_handled_by_system) else tr(R.string.calls_more_rt_ringing_stopped))
                target === t && active.direction == CallDirection.INCOMING && !active.answerSent &&
                    (t.direction != CallDirection.INCOMING || !carrierCall(t.call)) ->
                    cancelWork(tr(R.string.calls_more_rt_incoming_changed))
                target === t && active.automatic && !active.answerSent &&
                    !CallPolicy.callerAllowed(settings.state.value, t.number, facts = t.facts, simKey = t.simKey) -> cancelWork(tr(R.string.calls_more_rt_incoming_rule_miss))
                target === t && t.phase != CallPhase.ACTIVE && active.bridging ->
                    cancelWork(tr(R.string.calls_more_rt_call_switched))
            }
        }
        publish()
        maybeStartAutoAnswer()
    }

    private fun maybeStartAutoAnswer() {
        if (work != null || lockedDial != null || autoPauseWriting || !canAutomaticallyAnswerHere()) {
            CallDebugLog.note(app, "auto", "skip work=${work != null} locked=${lockedDial != null}" +
                " pauseWriting=$autoPauseWriting canHere=${canAutomaticallyAnswerHere()}")
            return
        }
        val t = liveCalls().singleOrNull() ?: run {
            CallDebugLog.note(app, "auto", "skip no-single-call n=${liveCalls().size}")
            return
        }
        val initial = t.initialRingPolicy ?: run {
            CallDebugLog.note(app, "auto", "skip no-ring-policy phase=${t.phase}")
            return
        }
        if (t.phase != CallPhase.RINGING || t.direction != CallDirection.INCOMING || t.suppressed || t.autoTried) {
            CallDebugLog.note(app, "auto", "skip phase=${t.phase} dir=${t.direction} suppressed=${t.suppressed} tried=${t.autoTried}")
            return
        }
        val config = settings.state.value
        if (!CallPolicy.canStartAutoAnswer(initial, config, t.number,
                SystemClock.elapsedRealtime() - t.ringObservedAt,
                ringObservedWallMs = t.ringObservedWallMs, simKey = t.simKey)) {
            CallDebugLog.note(app, "auto", "skip policy-reject")
            return
        }
        val blocker = autoAnswerBlocker(config)
        if (blocker != null || !t.service.tracks(t.call) || !carrierCall(t.call)) {
            CallDebugLog.note(app, "auto", "skip blocker=$blocker tracks=${t.service.tracks(t.call)} carrier=${carrierCall(t.call)}")
            return
        }
        CallDebugLog.note(app, "auto", "start answer")
        t.autoTried = true
        val starting = Work(CallDirection.INCOMING, config, track = t, auto = true)
        // 记下这次是哪条规则接的,通话记录里能看到
        starting.ruleHit = CallPolicy.decisionReason(config, t.number, t.facts)
        startWork(starting)
    }

    /** 手动拨号前登记一次:接下来的拨出通话要记成「你自己拨的」。 */
    private var selfDial: Pair<String, Long>? = null

    fun markSelfDial(number: String) {
        val key = CallPolicy.incomingMatchKey(number) ?: return
        selfDial = key to System.currentTimeMillis()
        // 人工拨号由系统拨号盘执行,我们不一定看得到通话结束,
        // 所以在这里就落一条记录:方向拨出、标记「你自己拨的」、时长记 0
        val now = System.currentTimeMillis()
        val record = CallRecord(
            UUID.randomUUID().toString(), CallPolicy.incomingNumber(number), CallDirection.OUTGOING,
            now, now, tr(R.string.calls_more_rt_record_you_dialed), emptyList(),
        )
        scope.launch { records.append(record) }
    }

    /** 非 AI 的通话在结束时补一条记录(目前只记「你自己拨的」拨出通话)。 */
    private fun recordSelfDial(track: Tracked) {
        val marker = selfDial ?: return
        if (track.phase != CallPhase.DISCONNECTING && track.phase != CallPhase.UNKNOWN) return
        if (System.currentTimeMillis() - marker.second > SELF_DIAL_WINDOW_MS) { selfDial = null; return }
        if (CallPolicy.incomingMatchKey(track.number) != marker.first) return
        selfDial = null
        val started = track.createdAt
        val record = CallRecord(
            UUID.randomUUID().toString(), track.number, CallDirection.OUTGOING, started,
            System.currentTimeMillis(), tr(R.string.calls_more_rt_record_you_dialed), emptyList(),
        )
        scope.launch { records.append(record) }
    }

    /** 1.47:免提代接(没有 InCallService 的机型)挂断后补一条通话记录。 */
    fun recordAcousticAnswer(
        number: String?,
        startedAt: Long,
        endedAt: Long,
        result: String,
        transcript: List<CallTranscriptLine> = emptyList(),
    ): String {
        val id = java.util.UUID.randomUUID().toString()
        val record = CallRecord(id, number, CallDirection.INCOMING, startedAt, endedAt, result, transcript)
        scope.launch { records.append(record) }
        return id
    }

    internal fun onCallRemoved(service: MikaInCallService, call: Call) {
        val removed = tracked[call]?.takeIf { it.service === service } ?: return
        tracked.remove(call)
        if (work?.track === removed) cancelWork(
            if (confirmedEnded(removed)) callEndMessage(removed) else tr(R.string.calls_more_rt_disconnected_by_system),
        )
        publish()
    }

    internal fun onTelecomMuteChanged(service: MikaInCallService, muted: Boolean) {
        val current = work ?: return
        if (current.track?.service === service && current.muteLease?.observeTelecomMute(muted) == true) {
            cancelWork(tr(R.string.calls_more_rt_mute_released))
        }
    }

    private fun startWork(attempt: Work) {
        check(work == null)
        work = attempt
        detail = app.getString(
            if (attempt.automatic) R.string.calls_answer_pending else R.string.calls_notification_preparing,
        )
        if (attempt.automatic) {
            attempt.autoDelayEndsAt = SystemClock.elapsedRealtime() + attempt.config.autoAnswerDelaySeconds * 1_000L
        }
        attempt.job = scope.launch(start = CoroutineStart.LAZY) { runWork(attempt) }
        publish()
        attempt.job?.start()
    }

    private suspend fun waitAutoAnswerDelay(w: Work) {
        while (w.automatic) {
            val remaining = (w.autoDelayEndsAt ?: break) - SystemClock.elapsedRealtime()
            if (remaining <= 0L) break
            withTimeoutOrNull(minOf(1_000L, remaining)) { w.skipAutoDelay.await() }
            publish()
        }
        w.autoDelayEndsAt = null
        detail = app.getString(R.string.calls_notification_answer_preparing)
        publish()
    }

    private suspend fun runWork(w: Work) {
        try {
            if (!notifications.show(w.id, detail.orEmpty(), ringing = w.direction == CallDirection.INCOMING)) {
                throw CallProblem(tr(R.string.calls_more_rt_need_ai_notification))
            }
            if (!interactiveForeground()) acquireCallWakeLock(w, 20_000L)
            if (w.automatic) waitAutoAnswerDelay(w)
            prerequisite(ignoreWork = true)?.let { throw CallProblem(it) }
            validateTarget(w)
            val helper = shell ?: throw CallProblem(tr(R.string.calls_more_rt_helper_not_connected))
            val profile = voiceProfiles.get(w.config.activeVoiceProfileId)
                ?: throw CallProblem(tr(R.string.calls_more_rt_profile_unusable))
            val credentials = withContext(Dispatchers.IO) { voiceProfiles.credentials(profile.id) }
                ?: throw CallProblem(tr(R.string.calls_more_rt_credentials_unusable))
            if (!probeAudio()) throw CallProblem(audioDetail ?: tr(R.string.calls_more_rt_no_duplex_audio))
            if (shell !== helper || w.config.audioMode != settings.state.value.audioMode) {
                throw CallProblem(tr(R.string.calls_more_rt_audio_settings_changed))
            }
            validateTarget(w)
            w.mediaStage = MediaStage.VOLC_CONNECT
            val ownerRules = withContext(Dispatchers.IO) {
                runCatching { instructions.promptSnapshot() }
                    .getOrElse { throw CallProblem(tr(R.string.calls_more_rt_brief_unreadable)) }
            }
            validateTarget(w)
            val session = withTimeoutOrNull(5_000L) {
                realtimeProvider.connect(profile, credentials,
                    CallPolicy.prompt(w.config.systemPrompt, w.direction, ownerRules, task = w.task))
            } ?: throw CallProblem(tr(R.string.calls_more_rt_voice_connect_timeout_no_ai))
            w.session = session
            if (!session.setMuted(true)) throw CallProblem(tr(R.string.calls_more_rt_voice_not_ready))
            if (!withContext(Dispatchers.IO) { access.ready() }) {
                armed = false
                throw CallProblem(tr(R.string.calls_more_rt_manage_unavailable_no_ai))
            }
            prerequisite(ignoreWork = true)?.let { throw CallProblem(it) }
            validateTarget(w)
            w.mediaStage = MediaStage.TELECOM_CONNECT
            if (w.direction == CallDirection.INCOMING) {
                val target = w.track ?: throw CallProblem(tr(R.string.calls_more_rt_incoming_ended))
                w.answerSent = true
                w.telecomActionIssued = true
                detail = tr(R.string.calls_more_rt_waiting_answer_confirm)
                if (runCatching { target.call.answer(VideoProfile.STATE_AUDIO_ONLY) }.isFailure) {
                    throw CallProblem(tr(R.string.calls_more_rt_answer_request_failed))
                }
                publish()
            } else {
                if (liveCalls().isNotEmpty() || managedCallPresent() != false) throw CallProblem(tr(R.string.calls_more_rt_busy_no_dial))
                val sim = w.sim ?: throw CallProblem(tr(R.string.calls_more_rt_no_sim))
                val number = w.requestedNumber ?: throw CallProblem(tr(R.string.calls_more_rt_no_phone_number))
                // Preparing the realtime session takes time; do not let Telecom fall back to a
                // different account if the chosen SIM disappeared in the meantime.
                readSims()
                if (w.lockedDialTicket != null && !withContext(Dispatchers.IO) { access.ready() }) {
                    armed = false
                    throw CallProblem(tr(R.string.calls_more_rt_manage_unavailable_locked))
                }
                if (sims.none { it.handle == sim.handle }) throw CallProblem(tr(R.string.calls_more_rt_selected_sim_gone))
                prerequisite(ignoreWork = true)?.let { throw CallProblem(it) }
                if (liveCalls().isNotEmpty() || managedCallPresent() != false) throw CallProblem(tr(R.string.calls_more_rt_busy_no_dial))
                if (isEmergency(number) != false) throw CallProblem(tr(R.string.calls_more_rt_number_unsafe_unconfirmed))
                val extras = Bundle().apply {
                    putParcelable(TelecomManager.EXTRA_PHONE_ACCOUNT_HANDLE, sim.handle)
                    putBundle(TelecomManager.EXTRA_OUTGOING_CALL_EXTRAS, Bundle().apply { putString(TOKEN, w.id) })
                }
                validateLockedDial(w)
                w.placed = true
                w.telecomActionIssued = true
                val issued = runCatching { checkNotNull(telecom).placeCall(Uri.fromParts(PhoneAccount.SCHEME_TEL, number, null), extras) }.isSuccess
                lockedDial?.takeIf { it.ticket === w.lockedDialTicket }?.let {
                    finishLockedDial(it, if (issued) tr(R.string.calls_more_rt_waiting_locked_confirm) else tr(R.string.calls_more_rt_locked_dial_rejected))
                }
                if (!issued) {
                    throw CallProblem(tr(R.string.calls_more_rt_dial_rejected))
                }
                if (!waitFor(CallPolicy.DIAL_TIMEOUT_MS) { w.track != null }) {
                    throw CallProblem(tr(R.string.calls_more_rt_no_call_callback))
                }
            }
            val limit = if (w.direction == CallDirection.INCOMING) CallPolicy.CONTROL_TIMEOUT_MS else 55_000L
            if (!waitFor(limit) { w.track?.phase == CallPhase.ACTIVE }) {
                throw CallProblem(tr(R.string.calls_more_rt_answer_unconfirmed))
            }
            val target = w.track ?: throw CallProblem(tr(R.string.call_ui_call_ended))
            if (!carrierCall(target.call) || liveCalls().singleOrNull() !== target) {
                throw CallProblem(tr(R.string.calls_more_rt_cannot_take_over))
            }
            w.activeAt = System.currentTimeMillis()
            w.activeElapsed = SystemClock.elapsedRealtime()
            acquireCallWakeLock(w)
            w.bridging = true
            detail = tr(R.string.calls_more_rt_answered_building_audio)
            publish()
            runAudio(w, helper, session)
        } catch (e: CancellationException) {
            // Coroutine cancellation may carry a secondary descriptor-close exception.
            if (BuildConfig.DEBUG) e.suppressed.take(MAX_MEDIA_DIAGNOSTICS).forEach { debugMediaException(w, it) }
            throw e
        } catch (e: CallProblem) {
            debugMediaException(w, e)
            w.mediaCounters.noteStop(e.message ?: tr(R.string.calls_more_rt_ai_not_ready))
            w.stopReason.record(e.message ?: tr(R.string.calls_more_rt_ai_not_ready))
            // 这通电话可能还连着，但 AI 没声音了：当场告知，别让用户以为在正常通话
            notifyAudioProblemIfCallAlive(w, e.message)
        } catch (e: CallMediaFailure) {
            debugMediaException(w, e)
            w.mediaCounters.noteStop(e.message ?: tr(R.string.calls_more_rt_audio_failed))
            notifyAudioProblemIfCallAlive(w, e.message)
            if (w.stopReason.value == null) {
                w.stopReason.record(shellAudioFailure(w) ?: e.message ?: tr(R.string.calls_more_rt_audio_disconnected))
            }
        } catch (e: VolcRealtimeException) {
            debugMediaException(w, e)
            w.stopReason.record(when (e.kind) {
                VolcRealtimeException.Kind.AUTH -> tr(R.string.calls_more_rt_volc_auth_rejected)
                VolcRealtimeException.Kind.RATE_LIMITED -> tr(R.string.calls_more_rt_volc_quota)
                VolcRealtimeException.Kind.TIMEOUT, VolcRealtimeException.Kind.NETWORK -> tr(R.string.calls_more_rt_volc_unavailable)
                VolcRealtimeException.Kind.BACKPRESSURE -> tr(R.string.calls_more_rt_volc_congested)
                else -> tr(R.string.calls_more_rt_volc_cannot_continue)
            })
        } catch (e: Exception) {
            debugMediaException(w, e)
            w.stopReason.record(tr(R.string.calls_more_rt_ai_audio_failed))
        } finally {
            withContext(NonCancellable) {
                w.mediaStage = MediaStage.RELEASE
                runCatching { w.session?.close() }.onFailure { debugMediaException(w, it) }
                val restored = try { restoreAudio(w) } finally { releaseCallWakeLock(w) }
                if (w.stopReason.value == FAREWELL_ENDING) {
                    val target = w.track
                    val ended = target != null && (confirmedEnded(target) ||
                        waitFor(CallPolicy.CONTROL_TIMEOUT_MS) { confirmedEnded(target) } || confirmedEnded(target))
                    w.stopReason.refine(FAREWELL_ENDING, if (ended) tr(R.string.calls_more_rt_farewell_ended_confirmed)
                        else tr(R.string.calls_more_rt_farewell_ended_unconfirmed))
                }
                val reason = w.stopReason.value ?: tr(R.string.calls_more_rt_ai_exited)
                if (BuildConfig.DEBUG) w.mediaCounters.playbackDiagnostic()?.let { Log.d("MikaCallMedia", "playback $it") }
                w.track?.let {
                    if (w.telecomActionIssued) {
                        val answeredByAi = w.aiActive && w.direction == CallDirection.INCOMING
                        val summaryRequested = settings.state.value.summaryEnabled && w.transcript.isNotEmpty()
                        val ruleHit = if (answeredByAi) w.ruleHit else null
                        val summaryReason = if (ruleHit != null) tr(R.string.calls_more_rt_summary_reason_rule, reason, ruleHit) else reason
                        val record = CallRecord(w.id, it.number, w.direction, w.activeAt ?: it.createdAt,
                            System.currentTimeMillis(), summaryReason, w.transcript.toList(), task = w.task,
                            audioReport = w.mediaCounters.recordReport(),
                            summaryStatus = if (summaryRequested) SummaryStatus.PENDING else SummaryStatus.NOT_REQUESTED)
                        scope.launch {
                            records.append(record)
                            if (answeredByAi) notifications.completed(w.id, record.number, w.direction,
                                summaryPending = summaryRequested)
                            if (summaryRequested) summarizeCall(w.id, record.transcript)
                        }
                    }
                }
                // AI 接不起来(还没接管就失败):按设置要么留着响铃让你接,要么直接挂断
                if (w.automatic && w.direction == CallDirection.INCOMING && !w.telecomActionIssued &&
                    settings.state.value.fallback == CallFallback.HANGUP) {
                    val target = w.track
                    if (target != null && !disconnected(target.call)) {
                        runCatching { target.call.reject(false, null) }
                            .onFailure { debugMediaException(w, it) }
                        w.stopReason.record(tr(R.string.calls_more_rt_reason_ai_no_answer, reason))
                        detail = tr(R.string.calls_more_rt_reason_ai_no_answer, reason)
                    }
                }
                if (work === w) {
                    lockedDial?.takeIf { it.ticket === w.lockedDialTicket }?.let {
                        finishLockedDial(it, reason, cancelUnplacedWork = false)
                    }
                    work = null
                    detail = if (restored) reason else tr(R.string.calls_more_rt_reason_audio_unconfirmed, reason)
                    if (w.lockedDialTicket != null) lockedDialDetail = detail
                    stopBackgroundStandbyIfUnneeded()
                    if (w.telecomActionIssued && w.track?.phase == CallPhase.ACTIVE) notifications.handoff()
                    else notifications.clear()
                    publish()
                }
                w.result.complete(fail(detail ?: reason))
                w.cleaned.complete(restored)
            }
        }
    }

    suspend fun retrySummary(id: String): CallActionResult {
        if (!settings.state.value.summaryEnabled) {
            return CallActionResult(false, app.getString(R.string.calls_summary_cloud_consent))
        }
        val record = records.state.value.firstOrNull { it.id == id }
            ?: return CallActionResult(false, tr(R.string.calls_more_rt_record_not_found))
        if (record.transcript.isEmpty()) return CallActionResult(false, tr(R.string.calls_more_rt_no_transcript))
        return if (records.retryFailedSummary(id) { summarizeCall(id, it.transcript) }) CallActionResult(true, tr(R.string.sweep_ui_call_summary_updated))
        else CallActionResult(false, app.getString(R.string.calls_summary_failed))
    }

    private suspend fun summarizeCall(id: String, transcript: List<CallTranscriptLine>): Boolean {
        val direction = records.state.value.firstOrNull { it.id == id }?.direction ?: CallDirection.INCOMING
        val summary = try {
            if (!settings.state.value.summaryEnabled) null
            else app.providers.modelFor(ModelRole.Main)?.let {
                CallSummaryGenerator.generate(it, transcript, direction) { settings.state.value.summaryEnabled }
            }
        } catch (e: CancellationException) {
            throw e
        } catch (_: Exception) {
            null
        }
        return if (summary == null) {
            records.setSummary(id, null, SummaryStatus.FAILED)
            records.state.value.firstOrNull { it.id == id }?.let { notifications.updateCompletedSummary(id, it.number, it.direction, null, failed = true) }
            false
        } else {
            val saved = records.setSummary(id, summary, SummaryStatus.READY) == CallHistory.Result.SAVED
            if (saved) records.state.value.firstOrNull { it.id == id }?.let {
                notifications.updateCompletedSummary(id, it.number, it.direction, summary, failed = false)
            }
            saved
        }
    }

    /** Only a pending AI attempt or active call can hold a timed partial wake lock. */
    private fun acquireCallWakeLock(w: Work, timeoutMs: Long = CallStandbyPolicy.activeWakeBudgetMs(w.config.maxCallSeconds)) {
        releaseCallWakeLock(w)
        runCatching {
            val power = app.getSystemService(PowerManager::class.java) ?: return
            val lock = power.newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, "ACS:ActiveCall")
            lock.setReferenceCounted(false)
            w.wakeLock = lock
            lock.acquire(timeoutMs)
        }.onFailure { debugMediaException(w, it) }
    }

    private fun releaseCallWakeLock(w: Work) {
        val lock = w.wakeLock ?: return
        w.wakeLock = null
        runCatching { if (lock.isHeld) lock.release() }.onFailure { debugMediaException(w, it) }
    }

    private suspend fun probeAudio(): Boolean {
        val helper = shell ?: return false
        val mode = settings.state.value.audioMode
        val epoch = ++probeEpoch
        val probe = withContext(Dispatchers.IO) { runCatching { helper.probeCallAudio(mode.wire) }.getOrNull() }
        if (helper !== shell || mode != settings.state.value.audioMode) return false
        val ready = probe?.getBoolean("ready") == true
        if (epoch == probeEpoch) {
            audioReady = ready
            audioDetail = if (ready) tr(R.string.calls_more_rt_audio_ready_needs_test)
                else probe?.getString("reason")?.take(160)?.takeIf { it.isNotBlank() } ?: tr(R.string.calls_more_rt_helper_cannot_detect)
            publish()
        }
        return ready
    }

    private suspend fun runAudio(w: Work, helper: IMikaShell, session: CallRealtimeSession) {
        val greeting = CallPolicy.spokenGreeting(w.config.greeting, hasTask = w.task != null)
        val notification = app.getString(
            if (greeting.isBlank()) R.string.calls_notification_connected_waiting else R.string.calls_notification_connected,
        )
        if (!notifications.show(w.id, app.getString(R.string.calls_notification_connecting_audio), ringing = false)) {
            throw CallProblem(tr(R.string.calls_more_rt_notification_unavailable))
        }
        // Capture is never started while ringing, dialing, held, or in a different call.
        val target = w.track ?: throw CallProblem(tr(R.string.call_ui_call_ended))
        if (!sameActiveMuteTarget(w, target) || target.suppressed || shell !== helper) {
            throw CallProblem(tr(R.string.calls_more_rt_state_changed_no_audio))
        }
        w.mediaStage = MediaStage.MUTE_ACQUIRE
        val mute = acquireTelecomMute(w, target)
        if (!sameActiveMuteTarget(w, target) || target.suppressed || shell !== helper ||
            !settings.state.value.enabled || !mute.isConfirmed(target.service.telecomMuted, microphoneMuted())) {
            throw CallProblem(tr(R.string.calls_more_rt_state_or_mute_changed))
        }
        w.mediaStage = MediaStage.SHELL_OPEN
        w.audioHelper = helper
        val channel = withContext(NonCancellable + Dispatchers.IO) {
            // 先按配置走；失败就换另一条路(retry once)再试一次。
            // 真机上 Direct 有时会把上行路由到意外设备类型 → 这一次没有声音，
            // 而下一次又好了，所以换路重试比直接放弃更值。
            val preferred = w.config.audioMode
            val modes = listOf(preferred, preferred.other())
            var result: android.os.Bundle? = null
            var lastReason: String? = null
            for ((attempt, mode) in modes.withIndex()) {
                val r = helper.openCallAudio(mode.wire, w.audioOwner)
                if (r?.getBoolean("ready") == true) {
                    result = r
                    if (attempt > 0) {
                        CallDebugLog.note(app, "media", "audio retry ok mode=$mode (first=$preferred)")
                    }
                    break
                }
                lastReason = r?.getString("reason")
                CallDebugLog.note(app, "media", "audio open failed mode=$mode reason=${lastReason?.take(120)}")
                // 这一轮没建起来，给系统一点时间释放，再换路
                if (attempt == 0) Thread.sleep(250)
            }
            if (result?.getBoolean("ready") != true) {
                throw CallProblem(lastReason?.take(160)?.takeIf { it.isNotBlank() } ?: tr(R.string.calls_more_rt_no_duplex_established))
            }
            val down = result.fd("downlink")
            val up = result.fd("uplink")
            if (down == null || up == null ||
                result.getInt("captureRate") != session.inputSampleRate ||
                result.getInt("playRate") != session.outputSampleRate) {
                runCatching { down?.close() }
                runCatching { up?.close() }
                throw CallProblem(tr(R.string.calls_more_rt_helper_audio_incompatible))
            }
            val capture = ParcelFileDescriptor.AutoCloseInputStream(down)
            val playback = ParcelFileDescriptor.AutoCloseOutputStream(up)
            w.capture = capture
            w.playback = playback
            CallDebugLog.note(app, "media", "bridge start direction=${w.direction} greeting=${if (greeting.isBlank()) "none" else "${greeting.length}字"}")
            CallPcmBridge(capture, playback) {
                withContext(Dispatchers.IO) { runCatching { helper.flushCallAudio(w.audioOwner) }.getOrDefault(false) }
            }
        }
        if (!sameActiveMuteTarget(w, target) || target.suppressed || shell !== helper ||
            !settings.state.value.enabled || !mute.isConfirmed(target.service.telecomMuted, microphoneMuted())) {
            throw CallProblem(tr(R.string.calls_more_rt_state_or_mute_no_voice))
        }
        val remaining = (w.config.maxCallSeconds * 1_000L - (SystemClock.elapsedRealtime() - w.activeElapsed)).coerceAtLeast(1)
        w.mediaStage = MediaStage.PCM_BRIDGE
        withTimeoutOrNull(remaining) {
            coroutineScope {
                val watchdog = launch {
                    var lastBytes = -1L
                    var stalled = 0
                    while (true) {
                        delay(if (w.aiActive) 1_500 else 350)
                        val stats = withContext(Dispatchers.IO) {
                            runCatching { helper.callAudioStats(w.audioOwner) }.getOrNull()
                        }
                        if (stats?.getBoolean("active") != true) {
                            CallDebugLog.note(app, "media", "helper audio stopped reason=${stats?.getString("reason")} ai=${w.aiActive}")
                            throw CallMediaFailure(shellAudioStopDiagnostic(stats?.getString("reason"))
                                ?: tr(R.string.calls_more_rt_device_stopped_audio))
                        }
                        val bytes = stats.getLong("downBytes")
                        w.mediaCounters.shellStats(
                            stats.getInt("mode", -1), stats.getInt("rxDevice", -1),
                            stats.getInt("txDevice", -1), stats.getInt("downPeak", 0),
                        )
                        CallDebugLog.note(app, "media", "stats down=$bytes up=${stats.getLong("upBytes")} ai=${w.aiActive}")
                        if (!w.aiActive) {
                            if (callAudioHasStarted(greeting, bytes, stats.getLong("upBytes"))) {
                                if (!notifications.show(w.id, notification, ringing = false)) {
                                    throw CallProblem(tr(R.string.calls_more_rt_notification_unavailable))
                                }
                                w.aiActive = true
                                detail = notification
                                if (w.direction == CallDirection.INCOMING) {
                                    w.result.complete(ok(if (greeting.isBlank()) tr(R.string.calls_more_rt_answered_waiting_speech)
                                        else tr(R.string.calls_more_rt_answered_bridge_running)))
                                }
                                publish()
                            } else if (SystemClock.elapsedRealtime() - w.activeElapsed >= 7_000) {
                                CallDebugLog.note(app, "media", "audio never started after 7s down=$bytes up=${stats.getLong("upBytes")}")
                                throw CallMediaFailure(tr(R.string.calls_more_rt_duplex_timeout))
                            }
                        } else {
                            stalled = if (lastBytes == bytes) stalled + 1 else 0
                            if (stalled >= 2) {
                                CallDebugLog.note(app, "media", "uplink stalled at down=$bytes up=${stats.getLong("upBytes")}")
                                throw CallMediaFailure(tr(R.string.calls_more_rt_carrier_input_stalled))
                            }
                        }
                        lastBytes = bytes
                    }
                }
                try {
                    channel.run(
                        session, greeting, counters = w.mediaCounters,
                        onTranscript = { role, text -> appendTranscript(w.transcript, role, text) },
                        onFinalTranscript = { role, text ->
                            if (work === w && w.stopReason.value == null && target.phase == CallPhase.ACTIVE &&
                                liveCalls().singleOrNull() === target && liveTranscriptCallId == target.id &&
                                appendTranscript(liveTranscript, role, text)) {
                                publish()
                            }
                        },
                        awaitFarewellDrain = { fence ->
                            if (!sameActiveMuteTarget(w, target) || target.suppressed || work !== w) false
                            else awaitFarewellPlayback(helper, w, fence)
                        },
                        commitFarewell = {
                            // No suspension: speech can still cancel the waiter up to this point.
                            if (target.suppressed || w.stopReason.value != null || shell !== helper ||
                                !settings.state.value.enabled || !sameActiveMuteTarget(w, target) ||
                                !mute.isConfirmed(target.service.telecomMuted, microphoneMuted())) false
                            else if (runCatching { target.call.disconnect() }.isSuccess) w.stopReason.record(FAREWELL_ENDING)
                            else false
                        },
                    )
                } finally {
                    watchdog.cancel()
                }
            }
        }
        // A natural ending already issued the owner-bound disconnect with media still running.
        if (w.stopReason.value == FAREWELL_ENDING) return
        val ending = tr(R.string.calls_more_rt_time_limit)
        if (!w.stopReason.record(ending)) return
        w.mediaStage = MediaStage.RELEASE
        w.session?.close()
        val restored = restoreAudio(w)
        w.aiActive = false
        w.bridging = false
        if (!restored || work !== w || target.suppressed || !sameActiveMuteTarget(w, target)) return
        val ended = runCatching { target.call.disconnect() }.isSuccess &&
            (waitFor(CallPolicy.CONTROL_TIMEOUT_MS) { confirmedEnded(target) } || confirmedEnded(target))
        w.stopReason.refine(ending, if (ended) tr(R.string.calls_more_rt_time_limit_ended_confirmed)
            else tr(R.string.calls_more_rt_time_limit_ended_unconfirmed))
    }

    private suspend fun awaitFarewellPlayback(helper: IMikaShell, w: Work, fence: CallFarewellFence): Boolean {
        suspend fun reached(): Boolean {
            val stats = withContext(Dispatchers.IO) { runCatching { helper.callAudioStats(w.audioOwner) }.getOrNull() }
            return stats?.getBoolean("active") == true && fence.reached(
                playedEpoch = stats.getLong("upPlaybackEpoch", -1L),
                acceptedBytes = stats.getLong("upPlaybackEpochDataBytes", -1L),
                primeFrames = stats.getLong("upPlaybackPrimeFrames", -1L),
                playedFrames = stats.getLong("upPlaybackHeadFrames", -1L),
                fresh = stats.getBoolean("upPlaybackHeadFresh"),
                routed = stats.getBoolean("upPlaybackRouteReady"),
            )
        }
        return withTimeoutOrNull(10_000L) {
            while (!reached()) delay(100L)
            // Keep the collector live through the quiet tail; any new speech cancels this waiter.
            delay(if (fence.explicit) 1_000L else 3_500L)
            reached()
        } == true
    }

    private fun appendTranscript(lines: MutableList<CallTranscriptLine>, role: String, text: String): Boolean {
        val line = CallTranscriptLine(role, text.trim().take(CallHistory.MAX_LINE_LENGTH))
        if (line.text.isEmpty() || lines.lastOrNull() == line) return false
        if (lines.size >= CallHistory.MAX_LINES) lines.removeAt(0)
        lines.add(line)
        return true
    }

    private suspend fun acquireTelecomMute(w: Work, target: Tracked): TelecomMuteLease {
        val service = target.service
        var baseline: TelecomMuteLease? = null
        val known = awaitMute {
            if (!sameActiveMuteTarget(w, target) || target.suppressed) return@awaitMute false
            baseline = TelecomMuteLease.fromBaseline(service.telecomMuted, microphoneMuted())
            baseline != null
        }
        val lease = baseline?.takeIf { known }
            ?: throw CallProblem(tr(R.string.calls_more_rt_mute_state_unknown))
        w.muteLease = lease
        if (lease.needsMuteRequest) {
            // Mark before the Binder request: an in-flight mute still needs a compensating
            // unmute if the acknowledgement times out while this exact call remains active.
            lease.markMuteRequested()
            if (!service.requestMute(target.call, true)) {
                throw CallProblem(tr(R.string.calls_more_rt_mute_request_rejected))
            }
        }
        val confirmed = awaitMute {
            sameActiveMuteTarget(w, target) && !target.suppressed &&
                lease.isConfirmed(service.telecomMuted, microphoneMuted())
        }
        if (!confirmed) throw CallProblem(tr(R.string.calls_more_rt_mic_mute_unconfirmed))
        return lease
    }

    private fun sameActiveMuteTarget(w: Work, target: Tracked): Boolean =
        target.phase == CallPhase.ACTIVE && sameMuteTarget(w, target)

    private fun sameMuteTarget(w: Work, target: Tracked): Boolean =
        work === w && w.track === target && isCurrentCall(target, target.id) &&
            (target.phase == CallPhase.ACTIVE || target.phase == CallPhase.HOLDING) && target.service.tracks(target.call)

    private fun microphoneMuted(): Boolean? = runCatching {
        app.getSystemService(AudioManager::class.java)?.isMicrophoneMute
    }.getOrNull()

    private suspend fun awaitMute(ready: () -> Boolean): Boolean = withTimeoutOrNull(MUTE_ACK_MS) {
        while (!ready()) delay(40)
        true
    } == true

    private suspend fun shellAudioFailure(w: Work): String? = withContext(Dispatchers.IO) {
        val helper = w.audioHelper ?: return@withContext null
        val stats = runCatching { helper.callAudioStats(w.audioOwner) }.getOrNull() ?: return@withContext null
        if (stats.getBoolean("active")) null else shellAudioStopDiagnostic(stats.getString("reason"))
    }

    private suspend fun restoreAudio(w: Work): Boolean {
        // Release and flush hardware media before making the handset microphone available again.
        val shellRestored = restoreShellAudio(w)
        val muteRestored = restoreTelecomMute(w)
        return shellRestored && muteRestored
    }

    private suspend fun restoreTelecomMute(w: Work): Boolean {
        val lease = w.muteLease ?: return true
        val target = w.track
        fun sameCall() = target != null && sameMuteTarget(w, target)
        val plan = lease.beginRelease(sameCall())
        if (plan == TelecomMuteLease.Release.REQUEST_UNMUTE && target != null) {
            // No suspension since sameCall() above. Do not send a global mute command on a
            // different call, even if this service is still bound after the original call ended.
            target.service.requestMute(target.call, false)
        }
        // Telecom 有时 2 秒内不确认取消静音(系统卡顿/OEM 延迟):多问两轮再判失败,
        // 否则这通电话后半段可能停在"主叫听不到用户说话"的状态
        var restored = awaitMute {
            plan.confirmed(sameCall(), target?.service?.telecomMuted, microphoneMuted())
        }
        var muteRetry = 0
        while (!restored && muteRetry < 2) {
            if (plan == TelecomMuteLease.Release.REQUEST_UNMUTE && target != null && sameCall()) {
                runCatching { target.service.requestMute(target.call, false) }
            }
            restored = awaitMute {
                plan.confirmed(sameCall(), target?.service?.telecomMuted, microphoneMuted())
            }
            muteRetry++
        }
        if (restored) w.muteLease = null
        return restored
    }

    private suspend fun restoreShellAudio(w: Work): Boolean = withContext(Dispatchers.IO) {
        val helper = w.audioHelper
        runCatching { w.capture?.close() }.onFailure { debugMediaException(w, it) }
        runCatching { w.playback?.close() }.onFailure { debugMediaException(w, it) }
        w.capture = null
        w.playback = null
        if (helper == null) return@withContext true
        // 助手进程已经不在时,它那边的通话音频不可能还在跑;本地 capture/playback 上方已关,
        // 就算恢复完成,不该把"助手死了"记成"音频恢复失败"(ShellCallAudio 也从不改麦克风静音,
        // microphoneRestored 恒为 true,丢 stats 只会造成虚构失败)。
        if (!runCatching { helper.asBinder().pingBinder() }.getOrDefault(false)) {
            w.audioHelper = null
            return@withContext true
        }
        runCatching {
            helper.stopCallAudio(w.audioOwner)
            val stats = helper.callAudioStats(w.audioOwner) ?: return@runCatching false
            w.mediaCounters.outputShellAccepted(
                bytes = stats.getLong("upBytes", -1L),
                zeroCount = stats.getLong("upWriteZeroCount", -1L),
                zeroMaxMs = stats.getLong("upWriteZeroMaxMs", -1L),
                lastWriteAgeMs = stats.getLong("upLastWriteAgeMs", -1L),
                playbackHeadFrames = stats.getLong("upPlaybackHeadFrames", -1L),
                flushMaxMs = stats.getLong("upFlushMaxMs", -1L),
                captureSilencedMs = if (stats.getBoolean("clientSilencedKnown")) stats.getLong("clientSilencedMaxMs", -1L) else -1L,
            )
            !stats.getBoolean("active") && stats.getBoolean("microphoneRestored")
        }.onFailure { debugMediaException(w, it) }.getOrDefault(false).also {
            if (it) w.audioHelper = null
        }
    }

    private fun debugMediaException(w: Work, error: Throwable) {
        // 通话"没声音"这类问题,现场只在这一次调用里:以前只写 Log.d 还得是 DEBUG 包,
        // 装机后装完就没有任何证据了。改成落到 call-debug.log(会镜像到外部目录,adb 能读),
        // 并带上卡在哪一步(stage)与原因(CallProblem 的 message 就是具体那道门)。
        if (w.mediaDiagnosticCount >= MAX_MEDIA_DIAGNOSTICS) return
        w.mediaDiagnosticCount++
        val type = error.javaClass.simpleName.take(64).ifBlank { "Exception" }
        val reason = error.message?.take(160).orEmpty()
        CallDebugLog.note(app, "media", "fail stage=${w.mediaStage.name} type=$type reason=$reason")
        if (BuildConfig.DEBUG) Log.d("MikaCallMedia", "stage=${w.mediaStage.name} exception=$type reason=$reason")
    }

    private val CallAudioMode.wire: Int get() = if (this == CallAudioMode.DIRECT) 1 else 2

    /**
     * AI 音频没建起来/断了，但这通电话还没挂：立刻给用户一条提示。
     *
     * 以前这种失败只写进通话记录（标「待处理」），通话当下用户完全不知道
     * 对方听不见——白说一通。这里只看"电话还在"，不判断原因，原因原文带上。
     */
    private fun notifyAudioProblemIfCallAlive(w: Work, reason: String?) {
        val track = w.track ?: return
        if (!w.telecomActionIssued) return
        if (confirmedEnded(track)) return
        runCatching { notifications.audioProblem(reason.orEmpty()) }
    }

    private fun Bundle.fd(key: String): ParcelFileDescriptor? =
        if (AndroidCompat.supportsTypedParcelableExtras()) getParcelable(key, ParcelFileDescriptor::class.java)
        else getParcelable(key)

    private fun validateTarget(w: Work) {
        if (w.direction == CallDirection.INCOMING) {
            val t = w.track
            if (t == null || !isCurrentCall(t, w.expectedCallId) || t.phase != CallPhase.RINGING ||
                t.direction != CallDirection.INCOMING || t.suppressed || !t.service.tracks(t.call) || !carrierCall(t.call)) {
                throw CallProblem(tr(R.string.calls_more_rt_incoming_changed))
            }
            if (w.automatic) {
                if (!canAutomaticallyAnswerHere()) throw CallProblem(tr(R.string.calls_more_rt_standby_unavailable))
                val config = settings.state.value
                val initial = t.initialRingPolicy
                if (autoPauseWriting || initial == null ||
                    !CallPolicy.callerAllowed(initial, t.number, t.ringObservedWallMs, facts = t.facts, simKey = t.simKey) ||
                    !CallPolicy.callerAllowed(config, t.number, facts = t.facts, simKey = t.simKey) || config.audioMode != w.config.audioMode ||
                    SystemClock.elapsedRealtime() - t.ringObservedAt > CallPolicy.AUTO_ANSWER_WINDOW_MS) {
                    throw CallProblem(tr(R.string.calls_more_rt_incoming_timed_out))
                }
            }
        } else {
            if (liveCalls().isNotEmpty()) throw CallProblem(tr(R.string.calls_more_rt_busy_call_exists))
            validateLockedDial(w)
        }
    }

    private fun isCurrentCall(target: Tracked, expectedCallId: String?): Boolean =
        liveCalls().singleOrNull() === target && (expectedCallId == null || target.id == expectedCallId)

    private fun isPendingAutoAnswer(w: Work, target: Tracked): Boolean =
        w.automatic && w.track === target && target.phase == CallPhase.RINGING && !target.suppressed &&
            !w.answerSent && w.stopReason.value == null

    private fun autoAnswerBlocker(config: CallConfig, notificationReady: Boolean? = null): String? {
        // 配置层原因统一由 CallReadiness 给(开关/音频/时段/暂停/号码来源/凭据),
        // 这里只追加"运行时"那层(助手、通知、音频通道就绪)
        CallReadiness.configReason(config)?.let { return it }
        return prerequisite(ignoreWork = true, notificationReady = notificationReady)
            ?: if (!audioReady) audioDetail ?: tr(R.string.calls_more_rt_audio_not_ready) else null
    }

    private fun prerequisite(
        ignoreWork: Boolean = false,
        notificationReady: Boolean? = null,
    ): String? = when {
        !settings.state.value.enabled -> tr(R.string.calls_more_readiness_disabled)
        configuring -> tr(R.string.calls_more_rt_configuring)
        !armed || !access.hasPhonePermissions() -> tr(R.string.calls_more_rt_prepare_first)
        shell == null -> tr(R.string.calls_more_rt_helper_not_connected)
        !activeVoiceProfile().credentialsConfigured -> tr(R.string.calls_more_readiness_no_credentials)
        !activeVoiceProfile().connectionTested -> tr(R.string.calls_more_rt_test_voice_first)
        !(notificationReady ?: notifications.ready()) -> tr(R.string.calls_more_rt_allow_ai_notification)
        !ignoreWork && work?.direction == CallDirection.OUTGOING -> tr(R.string.calls_more_rt_other_call_processing)
        else -> null
    }

    private fun cancelWork(reason: String): Work? {
        val active = work ?: return null
        active.stopReason.record(reason)
        active.track?.suppressed = true
        active.job?.cancel()
        publish()
        return active
    }

    private suspend fun awaitCleanup(w: Work?): Boolean =
        w == null || withTimeoutOrNull(CallPolicy.CONTROL_TIMEOUT_MS) { w.cleaned.await() } == true

    private suspend fun awaitResult(w: Work): CallActionResult = try {
        w.result.await()
    } catch (e: CancellationException) {
        if (!w.telecomActionIssued && !w.automatic && work === w) cancelWork(tr(R.string.calls_more_rt_operation_cancelled))
        throw e
    }

    private suspend fun waitFor(timeout: Long, test: () -> Boolean): Boolean =
        withTimeoutOrNull(timeout) { changes.first { test() }; true } == true

    private fun publish() {
        val config = settings.state.value
        val enabled = config.enabled
        val calls = if (enabled) liveCalls() else emptyList()
        val current = calls.firstOrNull()
        val soleCallId = calls.singleOrNull()?.id
        if (soleCallId != liveTranscriptCallId) {
            liveTranscriptCallId = soleCallId
            liveTranscript.clear()
        }
        val active = work.takeIf { enabled }
        val notificationReady = enabled && notifications.ready()
        val pending = current != null && active != null && isPendingAutoAnswer(active, current) && calls.size == 1
        val countdown = active?.autoDelayEndsAt?.takeIf { pending }
            ?.let { it - SystemClock.elapsedRealtime() }?.takeIf { it > 0L }?.let { ((it + 999) / 1_000).toInt() }
        val pauseSeconds = if (enabled && config.autoAnswer) {
            CallPolicy.autoAnswerPauseRemainingMs(config, System.currentTimeMillis())
                .takeIf { it > 0L }?.let { 1L + (it - 1L) / 1000L }
        } else null
        val standbyNotify = enabled && config.autoAnswer && CallStandbyService.notificationsAvailable(app)
        val baseBlocker = if (enabled && config.autoAnswer) autoAnswerBlocker(config, notificationReady) else null
        val standbyBlocked = if (enabled && config.autoAnswer) when {
            !userUnlocked() -> tr(R.string.calls_more_rt_unlock_after_reboot)
            !standbyNotify -> tr(R.string.calls_standby_notifications_required)
            baseBlocker != null -> baseBlocker
            pauseSeconds != null -> tr(R.string.calls_auto_paused)
            standbyStarting && standbyIncomingRequested -> null
            !isIncomingStandbyRunning() -> standbyStartError ?: tr(R.string.calls_more_rt_start_standby_in_page)
            else -> null
        } else null
        val blocker = if (enabled && config.autoAnswer) baseBlocker ?: if (!canAutomaticallyAnswerHere()) {
            standbyBlocked ?: tr(R.string.calls_more_rt_standby_starting)
        } else null else null
        val autoStage = when {
            countdown != null -> CallAutoAnswerStage.COUNTDOWN
            pending -> CallAutoAnswerStage.PREPARING
            active?.automatic == true && active.answerSent && active.stopReason.value == null && !active.aiActive ->
                CallAutoAnswerStage.ANSWERING
            !enabled || !config.autoAnswer -> CallAutoAnswerStage.OFF
            pauseSeconds != null -> CallAutoAnswerStage.PAUSED
            blocker != null -> CallAutoAnswerStage.BLOCKED
            calls.isNotEmpty() || active != null || unobservedManagedCall -> CallAutoAnswerStage.BUSY
            else -> CallAutoAnswerStage.STANDBY
        }
        val profile = activeVoiceProfile()
        val serviceReady = profile.credentialsConfigured && profile.connectionTested
        val deviceReady = enabled && armed && shell != null && audioReady
        val manualReady = deviceReady && serviceReady && prerequisite(ignoreWork = true, notificationReady = notificationReady) == null
        val dialReady = manualReady && sims.isNotEmpty()
        val autoAnswerReady = manualReady && CallStandbyService.notificationsAvailable(app) &&
            CallPolicy.answersSomeCallers(config)
        mutable.value = CallRuntimeState(
            prepared = enabled && armed && !configuring,
            phase = current?.phase ?: when {
                active?.direction == CallDirection.OUTGOING -> CallPhase.DIALING
                enabled && unobservedManagedCall -> CallPhase.UNKNOWN
                else -> CallPhase.IDLE
            },
            direction = current?.direction ?: active?.direction,
            callId = calls.singleOrNull()?.id,
            number = current?.number ?: active?.requestedNumber,
            aiActive = active?.aiActive == true,
            detail = if (enabled && unobservedManagedCall && current == null) tr(R.string.calls_more_rt_call_callback_missing) else detail,
            pendingAutoAnswer = pending,
            autoAnswerStage = autoStage,
            autoAnswerRemainingSeconds = countdown,
            autoAnswerPauseRemainingSeconds = pauseSeconds,
            autoAnswerBlockedReason = blocker.takeIf { autoStage == CallAutoAnswerStage.BLOCKED },
            liveTranscript = liveTranscript.toList(),
            historyWriteFailed = records.writeFailed.value,
            simOptions = sims.map { it.info },
            shellConnected = shell != null,
            notificationsAvailable = notificationReady,
            audioReady = enabled && audioReady,
            serviceReady = serviceReady,
            deviceReady = deviceReady,
            manualReady = manualReady,
            dialReady = dialReady,
            autoAnswerReady = autoAnswerReady,
            audioDetail = audioDetail,
            canAnswer = enabled && current?.phase == CallPhase.RINGING && current.direction == CallDirection.INCOMING &&
                !current.suppressed && calls.size == 1 && (active == null || active.track === current && !active.answerSent && active.stopReason.value == null) &&
                prerequisite(ignoreWork = true, notificationReady = notificationReady) == null && carrierCall(current.call),
            canHangUp = enabled && armed && current != null && current.phase != CallPhase.DISCONNECTING &&
                calls.size == 1 && carrierCall(current.call),
            canTakeOver = active != null && active.stopReason.value == null,
            backgroundStandbyRunning = isIncomingStandbyRunning(),
            backgroundStandbyStarting = standbyStarting && standbyIncomingRequested,
            backgroundStandbyBlockedReason = standbyBlocked,
            lockedDialRequestId = lockedDial?.ticket?.id,
            lockedDialRemainingSeconds = lockedDial?.let(::remainingSeconds),
            lockedDialPreparing = lockedDial?.claimed == true,
            lockedDialDetail = lockedDialDetail,
        )
        changes.value++
    }

    private fun report(message: String): CallActionResult {
        detail = message
        publish()
        return fail(message)
    }

    private fun liveCalls() = tracked.values.filter { it.call.state != Call.STATE_DISCONNECTED }

    private fun confirmedEnded(t: Tracked): Boolean = t.call.state == Call.STATE_DISCONNECTED ||
        (t.call !in tracked && managedCallPresent() == false)

    private fun managedCallPresent(): Boolean? = runCatching { telecom?.isInManagedCall }.getOrNull()

    private fun isEmergency(number: String): Boolean? = runCatching { telephony?.isEmergencyNumber(number) }.getOrNull()

    private fun carrierCall(call: Call): Boolean {
        val d = call.details ?: return false
        if (d.videoState != VideoProfile.STATE_AUDIO_ONLY ||
            d.callProperties and (Call.Details.PROPERTY_SELF_MANAGED or Call.Details.PROPERTY_IS_EXTERNAL_CALL or
                Call.Details.PROPERTY_NETWORK_IDENTIFIED_EMERGENCY_CALL or Call.Details.PROPERTY_EMERGENCY_CALLBACK_MODE or
                Call.Details.PROPERTY_CONFERENCE or Call.Details.PROPERTY_RTT) != 0 ||
            call.parent != null || call.children.isNotEmpty()) return false
        val number = d.handle?.let { rawHandle ->
            if (rawHandle.scheme != PhoneAccount.SCHEME_TEL) return false
            CallPolicy.incomingNumber(rawHandle.schemeSpecificPart) ?: return false
        }
        val handle = d.accountHandle ?: return false
        if (subscription(handle) == null) return false
        return number == null || isEmergency(number) == false
    }

    private fun matchesOutgoing(w: Work, tracked: Tracked): Boolean =
        tracked.direction == CallDirection.OUTGOING && tracked.number == w.requestedNumber &&
            tracked.call.details?.accountHandle == w.sim?.handle &&
            runCatching { tracked.call.details?.intentExtras?.getString(TOKEN) == w.id }.getOrDefault(false)

    private suspend fun readSims() {
        sims = if (!access.hasPhonePermissions()) emptyList() else withContext(Dispatchers.IO) {
            runCatching {
                val service = telecom ?: return@runCatching emptyList()
                val preferred = service.getDefaultOutgoingPhoneAccount(PhoneAccount.SCHEME_TEL)
                val subscriptionService = app.getSystemService(SubscriptionManager::class.java)
                service.callCapablePhoneAccounts.mapNotNull { handle ->
                    val id = subscription(handle) ?: return@mapNotNull null
                    val sim = subscriptionService?.getActiveSubscriptionInfo(id) ?: return@mapNotNull null
                    // 两张同名运营商的卡要分得清:名字后面补「卡 1 / 卡 2」
                    val slot = sim.simSlotIndex + 1
                    val carrier = sim.displayName?.toString()?.take(60)?.ifBlank { null }
                    val label = if (carrier == null) tr(R.string.calls_more_rt_sim_slot, slot) else tr(R.string.calls_more_rt_sim_carrier_slot, carrier, slot)
                    CarrierSim(CallSim("sim-$id", label, handle == preferred), handle)
                }.distinctBy { it.info.id }
            }.getOrDefault(emptyList())
        }
    }

    private fun subscription(handle: PhoneAccountHandle): Int? = runCatching {
        if (android.os.Build.VERSION.SDK_INT < 30) null
        else telephony?.createForPhoneAccountHandle(handle)?.subscriptionId?.takeIf { it >= 0 }
    }.getOrNull()

    private fun callEndMessage(call: Tracked): String = when (call.call.details?.disconnectCause?.code) {
        android.telecom.DisconnectCause.BUSY -> tr(R.string.calls_more_rt_line_busy)
        android.telecom.DisconnectCause.ERROR, android.telecom.DisconnectCause.RESTRICTED -> tr(R.string.calls_more_rt_call_failed_reported)
        android.telecom.DisconnectCause.MISSED -> tr(R.string.calls_more_rt_incoming_missed)
        else -> tr(R.string.call_ui_call_ended)
    }

    private suspend fun <T> onMain(block: suspend () -> T): T = withContext(Dispatchers.Main.immediate) { block() }
    private fun ok(message: String) = CallActionResult(true, message)
    private fun fail(message: String) = CallActionResult(false, message)

    private class CarrierSim(val info: CallSim, val handle: PhoneAccountHandle)
    private class PendingLockedDial(
        val ticket: LockedDialGate.Ticket,
        val config: CallConfig,
        val sim: CarrierSim,
        val credentialsRevision: Long,
    ) {
        var job: Job? = null
        var claimed = false
        var wakeLock: PowerManager.WakeLock? = null
    }

    private class Tracked(val call: Call, val service: MikaInCallService) {
        val id = UUID.randomUUID().toString()
        val number get() = numberOf(call)
        val direction get() = when (call.details?.callDirection) {
            Call.Details.DIRECTION_INCOMING -> CallDirection.INCOMING
            Call.Details.DIRECTION_OUTGOING -> CallDirection.OUTGOING
            else -> null
        }
        val phase get() = when (call.state) {
            Call.STATE_DIALING, Call.STATE_SELECT_PHONE_ACCOUNT, Call.STATE_NEW -> CallPhase.DIALING
            Call.STATE_RINGING -> CallPhase.RINGING
            Call.STATE_CONNECTING -> CallPhase.CONNECTING
            Call.STATE_ACTIVE -> CallPhase.ACTIVE
            Call.STATE_HOLDING -> CallPhase.HOLDING
            Call.STATE_DISCONNECTING, Call.STATE_DISCONNECTED -> CallPhase.DISCONNECTING
            else -> CallPhase.UNKNOWN
        }
        val createdAt = System.currentTimeMillis()
        var initialRingPolicy: CallConfig? = null
        /** 这次自动接听命中的规则(写进通话记录)。 */
        var ruleHit: String? = null
        /** 这通电话走的是哪张 SIM(平台账号 id);不知道就是 null。 */
        var simKey: String? = null
        var ringObservedAt: Long = 0L
        var ringObservedWallMs: Long = 0L
        var autoTried = false
        /** 这通电话的主叫事实(通讯录/隐藏/国际/重复/骚扰),在第一次响铃时查一次。 */
        var facts = CallerFacts()
        var suppressed = false
    }
    private enum class MediaStage { PREFLIGHT, VOLC_CONNECT, TELECOM_CONNECT, MUTE_ACQUIRE, SHELL_OPEN, PCM_BRIDGE, RELEASE }

    private class Work(
        val direction: CallDirection,
        val config: CallConfig,
        var track: Tracked? = null,
        val auto: Boolean = false,
        val requestedNumber: String? = null,
        val sim: CarrierSim? = null,
        val expectedCallId: String? = null,
        val task: CallTaskBrief? = null,
        val lockedDialTicket: LockedDialGate.Ticket? = null,
    ) {
        val id = UUID.randomUUID().toString()
        /** 这次自动接听命中的规则(写进通话记录);用户手动接管的不记。 */
        var ruleHit: String? = null
        /** 这通电话走的是哪张 SIM(平台账号 id);不知道就是 null。 */
        var simKey: String? = null
        val result = CompletableDeferred<CallActionResult>()
        val cleaned = CompletableDeferred<Boolean>()
        val transcript = mutableListOf<CallTranscriptLine>()
        val pendingRing get() = direction == CallDirection.INCOMING && !answerSent
        var manualAnswerRequested = false
        val automatic get() = auto && !manualAnswerRequested
        var autoDelayEndsAt: Long? = null
        val skipAutoDelay = CompletableDeferred<Unit>()
        var job: Job? = null
        var placed = false
        var answerSent = false
        var telecomActionIssued = false
        var bridging = false
        var aiActive = false
        var activeAt: Long? = null
        var activeElapsed: Long = 0L
        val stopReason = CallStopReason()
        var mediaStage = MediaStage.PREFLIGHT
        var mediaDiagnosticCount = 0
        val mediaCounters = CallMediaCounters()
        var session: CallRealtimeSession? = null
        val audioOwner = Binder()
        var audioHelper: IMikaShell? = null
        var muteLease: TelecomMuteLease? = null
        var wakeLock: PowerManager.WakeLock? = null
        var capture: ParcelFileDescriptor.AutoCloseInputStream? = null
        var playback: ParcelFileDescriptor.AutoCloseOutputStream? = null
    }

    /**
     * 给「没有 InCallService 回调」的机型(realme/ColorOS)用。
     *
     * 这些系统不让第三方默认拨号器接管通话,但 App 仍可以用 TelecomManager.acceptRingingCall()
     * 接起来。接起之后由助手打开「不要求静音手机麦」的双向通话音频,再把实时语音接上,
     * 就能做到和 HONOR 一样的 AI 对话。返回 null 表示已经在跑,直到通话结束才返回。
     */
    suspend fun startAcousticBridge(owner: android.os.Binder): String? {
        if (work != null) return tr(R.string.calls_more_rt_ai_call_running)
        val helper = shell ?: return tr(R.string.calls_more_rt_helper_offline)
        val config = settings.state.value
        if (!config.enabled) return tr(R.string.calls_more_rt_ai_off)
        val profile = voiceProfiles.get(config.activeVoiceProfileId) ?: return tr(R.string.calls_more_rt_no_voice_profile)
        val credentials = voiceProfiles.credentials(profile.id) ?: return tr(R.string.calls_more_rt_no_voice_credentials)
        android.util.Log.i("AcousticBridge", "start: profile=" + profile.name + " helper=" + helper)
        val result = withContext(Dispatchers.IO) {
            runCatching { helper.openCallAudioDuplex(owner) }.getOrElse { e ->
                android.util.Log.i("AcousticBridge", "open failed: " + e.message)
                return@withContext null
            }
        }
        if (result?.getBoolean("ready") != true) {
            val reason = result?.getString("reason")?.takeIf { it.isNotBlank() } ?: tr(R.string.calls_more_rt_cannot_open_audio)
            android.util.Log.i("AcousticBridge", "open not ready: " + reason)
            return tr(R.string.calls_more_rt_audio_channel_prefix, reason)
        }
        android.util.Log.i("AcousticBridge", "open ready mode=" + result.getInt("mode", -1)
            + " rx=" + result.getInt("captureRate", -1) + " tx=" + result.getInt("playRate", -1))
        val down = result.fd("downlink") ?: return tr(R.string.calls_more_rt_no_downlink_pipe)
        val up = result.fd("uplink") ?: return tr(R.string.calls_more_rt_no_uplink_pipe)
        val capture = ParcelFileDescriptor.AutoCloseInputStream(down)
        val playback = ParcelFileDescriptor.AutoCloseOutputStream(up)
        val greeting = CallPolicy.spokenGreeting(config.greeting, hasTask = false)
        return try {
            val session = runCatching { realtimeProvider.connect(profile, credentials, config.systemPrompt) }
                .getOrElse { e ->
                    android.util.Log.i("AcousticBridge", "realtime connect failed: " + e.message)
                    return tr(R.string.calls_more_rt_voice_connect_failed_prefix, e.message ?: e.javaClass.simpleName)
                }
            android.util.Log.i("AcousticBridge", "realtime connected, bridge start")
            try {
                CallPcmBridge(capture, playback) {
                    withContext(Dispatchers.IO) { runCatching { helper.flushCallAudio(owner) }.getOrDefault(false) }
                }.run(session, greeting, null, { _, _ -> }, { _, _ -> })
                android.util.Log.i("AcousticBridge", "bridge run returned")
            } catch (e: Exception) {
                android.util.Log.i("AcousticBridge", "bridge failed: " + e.message)
                return tr(R.string.calls_more_rt_audio_bridge_failed_prefix, e.message ?: e.javaClass.simpleName)
            } finally {
                runCatching { session.close() }
            }
            null
        } finally {
            runCatching { capture.close() }
            runCatching { playback.close() }
            runCatching { helper.stopCallAudio(owner) }
        }
    }

    private class CallProblem(message: String) : Exception(message)

    /**
     * 这通来电「是什么号码」:[hidden] 看有没有主叫号码,[international] 看是不是 + 开头,
     * [repeated] 看本地通话记录里 10 分钟内这个号码是否已经打过,[inContacts] 查通讯录(只有智能接听需要)。
     * 查到的结果会在整通电话里复用,避免倒计时阶段和接听前判断不一致。
     */
    private fun callerFacts(config: CallConfig, number: String?): CallerFacts {
        val hidden = number == null
        val key = number?.let(CallPolicy::incomingMatchKey)
        val now = System.currentTimeMillis()
        val repeated = key != null && records.state.value.any { record ->
            record.direction == CallDirection.INCOMING && record.number != null &&
                CallPolicy.incomingMatchKey(record.number) == key &&
                now - record.endedAtMs in 0..REPEAT_WINDOW_MS
        }
        val inContacts = !hidden && config.preset == CallPreset.SMART && ContactsLookup.inContacts(app, number)
        return CallerFacts(
            inContacts = inContacts,
            hidden = hidden,
            international = number?.trim()?.startsWith("+") == true,
            repeated = repeated,
        )
    }

    private companion object {
        const val MAX_MEDIA_DIAGNOSTICS = 4
        /** 10 分钟内同一个号码又打来,算「重复来电」。 */
        const val REPEAT_WINDOW_MS = 10 * 60_000L
        /** 手动拨号到通话结束的合理窗口:超过就算不上「刚拨的那通」。 */
        const val SELF_DIAL_WINDOW_MS = 60 * 60_000L
        const val STANDBY_START_MS = 5_000L
        const val MUTE_ACK_MS = 2_000L
        val CALL_CHANGED: String get() = tr(R.string.calls_more_rt_call_changed_reread)
        private val FAREWELL_ENDING: String get() = tr(R.string.calls_more_rt_farewell_ending)
        const val TOKEN = "com.wangzan101.mika.CALL_REQUEST_TOKEN"
        fun disconnected(call: Call): Boolean =
            call.state == Call.STATE_DISCONNECTED || call.state == Call.STATE_DISCONNECTING

        fun numberOf(call: Call): String? {
            val details = call.details ?: return null
            if (details.callDirection == Call.Details.DIRECTION_INCOMING &&
                details.handlePresentation != TelecomManager.PRESENTATION_ALLOWED) return null
            return details.handle?.takeIf { it.scheme == PhoneAccount.SCHEME_TEL }
                ?.schemeSpecificPart?.let(CallPolicy::incomingNumber)
        }
    }
}

/** The first event owns the history outcome; secondary cleanup exceptions cannot replace it. */
internal class CallStopReason {
    var value: String? = null
        private set

    fun record(reason: String): Boolean {
        if (value != null) return false
        value = reason
        return true
    }

    /** A timeout may report the confirmed outcome of its own hangup attempt. */
    fun refine(expected: String, reason: String) {
        if (value == expected) value = reason
    }
}

/** 自动补配置没成功时,隔多久再试(助手刚连上、Telecom 还没备好的情况)。 */
private const val REARM_RETRY_MS = 20_000L
