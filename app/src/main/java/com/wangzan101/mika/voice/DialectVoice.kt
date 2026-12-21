package com.wangzan101.mika.voice

import android.media.AudioAttributes
import android.media.AudioFormat
import android.media.AudioTrack
import android.util.Log
import java.util.UUID
import java.util.concurrent.CountDownLatch
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit
import kotlinx.coroutines.runBlocking
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.Response
import okhttp3.WebSocket
import okhttp3.WebSocketListener
import okio.ByteString
import org.json.JSONObject

/**
 * 方言配音：把译文交给 CosyVoice 合成成方言音色再播。
 *
 * ## 为什么是第二个服务
 *
 * 实时同传只出 29 种语言的译文语音，四川话/粤语这类方言音色做不到。
 * CosyVoice（百炼的语音合成）有方言音色，所以这里单独接一条合成链路。
 *
 * ## 延迟是怎么降下来的（第一版慢半拍，这里改了三处）
 *
 * 第一版每句都「新建 WebSocket + TLS 握手 → 等整句合成完 → 写 mp3 文件 → MediaPlayer 解码再播」，
 * 一句从封段到出声 1 秒往上。慢的不是模型，是这三段等待：
 *
 * | 改之前 | 改之后 | 省掉的 |
 * | --- | --- | --- |
 * | 每句新建 WS（含 TLS） | **连接复用**，一句话一个 task | 200~600 ms |
 * | 等 `task-finished` 收完整个 mp3 | **边收边播**，首包就出声 | 整句合成时长差 |
 * | mp3 落盘 + MediaPlayer 解码 | **pcm 直写 AudioTrack** | 50~150 ms |
 *
 * 另外把「上一句还在播就丢掉这句」换成**短队列**：宁可晚半句，也不要漏句。
 *
 * ## 协议（实测跑通）
 *
 * `wss://dashscope.aliyuncs.com/api-ws/v1/inference`
 * 一条连接上可以连续开多个任务：
 * `run-task` → `task-started` → `continue-task`（文本）→ `finish-task` → 二进制音频帧 → `task-finished`
 */
