package com.wangzan101.mika.voice

import android.content.Context
import android.speech.tts.TextToSpeech
import com.wangzan101.mika.core.agent.LatencyTrace
import java.util.Locale
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit

/** 回答的流式播报(2.76 原样实现:调用方放 IO 线程,按引擎回退逐个等初始化)。 */
class VoiceOutput(context: Context) {
    private val app: android.app.Application = context.applicationContext as android.app.Application
    private var tts: TextToSpeech? = null
    private var spoke = false
    private val rest = StringBuilder()

    fun start(): Boolean {
        // 预探测过的引擎排最前:首包不用再逐个试
        val order = buildList {
            preferred?.let { add(it) }
            addAll(ENGINES.filter { it != preferred })
        }
        for (engine in order) {
            val ready = CountDownLatch(1)
            var ok = false
            val created = runCatching {
                if (engine == null) {
                    TextToSpeech(app) { status -> ok = status == TextToSpeech.SUCCESS; ready.countDown() }
                } else {
                    TextToSpeech(app, { status -> ok = status == TextToSpeech.SUCCESS; ready.countDown() }, engine)
                }
            }.getOrNull() ?: continue
            // 每台引擎最多等 2 秒:等不到的换下一个,别让首包被初始化拖住
            if (!ready.await(2, TimeUnit.SECONDS) || !ok) {
                runCatching { created.shutdown() }
                continue
            }
            val lang = runCatching { created.setLanguage(Locale.SIMPLIFIED_CHINESE) }.getOrDefault(TextToSpeech.LANG_NOT_SUPPORTED)
            if (lang == TextToSpeech.LANG_MISSING_DATA || lang == TextToSpeech.LANG_NOT_SUPPORTED) {
                runCatching { created.shutdown() }
                continue
            }
            tts = created
            return true
        }
        return false
    }

    fun feed(delta: String) {
        if (delta.isEmpty()) return
        val (sentences, left) = SentenceSplitter.split(rest.toString() + delta)
        rest.setLength(0)
        rest.append(left)
        sentences.forEach { speak(it) }
    }

    fun finish() {
        val left = rest.toString().trim()
        rest.setLength(0)
        if (left.isNotEmpty()) speak(left)
    }

    /** 把已初始化好的引擎挂到这个实例上(预探测用,避免再 init 一次)。 */
    internal fun adopt(t: TextToSpeech) {
        tts = t
    }

    /** 只停下当前合成,不释放引擎(下次播报不用重新初始化)。 */
    fun stopSpeech() {
        runCatching { tts?.stop() }
    }

    fun close() {
        runCatching { tts?.stop() }
        runCatching { tts?.shutdown() }
        tts = null
    }

    private fun speak(text: String) {
        val t = tts ?: return
        if (!spoke) {
            spoke = true
            LatencyTrace.markOnce("tts.first")
        }
        runCatching { t.speak(text, TextToSpeech.QUEUE_ADD, null, "reply-" + System.nanoTime()) }
    }

    companion object {
        /** 这台是荣耀机:系统默认(通常是荣耀/讯飞)先试,再显式荣耀,最后讯飞。 */
    private val ENGINES = listOf(
        null,
        "com.hihonor.magicvoice",
        "com.huawei.hiai",
        "com.huawei.hms.tts",
        "com.iflytek.speechsuite",
    )

        /** 启动预探测的结果;null = 系统默认引擎。 */
        @Volatile
        private var preferred: String? = null
        private var preferredKnown = false

        /** 预探测时已经初始化好的实例:直接用,不再重新 init(这是首包的关键)。 */
        @Volatile
        private var ready: VoiceOutput? = null

        /** 拿一个可用的播报器:优先用预探测留下的实例。 */
        fun obtain(context: Context): VoiceOutput? {
            ready?.let { return it }
            val created = VoiceOutput(context)
            if (!created.start()) {
                created.close()
                return null
            }
            ready = created
            return created
        }

        /**
         * 启动时在后台探一次「哪台引擎能初始化」,结果缓存到 [preferred]。
         * 之后第一次播报直接用已知能用的引擎,不再付 2s×n 的探测代价。
         */
        fun probe(context: Context) {
            if (preferredKnown) return
            val app = context.applicationContext
            for (engine in ENGINES) {
                val latch = CountDownLatch(1)
                var ok = false
                val created = runCatching {
                    if (engine == null) {
                        TextToSpeech(app) { status -> ok = status == TextToSpeech.SUCCESS; latch.countDown() }
                    } else {
                        TextToSpeech(app, { status -> ok = status == TextToSpeech.SUCCESS; latch.countDown() }, engine)
                    }
                }.getOrNull() ?: continue
                val isReady = latch.await(1_200, TimeUnit.MILLISECONDS) && ok
                var usable = false
                if (isReady) {
                    val lang = runCatching { created.setLanguage(Locale.SIMPLIFIED_CHINESE) }.getOrDefault(TextToSpeech.LANG_NOT_SUPPORTED)
                    usable = lang != TextToSpeech.LANG_MISSING_DATA && lang != TextToSpeech.LANG_NOT_SUPPORTED
                }
                runCatching { created.shutdown() }
                if (usable) {
                    preferred = engine
                    preferredKnown = true
                    // 不 shutdown:把这个已经能用的实例留给第一次播报
                    ready = VoiceOutput(app).also { it.adopt(created) }
                    logProbe(app, "engine=" + (engine ?: "default"))
                    return
                }
            }
            preferredKnown = true
            logProbe(app, "engine=none")
        }

        private fun logProbe(ctx: Context, line: String) {
            runCatching {
                val dir = ctx.getExternalFilesDir(null) ?: ctx.filesDir
                java.io.File(dir, "voice-probe.log").appendText(System.currentTimeMillis().toString() + " " + line + "\n")
            }
        }
    }
}
