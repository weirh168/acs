package com.wangzan101.mika.wechat


import com.wangzan101.mika.i18n.tr

import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.Service
import android.content.Context
import android.content.Intent
import android.os.IBinder
import androidx.core.app.NotificationCompat
import com.wangzan101.mika.R
import com.wangzan101.mika.BuildConfig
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
        if (!BuildConfig.WECHAT_CALL) {
            stopSelf()
            return START_NOT_STICKY
        }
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
            // 用户自己接了 / 对方已挂断:不算失败,不用弹通知打扰
            if (outcome.code == WeChatAnswerGate.SKIPPED) {
                log("skipped: " + outcome.detail)
                return
            }
            // 失败也要说人话:发生了什么 + 下一步做什么
            result(
                WeChatCallMessages.title(this, outcome.code),
                WeChatCallMessages.explain(this, outcome.code, outcome.detail),
            )
            remember("failed", outcome.code)
            return
        }
        val body = buildString {
            append(WeChatCallMessages.spoken(this@WeChatCallService, outcome.spoken))
            append(" ")
            append(WeChatCallMessages.tier(this@WeChatCallService, outcome.tier))
            if (text.isNotBlank()) append(" · ").append(text)
        }
        result(getString(R.string.wx_msg_answered_title), body)
        remember("ok", outcome.code)
    }

    /** 记下这次结果,设置页里能回看,不用去翻日志。 */
    private fun remember(kind: String, code: String) {
        runCatching {
            WeChatCallPrefs.forContext(this).lastResult = kind + "|" + code + "|" + System.currentTimeMillis()
        }
    }

    private fun result(title: String, body: String) {
        val nm = getSystemService(NotificationManager::class.java) ?: return
        if (nm.getNotificationChannel(CHANNEL) == null) {
            nm.createNotificationChannel(NotificationChannel(CHANNEL, tr(R.string.ch_wechat_call_result), NotificationManager.IMPORTANCE_DEFAULT))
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
