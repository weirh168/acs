package com.wangzan101.mika.wechat

import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.Service
import android.content.Context
import android.content.Intent
import android.os.IBinder
import androidx.core.app.NotificationCompat
import com.wangzan101.mika.R
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/**
 * 微信半自动代接:用户点「让 AI 接」之后,接听 → 播一句话 → 探测本机记录档位 → 出结果通知。
 * 只做一小段,做完就 stopSelf,不常驻。真正的流程在 [WeChatCallSession],与全自动入口共用一份。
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
        scope.launch {
            runCatching { session(title, text) }
            stopSelf()
        }
        return START_NOT_STICKY
    }

    private suspend fun session(title: String, text: String) {
        WeChatCallNotifier.cancel(this)
        val outcome = withContext(Dispatchers.IO) { WeChatCallSession.start(this@WeChatCallService, title, text) }
        if (outcome == null) {
            // 上一次会话还没收尾(例如全自动那边正在接),这次不重复接
            log("session busy, result skipped")
            return
        }
        if (!outcome.ok) {
            // 延迟期间用户自己接了、或对方已挂断:不是失败,不用弹通知打扰
            if (outcome.code == WeChatAnswerGate.SKIPPED) {
                log("skipped: " + outcome.detail)
                return
            }
            result("AI 没能自动接听", "原因：" + outcome.code + "，请手动接听")
            return
        }
        result(
            "已代接微信来电",
            buildString {
                append(
                    when (outcome.spoken) {
                        WeChatGreeting.Spoken.DONE -> "已向对方播报 AI 告知（轻音）。"
                        WeChatGreeting.Spoken.SILENT -> "静音代接：没有播报，对方只听到接通。"
                        WeChatGreeting.Spoken.FAILED -> "播报失败（可查原因）。"
                    },
                )
                append(" 本机记录档位：")
                append(
                    when (outcome.tier) {
                        "A" -> "A（可读系统通话录音）"
                        "B" -> "B（仅本端麦克风）"
                        else -> "C（不录音，只记元数据）"
                    },
                )
                if (text.isNotBlank()) append(" · ").append(text)
            },
        )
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
        WeChatCallLog.append(this, "wechat-call.log", line)
    }

    companion object {
        const val ACTION_ARM = "com.wangzan101.mika.wechat.ARM"
        const val EXTRA_TITLE = "title"
        const val EXTRA_TEXT = "text"
        private const val CHANNEL = "mika_wechat_result"
        private const val RESULT_ID = 0x0ac7
        private const val TAG = "WeChatCall"
    }
}
