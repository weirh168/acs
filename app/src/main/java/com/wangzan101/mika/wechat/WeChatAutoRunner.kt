package com.wangzan101.mika.wechat

import android.content.Context
import android.media.AudioManager
import com.wangzan101.mika.core.agent.LatencyTrace
import com.wangzan101.mika.voice.VoiceOutput

/** 自动代接:直接在无障碍进程里跑(不起后台 Service,绕开 Android 14 的后台启动限制)。 */
object WeChatAutoRunner {
    @Volatile private var running = false
    private const val SCRIPT = "您好，我是 AI 助手，这通电话会被记录。机主现在不方便接听，您方便说一句要办的事吗？我会转达。"

    fun start(ctx: Context, title: String, text: String) {
        if (running) {
            log(ctx, "runner busy, skip")
            return
        }
        running = true
        log(ctx, "runner start title=" + title + " text=" + text)
        Thread {
            try {
                runSession(ctx, title, text)
            } catch (e: Throwable) {
                log(ctx, "runner error " + e.javaClass.simpleName + ":" + e.message)
            } finally {
                running = false
            }
        }.start()
    }

    private fun runSession(context: Context, title: String, text: String) {
        LatencyTrace.mark("wechat.armed")
        runCatching { WeChatLaunch.send() }
        Thread.sleep(900)
        val answer = WeChatAnswerer.answer(context)
        if (!answer.ok) {
            log(context, "answer failed code=" + answer.code + " " + answer.detail)
            return
        }
        log(context, "answered")
        LatencyTrace.mark("wechat.answered")
        runCatching { context.getSystemService(AudioManager::class.java)?.isSpeakerphoneOn = true }
        val out = VoiceOutput(context)
        val ok = runCatching { out.start() }.getOrDefault(false)
        if (ok) {
            out.feed(SCRIPT)
            out.finish()
            Thread.sleep(((SCRIPT.length / 5) * 1000L).coerceIn(1500L, 8000L))
            runCatching { out.close() }
        }
        log(context, "spoke=" + ok)
        LatencyTrace.mark("wechat.spoke")
    }

    fun log(context: Context, line: String) {
        runCatching {
            val dir = context.getExternalFilesDir(null) ?: context.filesDir
            java.io.File(dir, "wechat-call.log").appendText(System.currentTimeMillis().toString() + " " + line + "\n")
        }
    }
}
