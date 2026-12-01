package com.wangzan101.mika.voice

import android.content.Context
import android.media.AudioManager
import kotlinx.coroutines.channels.Channel
import java.util.concurrent.atomic.AtomicBoolean

/**
 * App 级唯一的播报器:任务只往这里丢预览/结果,它在一个**专用线程**上做 TTS。
 * 三条约束:
 *  - 预览路径绝不阻塞(没就绪不 wait,先记住最近一次预览);
 *  - TTS 就绪时用「最近一次预览」**补播**(之前丢弃的残句不再丢);
 *  - 通话中不播报,避免和 AI 通话的实时语音互相干扰。
 */
object VoiceNarrator {
    private val channel = Channel<String>(Channel.UNLIMITED)
    private val loopStarted = AtomicBoolean(false)

    @Volatile
    private var appContext: Context? = null

    @Volatile
    private var out: VoiceOutput? = null
    private val warming = AtomicBoolean(false)

    /** 上次初始化失败的时间:失败后 60 秒内不再重试,避免每个预览都阻塞一遍。 */
    @Volatile
    private var failedAt = 0L

    private var active = false
    /** 最近一次完整预览。 */
    private var last = ""
    /** 已经喂给 TTS 的部分(用于算增量和补播)。 */
    private var spoken = ""

    fun install(context: Context) {
        // 诊断期:暂时不初始化/不探测 TTS,用于判断「通话无声」是否由常驻 TTS 引起
        appContext = context.applicationContext
    }

    fun begin() {
        // 诊断期关闭播报
    }

    fun preview(full: String) {
        if (full.isNotEmpty()) channel.trySend("P" + full)
    }

    fun end(answer: String?) {
        channel.trySend("E" + (answer ?: ""))
    }

    /** 立即停掉正在进行的播报(例如马上要开始 AI 通话,避免和通话音频重叠)。 */
    fun stop() {
        channel.trySend("S")
    }

    private fun ensureLoop() {
        if (!loopStarted.compareAndSet(false, true)) return
        val thread = Thread {
            // 先把「哪台引擎能用」探出来(1.2s/台),之后播报直接用已知引擎,首包不再等探测
            runCatching { appContext?.let { VoiceOutput.probe(it) } }
            kotlinx.coroutines.runBlocking {
                for (cmd in channel) {
                    runCatching { handle(cmd) }
                }
            }
        }
        thread.name = "MikaVoiceNarrator"
        thread.isDaemon = true
        thread.start()
    }

    private fun inCall(): Boolean {
        val ctx = appContext ?: return false
        return runCatching {
            val am = ctx.getSystemService(Context.AUDIO_SERVICE) as? AudioManager ?: return false
            am.mode == AudioManager.MODE_IN_CALL || am.mode == AudioManager.MODE_IN_COMMUNICATION
        }.getOrDefault(false)
    }

    private fun ensureOut(): VoiceOutput? {
        out?.let { return it }
        if (System.currentTimeMillis() - failedAt < 60_000L) return null
        val ctx = appContext ?: return null
        if (!warming.compareAndSet(false, true)) return null
        val created = VoiceOutput.obtain(ctx)
        if (created == null) {
            failedAt = System.currentTimeMillis()
            warming.set(false)
            return null
        }
        out = created
        return created
    }

    /** 把 [text] 中还没说过的部分喂进去(前缀一致时算增量,否则整段)。 */
    private fun feedUpTo(t: VoiceOutput, text: String) {
        if (text.isEmpty()) return
        if (spoken.isNotEmpty() && text.startsWith(spoken)) {
            if (text.length > spoken.length) {
                t.feed(text.substring(spoken.length))
                spoken = text
            }
        } else if (text != spoken) {
            t.feed(text)
            spoken = text
        }
    }

    private fun handle(cmd: String) {
        when {
            cmd == "B" -> {
                active = true
                last = ""
                spoken = ""
                if (!inCall()) {
                    // 先把「好，我看一下…」说出去:用户说完话 1-2 秒内就有声,不等模型
                    val t = ensureOut()
                    if (t != null) {
                        val ack = "好，我看一下。"
                        t.feed(ack)
                        spoken = ack
                    }
                }
            }
            cmd.startsWith("P") -> {
                if (!active) return
                last = cmd.substring(1)
                if (inCall()) return
                val t = ensureOut() ?: return // 没就绪:只记住 last,下次就绪时补播
                feedUpTo(t, last)
            }
            cmd == "S" -> {
                active = false
                last = ""
                spoken = ""
                // 通话要开始了:不只是停播报,把 TTS 引擎整个放掉。
                // 常驻的 TextToSpeech 可能占着音频焦点/音频属性,导致通话接起后没有声音。
                out?.stopSpeech()
                out?.close()
                out = null
                warming.set(false)
                com.wangzan101.mika.core.agent.LatencyTrace.mark("tts.stop")
            }
            cmd.startsWith("E") -> {
                if (!active) return
                active = false
                if (inCall()) {
                    last = ""
                    spoken = ""
                    return
                }
                val t = ensureOut()
                if (t != null) {
                    val answer = cmd.substring(1)
                    feedUpTo(t, if (answer.isEmpty()) last else answer)
                    t.finish()
                }
                last = ""
                spoken = ""
            }
        }
    }
}
