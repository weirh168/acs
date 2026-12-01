package com.wangzan101.mika.wechat

import android.content.Context
import android.media.AudioManager
import com.wangzan101.mika.core.agent.LatencyTrace

/** 自动代接:直接在无障碍进程里跑(不起后台 Service,绕开 Android 14 的后台启动限制)。 */
object WeChatAutoRunner {
    @Volatile private var running = false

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
        val am = context.getSystemService(AudioManager::class.java)
        log(context, "answer try mode=" + am?.mode)
        val answer = WeChatAnswerer.answer(context)
        if (!answer.ok) {
            log(context, "answer failed code=" + answer.code + " " + answer.detail)
            return
        }
        log(context, "answered mode=" + am?.mode)
        LatencyTrace.mark("wechat.answered")
        val ok = WeChatGreeting.speak(context, WeChatGreeting.TEXT)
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