internal class DialectVoice(
    private val apiKey: () -> String,
    private val voice: () -> String,
    private val onState: (String) -> Unit = {},
) {

    companion object {
        private const val TAG = "MIKA-INTERP"
        private const val URL = "wss://dashscope.aliyuncs.com/api-ws/v1/inference"
        // 方言音色在 v3 上更全（粤语、多方言只有 v3 有）；v3-flash 便宜且够快
        private const val MODEL = "cosyvoice-v3-flash"
        private const val RATE = 24000

        /** 待播队列上限：超过就丢最旧的（落后太多比漏一句更难受）。 */
        private const val MAX_QUEUE = 3

        /**
         * 方言音色（名字来自百炼官方音色列表，v3 家族上实测都能出声）。
         *
         * 一个音色只说一种方言；[longanhuan_v3] 是"多方言"音色，
         * 能覆盖普通话、四川话、东北话、河南话、湖南话、陕西话、山东话、安徽话、广东话。
         *
         * 名字写错会在合成时报 `Engine return error code: 418`（不会静默回落），
         * 设置页允许自己填，方便跟控制台对齐。
         */
        val KNOWN = listOf(
            "longanhuan_v3" to "龙安欢 · 四川/东北/陕西等多方言",
            "longjiayi_v3" to "龙嘉怡 · 粤语女",
            "longanyue_v3" to "龙安粤 · 粤语男",
            "longlaotie_v3" to "龙老铁 · 东北话男",
            "longshange_v3" to "龙陕哥 · 陕西话男",
            "longanmin_v3" to "龙安闽 · 闽南话女",
            "longxiaochun_v3" to "龙小春 · 普通话女",
        )
    }

    private val http = OkHttpClient.Builder()
        .pingInterval(20, TimeUnit.SECONDS) // 空闲连接别被中间设备掐掉，掐了又要重连
        .build()
    private val io = Executors.newSingleThreadExecutor()

    @Volatile private var ws: WebSocket? = null
    @Volatile private var connectLatch = CountDownLatch(1)

    /** 当前这一个任务的回调（连接复用后靠它把音频帧分给对应任务）。 */
    @Volatile private var active: Task? = null

    private val queue = ArrayDeque<String>()
    private var pumping = false

    private var track: AudioTrack? = null
    private var pcmFormat = true // pcm 播放；万一服务端不认这个格式会自动退回 mp3

    /** 合成并播放一句。前一句没播完就排队，最多排 3 句。 */
    fun speak(text: String) {
        if (text.isBlank()) return
        synchronized(queue) {
            if (queue.size >= MAX_QUEUE) {
                val dropped = queue.removeFirst()
                Log.w(TAG, "方言配音：排队超限，丢掉最早一句「${dropped.take(12)}」")
            }
            queue.addLast(text)
            if (pumping) return
            pumping = true
        }
        io.execute { pump() }
    }

    private fun pump() {
        while (true) {
            val next = synchronized(queue) { queue.removeFirstOrNull() } ?: break
            runCatching { speakOne(next) }
                .onFailure { Log.w(TAG, "方言配音失败：${it.message}") }
        }
        // 收尾要在锁里判：刚判空的同时又进来一句，就得自己接着干，
        // 否则那句会一直躺在队列里没人取（第一版就这么丢过句子）
        val again = synchronized(queue) {
            if (queue.isEmpty()) {
                pumping = false
                false
            } else {
                true
            }
        }
        if (again) pump()
    }

    fun stop() {
        synchronized(queue) { queue.clear() }
        active?.cancel()
        active = null
        runCatching { ws?.close(1000, null) }
        ws = null
        runCatching { track?.pause(); track?.flush(); track?.release() }
        track = null
    }

    // ---------------------------------------------------------------- 合成

    private fun speakOne(text: String) {
        val started = System.currentTimeMillis()
        if (!ensureConnected()) return

        val taskId = UUID.randomUUID().toString()
        val task = Task()
        active = task
        try {
            task.send(
                JSONObject().apply {
                    put("header", JSONObject().apply {
                        put("action", "run-task")
                        put("task_id", taskId)
                        put("streaming", "duplex")
                    })
                    put("payload", JSONObject().apply {
                        put("task_group", "audio")
                        put("task", "tts")
                        put("function", "SpeechSynthesizer")
                        put("model", MODEL)
                        put("parameters", JSONObject().apply {
                            put("text_type", "PlainText")
                            put("voice", voice())
                            put("format", if (pcmFormat) "pcm" else "mp3")
                            put("sample_rate", RATE)
                        })
                        put("input", JSONObject())
                    })
                }.toString(),
            )
            if (!task.awaitStarted(4000)) {
                Log.w(TAG, "方言配音：task-started 超时")
                return
            }
            task.markStart(started)
            task.send(
                JSONObject().apply {
                    put("header", JSONObject().apply {
                        put("action", "continue-task")
                        put("task_id", taskId)
                        put("streaming", "duplex")
                    })
                    put("payload", JSONObject().apply {
                        put("input", JSONObject().apply { put("text", text) })
                    })
                }.toString(),
            )
            task.send(
                JSONObject().apply {
                    put("header", JSONObject().apply {
                        put("action", "finish-task")
                        put("task_id", taskId)
                        put("streaming", "duplex")
                    })
                    put("payload", JSONObject().apply { put("input", JSONObject()) })
                }.toString(),
            )
            task.awaitFinished(30000)
            Log.i(TAG, "方言配音：首包 ${task.firstByteMs} ms，全句 ${System.currentTimeMillis() - started} ms，音色=${voice()}")
        } finally {
            active = null
        }
    }

    /** 连接复用：有活着的就留着，没有才连。 */
    private fun ensureConnected(): Boolean {
        if (ws != null) return true
        connectLatch = CountDownLatch(1) // 断线重连要换一把新的锁
        val key = apiKey()
        if (key.isBlank()) return false

        // 少这个头就是 401：WebSocket 不会替你带鉴权
        val req = Request.Builder().url(URL).header("Authorization", "bearer $key").build()
        val fresh = http.newWebSocket(req, listener)
        ws = fresh
        // 首次连接要等 TLS + 握手，之后都走复用
        val ok = runCatching { connectLatch.await(8, TimeUnit.SECONDS) }.getOrDefault(false)
        if (!ok) Log.w(TAG, "方言配音：连接超时")
        return ok
    }

    private val listener = object : WebSocketListener() {
        override fun onOpen(webSocket: WebSocket, response: Response) {
            Log.i(TAG, "方言配音：连接就绪（后续复用它）")
            ws = webSocket
            connectLatch.countDown() // 不放锁，等连接的人会白等 8 秒（第一版就漏了这一行）
        }

        override fun onMessage(webSocket: WebSocket, text: String) {
            val ev = runCatching {
                JSONObject(text).optJSONObject("header")?.optString("event").orEmpty()
            }.getOrDefault("")
            when (ev) {
                "task-started" -> active?.onStarted()
                "task-finished" -> active?.onFinished()
                "task-failed" -> {
                    val code = runCatching {
                        JSONObject(text).optJSONObject("header")?.optString("error_code").orEmpty()
                    }.getOrDefault("")
                    Log.w(TAG, "方言配音任务失败($code)：$text")
                    // 不认 pcm 就退回 mp3，下一条自动换格式
                    if (pcmFormat && (code == "InvalidParameter" || text.contains("format"))) {
                        pcmFormat = false
                        Log.w(TAG, "方言配音：pcm 不被接受，退回 mp3")
                    }
                    active?.onFinished()
                }
            }
        }

        override fun onMessage(webSocket: WebSocket, bytes: ByteString) {
            active?.onAudio(bytes.toByteArray())
        }

        override fun onFailure(webSocket: WebSocket, t: Throwable, response: Response?) {
            if (ws === webSocket) {
                Log.w(TAG, "方言配音连接断开：${t.message}")
                ws = null
                connectLatch.countDown() // 让等待方别干等
            }
        }
    }

    // ---------------------------------------------------------------- 播放

    /**
     * pcm 直写 AudioTrack：收到多少播多少，不等整句。
     * 全双工时走通话路径，否则它不在 AEC 的参考信号里，等于白念。
     */
    private fun writePcm(bytes: ByteArray) {
        if (!pcmFormat) return
        var t = track
        if (t == null) {
            val min = AudioTrack.getMinBufferSize(RATE, AudioFormat.CHANNEL_OUT_MONO, AudioFormat.ENCODING_PCM_16BIT)
            t = runCatching {
                AudioTrack.Builder()
                    .setAudioAttributes(
                        InterpretDuplex.playbackAttributes(InterpretDuplex.on),
                    )
                    .setAudioFormat(
                        AudioFormat.Builder()
                            .setEncoding(AudioFormat.ENCODING_PCM_16BIT)
                            .setSampleRate(RATE)
                            .setChannelMask(AudioFormat.CHANNEL_OUT_MONO)
                            .build(),
                    )
                    .setBufferSizeInBytes(maxOf(min, RATE / 2))
                    .setTransferMode(AudioTrack.MODE_STREAM)
                    .build()
                    .also { it.play() }
            }.getOrNull()
            track = t
        }
        t?.let { runCatching { it.write(bytes, 0, bytes.size) } }
    }

    /** 一个合成任务的簿记：等开始、等结束、记首包时刻。 */
    private inner class Task {
        private val started = CountDownLatch(1)
        private val finished = CountDownLatch(1)
        @Volatile private var t0 = 0L
        @Volatile var firstByteMs = -1L
            private set
        private var mp3 = java.io.ByteArrayOutputStream()

        fun send(payload: String) {
            ws?.send(payload)
        }

        fun onStarted() = started.countDown()

        fun markStart(startedAt: Long) {
            t0 = startedAt
        }

        fun onAudio(bytes: ByteArray) {
            if (firstByteMs < 0 && t0 > 0) firstByteMs = System.currentTimeMillis() - t0
            if (pcmFormat) {
                writePcm(bytes)
            } else {
                mp3.write(bytes) // 退回 mp3 时先攒着，收完再解码播
            }
        }

        fun onFinished() {
            if (!pcmFormat && mp3.size() > 0) {
                playMp3(mp3.toByteArray())
                mp3 = java.io.ByteArrayOutputStream()
            }
            finished.countDown()
        }

        fun awaitStarted(ms: Long) = runCatching { started.await(ms, TimeUnit.MILLISECONDS) }.getOrDefault(false)

        fun awaitFinished(ms: Long) = runCatching { finished.await(ms, TimeUnit.MILLISECONDS) }.getOrDefault(false)

        fun cancel() {
            started.countDown()
            finished.countDown()
        }
    }

    /** 兜底：服务端只给 mp3 时还是走 MediaPlayer（慢一点，但能出声）。 */
    private fun playMp3(bytes: ByteArray) {
        runCatching {
            val f = java.io.File.createTempFile("tts-", ".mp3")
            f.writeBytes(bytes)
            val p = android.media.MediaPlayer()
            p.setAudioAttributes(InterpretDuplex.playbackAttributes(InterpretDuplex.on))
            p.setDataSource(f.absolutePath)
            p.setOnCompletionListener { it.release(); f.delete() }
            p.prepare()
            p.start()
        }.onFailure { Log.w(TAG, "方言配音：mp3 兜底播放失败 ${it.message}") }
    }
}
