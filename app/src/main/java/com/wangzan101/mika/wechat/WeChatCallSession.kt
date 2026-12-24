package com.wangzan101.mika.wechat

import android.content.Context
import android.media.AudioManager
import com.wangzan101.mika.core.agent.LatencyTrace
import java.util.concurrent.atomic.AtomicBoolean
import com.wangzan101.mika.BuildConfig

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
        if (!BuildConfig.WECHAT_CALL) return null
        val app = context.applicationContext
        if (!running.compareAndSet(false, true)) {
            WeChatCallLog.append(app, LOG, "session busy, skip title=$title")
            return null
        }
        return try {
            WeChatCallLog.append(app, LOG, "session start title=$title detail=$detail")
            run(app, video = detail.contains("视频"), title = title)
        } catch (t: Throwable) {
            WeChatCallLog.append(app, LOG, "session error ${t.javaClass.simpleName}:${t.message}")
            Outcome(false, "WX_SESSION_ERROR", t.javaClass.simpleName, WeChatGreeting.Spoken.FAILED, "C", -1, -1)
        } finally {
            running.set(false)
        }
    }

    private fun run(app: Context, video: Boolean = false, title: String = ""): Outcome {
        val am = app.getSystemService(AudioManager::class.java)
        val prefs = WeChatCallPrefs.forContext(app)
        // 接通前记下媒体音量:微信接通时会把媒体音量顶到最大,结束后要还原回去
        val musicBefore = runCatching { am?.getStreamVolume(AudioManager.STREAM_MUSIC) }.getOrNull() ?: -1
        LatencyTrace.mark("wechat.armed")
        // 来电可能只挂在通知上,先把微信通话页拉到前台再点
        runCatching { WeChatLaunch.send() }
        Thread.sleep(900)
        // 用户设了「多久后由 AI 代接」就先等一会儿,把机会留给他自己接
        val delaySeconds = prefs.answerDelaySeconds
        if (delaySeconds > 0) {
            WeChatCallLog.append(app, LOG, "delay ${delaySeconds}s before answering")
            Thread.sleep(delaySeconds * 1000L)
        }
        // 等通话页出现(来电到渲染完常要一两秒);期间用户自己接了就不再等。
        // 但认出通话页只用于日志:这台机器的微信用盲点接,拿它当前置条件会把来电全挡掉。
        val modeBefore = am?.mode ?: -1
        val pagePresent = WeChatAnswerer.waitCallPage(am)
        if (!WeChatAnswerGate.shouldAnswer(modeBefore)) {
            // 等待期间用户自己接了:不再顶上去
            WeChatCallLog.append(app, LOG, "skip: ${WeChatAnswerGate.skipReason(modeBefore)} page=$pagePresent")
            return Outcome(false, WeChatAnswerGate.SKIPPED, "已由用户接听", WeChatGreeting.Spoken.SILENT, "C", modeBefore, modeBefore)
        }
        // 视频不代接:直接挂断 + 回一句,再让 ACS 自己去微信发(微信界面读不到节点)
        val videoCall = video || WeChatAnswerer.videoInviteNow()
        if (videoCall && !prefs.answerVideo) {
            val r = WeChatVideoDecline.handle(app, prefs.videoReplyText, title)
            return Outcome(false, "WX_VIDEO_DECLINED", "已挂断:" + r.replied, WeChatGreeting.Spoken.SILENT, "C", modeBefore, am?.mode ?: -1)
        }
        WeChatCallLog.append(app, LOG, "answer try mode=$modeBefore page=$pagePresent")
        val answer = WeChatAnswerer.answer(app)
        val modeAfter = am?.mode ?: -1
        if (!answer.ok) {
            WeChatCallLog.append(app, LOG, "answer failed code=${answer.code} ${answer.detail}")
            return Outcome(false, answer.code, answer.detail, WeChatGreeting.Spoken.FAILED, "C", modeBefore, modeAfter)
        }
        LatencyTrace.mark("wechat.answered")
        val spoken = WeChatGreeting.speak(app, prefs.greetingText, video = videoCall || answer.video)
        restoreMusicVolume(app, am, musicBefore)
        LatencyTrace.mark("wechat.spoke")
        val tier = runCatching { WeChatCapability.probe(app) }.getOrDefault("C")
        WeChatCallLog.append(app, LOG, "answered mode=$modeAfter spoken=$spoken tier=$tier")
        return Outcome(true, "", "", spoken, tier, modeBefore, modeAfter)
    }

    /** 微信接通会把媒体音量顶到最大;只在「现在等于最大、原来更小」时还原,不去覆盖用户自己调的音量。 */
    private fun restoreMusicVolume(app: Context, am: AudioManager?, before: Int) {
        if (am == null || before < 0) return
        val max = runCatching { am.getStreamMaxVolume(AudioManager.STREAM_MUSIC) }.getOrDefault(-1)
        val now = runCatching { am.getStreamVolume(AudioManager.STREAM_MUSIC) }.getOrDefault(-1)
        // 只在「原值是 1..max-1」时才还原:微信响铃期间会把媒体流压到 0,那时读到的 0 不是用户的音量,
        // 照着还原会把手机静音(实际踩过一次:volume restored 15->0)。
        if (max <= 0 || now < 0) return
        if (before <= 0 || before >= max) return
        if (now < max) return
        runCatching { am.setStreamVolume(AudioManager.STREAM_MUSIC, before, 0) }
        WeChatCallLog.append(app, LOG, "volume restored $now->$before")
    }

    private const val LOG = "wechat-call.log"
}
