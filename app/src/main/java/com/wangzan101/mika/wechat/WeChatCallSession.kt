package com.wangzan101.mika.wechat

import android.content.Context
import android.media.AudioManager
import com.wangzan101.mika.core.agent.LatencyTrace
import java.util.concurrent.atomic.AtomicBoolean

/**
 * 一次代接会话:拉起微信通话页 → 接听 → 播开场白 → 探记录档位。
 *
 * 半自动(用户点通知)和全自动(无障碍窗口兜底)两条入口以前各写了一遍同样的流程,
 * 冷却和「正在跑」判据也各管各的,同一次来电可能被两边同时接。现在只有这一份实现。
 */
object WeChatCallSession {
    data class Outcome(
        val ok: Boolean,
        val code: String,
        val detail: String,
        val spoken: WeChatGreeting.Spoken,
        val tier: String,
        val modeBefore: Int,
        val modeAfter: Int,
    )

    private val running = AtomicBoolean(false)

    /** 返回 null 表示上一次还没跑完,这次直接放弃。 */
    fun start(context: Context, title: String, detail: String): Outcome? {
        val app = context.applicationContext
        if (!running.compareAndSet(false, true)) {
            WeChatCallLog.append(app, LOG, "session busy, skip title=$title")
            return null
        }
        return try {
            WeChatCallLog.append(app, LOG, "session start title=$title detail=$detail")
            run(app)
        } catch (t: Throwable) {
            WeChatCallLog.append(app, LOG, "session error ${t.javaClass.simpleName}:${t.message}")
            Outcome(false, "WX_SESSION_ERROR", t.javaClass.simpleName, WeChatGreeting.Spoken.FAILED, "C", -1, -1)
        } finally {
            running.set(false)
        }
    }

    private fun run(app: Context): Outcome {
        val am = app.getSystemService(AudioManager::class.java)
        LatencyTrace.mark("wechat.armed")
        // 来电可能只挂在通知上,先把微信通话页拉到前台再点
        runCatching { WeChatLaunch.send() }
        Thread.sleep(900)
        val modeBefore = am?.mode ?: -1
        WeChatCallLog.append(app, LOG, "answer try mode=$modeBefore")
        val answer = WeChatAnswerer.answer(app)
        val modeAfter = am?.mode ?: -1
        if (!answer.ok) {
            WeChatCallLog.append(app, LOG, "answer failed code=${answer.code} ${answer.detail}")
            return Outcome(false, answer.code, answer.detail, WeChatGreeting.Spoken.FAILED, "C", modeBefore, modeAfter)
        }
        LatencyTrace.mark("wechat.answered")
        val prefs = WeChatCallPrefs.forContext(app)
        val spoken = WeChatGreeting.speak(app, prefs.greetingText)
        LatencyTrace.mark("wechat.spoke")
        val tier = runCatching { WeChatCapability.probe(app) }.getOrDefault("C")
        WeChatCallLog.append(app, LOG, "answered mode=$modeAfter spoken=$spoken tier=$tier")
        return Outcome(true, "", "", spoken, tier, modeBefore, modeAfter)
    }

    private const val LOG = "wechat-call.log"
}
