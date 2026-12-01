package com.wangzan101.mika.voice

import android.content.Context
import android.os.Handler
import android.os.Looper
import android.speech.tts.TextToSpeech
import java.util.concurrent.atomic.AtomicBoolean

/** 回答的流式播报:模型边吐字边按句合成,不等整段(当前未接线,见 TaskRun 注释)。 */
class SpokenReply(context: Context) {
    private var tts: TextToSpeech? = null
    private val ready = AtomicBoolean(false)
    private val waiting = ArrayDeque<String>()
    private val main = Handler(Looper.getMainLooper())
    private val buffer = StringBuilder()
    private var spokenChars = 0
    private var spoke = false

    init {
        Thread {
            runCatching {
                tts = TextToSpeech(context.applicationContext) { status ->
                    if (status == TextToSpeech.SUCCESS) {
                        ready.set(true)
                        main.post { while (waiting.isNotEmpty()) speakNow(waiting.removeFirst()) }
                    }
                }
            }
        }.start()
    }

    fun feed(delta: String) {
        if (delta.isEmpty()) return
        val text = buffer.toString() + delta
        buffer.setLength(0)
        var start = 0
        var i = 0
        while (i < text.length) {
            val c = text[i]
            if (c == '。' || c == '！' || c == '？' || c == '!' || c == '?' || c == '\n') {
                val sentence = text.substring(start, i + 1).trim()
                if (sentence.isNotEmpty()) say(sentence)
                start = i + 1
            }
            i++
        }
        if (start < text.length) buffer.append(text, start, text.length)
    }

    fun finish() {
        val rest = buffer.toString().trim()
        buffer.setLength(0)
        if (rest.isNotEmpty()) say(rest)
    }

    fun close() {
        main.post { runCatching { tts?.stop() }; runCatching { tts?.shutdown() }; tts = null }
    }

    private fun say(sentence: String) {
        if (spokenChars >= 400) return
        spokenChars += sentence.length
        if (!ready.get()) { waiting.addLast(sentence); return }
        main.post { speakNow(sentence) }
    }

    private fun speakNow(sentence: String) {
        val t = tts ?: return
        if (!spoke) { spoke = true; com.wangzan101.mika.core.agent.LatencyTrace.markOnce("tts.first") }
        runCatching { t.speak(sentence, TextToSpeech.QUEUE_ADD, null, "reply-" + System.nanoTime()) }
    }
}
