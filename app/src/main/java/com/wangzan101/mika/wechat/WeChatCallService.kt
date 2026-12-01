package com.wangzan101.mika.wechat

import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.Service
import android.content.Context
import android.content.Intent
import android.media.AudioManager
import android.os.IBinder
import androidx.core.app.NotificationCompat
import com.wangzan101.mika.R
import com.wangzan101.mika.core.agent.LatencyTrace
import com.wangzan101.mika.voice.VoiceOutput
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/**
 * 微信半自动代接:用户点「让 AI 接」之后,接听 → 播一句话 → 探测本机记录档位 → 出结果通知。
 * 只做一小段,做完就 stopSelf,不常驻。
 */
class WeChatCallService : Service() {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        if (intent?.action != ACTION_ARM) {
            stopSelf()
            return START_NOT_STICKY
        }
        val title = intent.getStringExtra(EXTRA_TITLE).orEmpty()
        val text = intent.getStringExtra(EXTRA_TEXT).orEmpty()
        scope.launch { runCatching { session(title, text) }; stopSelf() }
        return START_NOT_STICKY
    }

    private suspend fun session(title: String, text: String) {
        WeChatCallNotifier.cancel(this)
        LatencyTrace.mark("wechat.armed")
        // 先把微信通话页拉到前台,再点接听
        runCatching { WeChatLaunch.send() }
        Thread.sleep(900)
        val answer = WeChatAnswerer.answer(this)
        if (!answer.ok) {
            log("answer failed code=" + answer.code + " " + answer.detail)
            result("AI 没能自动接听", "原因：" + answer.code + "，请手动接听")
            return
        }
        log("answered")
        LatencyTrace.mark("wechat.answered")
        val am = getSystemService(AudioManager::class.java)
        runCatching { am?.isSpeakerphoneOn = true }
        val spoke = speak(SCRIPT)
        LatencyTrace.mark("wechat.spoke")
        val tier = withContext(Dispatchers.IO) { WeChatCapability.probe(this@WeChatCallService) }
        log("tier=" + tier + " spoke=" + spoke)
        result(
            "已代接微信来电",
            buildString {
                append(if (spoke) "已向对方播报 AI 告知。" else "播报失败（可查原因）。")
                append(" 本机记录档位：")
                append(
                    when (tier) {
                        "A" -> "A（可读系统通话录音）"
                        "B" -> "B（仅本端麦克风）"
                        else -> "C（不录音，只记元数据）"
                    },
                )
                if (text.isNotBlank()) append(" · ").append(text)
            },
        )
    }

    private fun speak(sentence: String): Boolean {
        val out = VoiceOutput(this)
        val ok = runCatching { out.start() }.getOrDefault(false)
        if (!ok) {
            runCatching { out.close() }
            return false
        }
        out.feed(sentence)
        out.finish()
        // 简单等播完:按 5 字/秒估算,最多 8 秒
        val wait = ((sentence.length / 5) * 1000L).coerceIn(1500L, 8000L)
        Thread.sleep(wait)
        runCatching { out.close() }
        return true
    }

    private fun result(title: String, body: String) {
        val nm = getSystemService(NotificationManager::class.java) ?: return
        if (nm.getNotificationChannel(CHANNEL) == null) {
            nm.createNotificationChannel(NotificationChannel(CHANNEL, "微信代接结果", NotificationManager.IMPORTANCE_DEFAULT))
        }
        val n = NotificationCompat.Builder(this, CHANNEL)
            .setSmallIcon(R.drawable.ic_notification)
            .setContentTitle(title)
            .setContentText(body)
            .setStyle(NotificationCompat.BigTextStyle().bigText(body))
            .setAutoCancel(true)
            .build()
        runCatching { nm.notify(RESULT_ID, n) }
    }

    private fun log(line: String) {
        android.util.Log.i(TAG, line)
        runCatching {
            val dir = getExternalFilesDir(null) ?: filesDir
            java.io.File(dir, "wechat-call.log").appendText(System.currentTimeMillis().toString() + " " + line + "\n")
        }
    }

    companion object {
        const val ACTION_ARM = "com.wangzan101.mika.wechat.ARM"
        const val EXTRA_TITLE = "title"
        const val EXTRA_TEXT = "text"
        private const val CHANNEL = "mika_wechat_result"
        private const val RESULT_ID = 0x0ac7
        private const val TAG = "WeChatCall"

        /** 单句告知:合规 + 让对方愿意说事。 */
        private const val SCRIPT = "您好，我是 AI 助手，这通电话会被记录。机主现在不方便接听，您方便说一句要办的事吗？我会转达。"
    }
}
