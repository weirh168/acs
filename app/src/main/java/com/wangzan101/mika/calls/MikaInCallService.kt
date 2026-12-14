package com.wangzan101.mika.calls

import com.wangzan101.mika.compat.AndroidCompat

import android.content.Intent
import android.os.Build
import android.telecom.Call
import android.telecom.CallAudioState
import android.telecom.InCallService
import android.util.Log
import com.wangzan101.mika.BuildConfig
import com.wangzan101.mika.MikaApp

/** Non-UI companion service; the user's dialer owns the native call screens and ring tone. */
class MikaInCallService : InCallService() {
    private val runtime get() = (application as MikaApp).calls
    private val callback = object : Call.Callback() {
        override fun onStateChanged(call: Call, state: Int) = runtime.onCallChanged(this@MikaInCallService, call)
        override fun onDetailsChanged(call: Call, details: Call.Details) = runtime.onCallChanged(this@MikaInCallService, call)
    }
    private val attached = mutableSetOf<Call>()
    private val muteState = TelecomMuteState(AndroidCompat.usesDedicatedCallMuteCallback())
    internal val telecomMuted: Boolean? get() = muteState.value
    private var muteDebugEvents = 0

    @Suppress("DEPRECATION")
    internal fun tracks(call: Call): Boolean = call in attached &&
        calls.filter { it.state != Call.STATE_DISCONNECTED }.singleOrNull() === call

    @Suppress("DEPRECATION")
    internal fun requestMute(call: Call, muted: Boolean): Boolean =
        (call.state == Call.STATE_ACTIVE || (!muted && call.state == Call.STATE_HOLDING)) &&
            tracks(call) && runCatching {
                debugMute("request", muted)
                setMuted(muted)
            }.isSuccess

    @Suppress("DEPRECATION", "OVERRIDE_DEPRECATION")
    override fun onCallAudioStateChanged(audioState: CallAudioState) {
        reportMute(TelecomMuteState.Source.LEGACY_AUDIO, audioState.isMuted)
    }

    override fun onMuteStateChanged(isMuted: Boolean) {
        reportMute(TelecomMuteState.Source.MUTE_CALLBACK, isMuted)
    }

    private fun reportMute(source: TelecomMuteState.Source, muted: Boolean) {
        val update = muteState.update(source, muted)
        val debugSource = when {
            update == TelecomMuteState.Update.IGNORED_LEGACY -> "legacy_ignored"
            source == TelecomMuteState.Source.LEGACY_AUDIO -> "legacy_audio"
            else -> "mute_callback"
        }
        debugMute(debugSource, muted)
        if (update == TelecomMuteState.Update.CHANGED) runtime.onTelecomMuteChanged(this, muted)
    }

    private fun debugMute(source: String, muted: Boolean) {
        if (BuildConfig.DEBUG && muteDebugEvents < 24) {
            muteDebugEvents++
            Log.d("MikaCallMute", "source=$source muted=$muted")
        }
    }

    override fun onCallAdded(call: Call) {
        CallDebugLog.note(this, "inCall", "onCallAdded state=${call.state} dir=${call.details?.callDirection}" +
            " carrier=${call.details?.handle?.scheme}")
        // 来电时进程已被 Telecom 拉起：顺手把常驻服务要回来（此处允许起前台服务），
        // 这样即使开机广播被厂商拦掉，锁屏接听后进程也不会被回收
        runCatching {
            val prefs = getSharedPreferences("mika_call_settings", MODE_PRIVATE)
            // 开关从运行时状态读(与 CallReadiness 同源),别再裸读 prefs;只有"是否授权过后台待命"读 prefs
            val cfg = runtime.settings.state.value
            val on = cfg.enabled && cfg.autoAnswer &&
                prefs.getBoolean("background_standby_authorized", false)
            CallDebugLog.note(this, "inCall", "standby-restart=$on")
            if (on) startForegroundService(CallStandbyService.bootIntent(this))
        }
        super.onCallAdded(call)
        attached.add(call)
        call.registerCallback(callback)
        runtime.onCallAdded(this, call)
    }

    override fun onCallRemoved(call: Call) {
        call.unregisterCallback(callback)
        attached.remove(call)
        runtime.onCallRemoved(this, call)
        super.onCallRemoved(call)
    }

    override fun onCreate() {
        super.onCreate()
        // 系统把 InCallService 绑上了：记一行，方便确认"确实绑回来了"
        runCatching { CallDebugLog.note(this, "heal", "companion bound (onCreate)") }
        runCatching { runtime.onCompanionBound() }
    }

    override fun onBind(intent: Intent?): android.os.IBinder? {
        runCatching { CallDebugLog.note(this, "heal", "companion bound (onBind)") }
        return super.onBind(intent)
    }

    override fun onUnbind(intent: Intent?): Boolean {
        clearCalls()
        // 绑定断了：立刻尝试重新注册/绑定（不等下一次来电）
        runCatching { runtime.onCompanionBindingLost("onUnbind") }
        return super.onUnbind(intent)
    }

    override fun onDestroy() {
        clearCalls()
        runCatching { runtime.onCompanionBindingLost("onDestroy") }
        super.onDestroy()
    }

    private fun clearCalls() {
        val removing = attached.toList()
        attached.clear()
        muteState.reset()
        muteDebugEvents = 0
        removing.forEach { call ->
            call.unregisterCallback(callback)
            runtime.onCallRemoved(this, call)
        }
    }
}