package com.wangzan101.mika.voice

import android.media.MediaPlayer
import android.util.Log
import java.io.File
import java.util.UUID
import java.util.concurrent.Executors
import java.util.concurrent.atomic.AtomicBoolean
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import okhttp3.FormBody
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
 * CosyVoice（百炼的语音合成）有方言音色，所以这里单独接一条合成链路：
 *
 * ```
 * 同传出译文文字 ──▶ CosyVoice 合成（方言音色）──▶ MediaPlayer 播
 * ```
 *
 * 用法上必须二选一：走方言配音时**关掉同传自带的译文语音**，否则两路声音打架。
 *
 * ## 协议（实测跑通）
 *
 * `wss://dashscope.aliyuncs.com/api-ws/v1/inference`
 * `run-task` → `continue-task`（文本）→ `finish-task` → 收二进制音频帧（mp3）。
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
            "longxiaochun_v3" to "龙小淳 · 普通话女",
        )
    }

    private val http = OkHttpClient.Builder().build()
    private val io = Executors.newSingleThreadExecutor()
    private var player: MediaPlayer? = null
    private val busy = AtomicBoolean(false)

    /** 合成并播放一句；前一句没播完就丢掉这句，避免越说越落后。 */
    fun speak(text: String) {
        if (text.isBlank()) return
        if (!busy.compareAndSet(false, true)) {
            Log.i(TAG, "方言配音：上一句还在播，跳过这句")
            return
        }
        io.execute {
            try {
                val bytes = kotlinx.coroutines.runBlocking { synth(text) }
                if (bytes.isEmpty()) {
                    Log.w(TAG, "方言配音：合成回来是空的")
                    return@execute
                }
                Log.i(TAG, "方言配音：合成成功 ${bytes.size} 字节，音色=${voice()}")
                val f = File.createTempFile("tts-", ".mp3")
                f.writeBytes(bytes)
                play(f)
            } catch (e: Exception) {
                Log.w(TAG, "方言配音失败：${e.message}")
            } finally {
                busy.set(false)
            }
        }
    }

    fun stop() {
        runCatching { player?.stop() }
        runCatching { player?.release() }
        player = null
    }

    private fun play(file: File) {
        with(MediaPlayer()) {
            runCatching {
                // 全双工时这条也得走通话路径，否则它不在 AEC 的参考信号里，等于白念
                runCatching {
                    setAudioAttributes(InterpretDuplex.playbackAttributes(InterpretDuplex.on))
                }
                setDataSource(file.absolutePath)
                setOnCompletionListener {
                    it.release()
                    player = null
                    file.delete()
                }
                setOnPreparedListener { Log.i("MIKA-INTERP", "方言配音：开始播放") }
                prepare()
                start()
                player = this
            }.onFailure {
                release()
                file.delete()
            }
        }
    }

    /** 一次合成：拿完整 mp3 字节。 */
    private suspend fun synth(text: String): ByteArray = withContext(Dispatchers.IO) {
        val key = apiKey()
        if (key.isBlank()) return@withContext ByteArray(0)
        val out = java.io.ByteArrayOutputStream()
        val done = java.util.concurrent.CountDownLatch(1)
        val finished = java.util.concurrent.atomic.AtomicBoolean(false)
        val taskId = UUID.randomUUID().toString()
        // 少这个头就是 401：WebSocket 不会替你带鉴权
        val req = Request.Builder()
            .url(URL)
            .header("Authorization", "bearer $key")
            .build()
        val ws = http.newWebSocket(req, object : WebSocketListener() {
            override fun onOpen(webSocket: WebSocket, response: Response) {
                webSocket.send(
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
                                put("format", "mp3")
                                put("sample_rate", 24000)
                            })
                            put("input", JSONObject())
                        })
                    }.toString(),
                )
            }

            override fun onMessage(webSocket: WebSocket, text: String) {
                val ev = runCatching {
                    JSONObject(text).optJSONObject("header")?.optString("event").orEmpty()
                }.getOrDefault("")
                when (ev) {
                    "task-started" -> {
                        webSocket.send(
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
                        webSocket.send(
                            JSONObject().apply {
                                put("header", JSONObject().apply {
                                    put("action", "finish-task")
                                    put("task_id", taskId)
                                    put("streaming", "duplex")
                                })
                                put("payload", JSONObject().apply { put("input", JSONObject()) })
                            }.toString(),
                        )
                    }
                    "task-finished" -> {
                        finished.set(true)
                        done.countDown()
                        webSocket.close(1000, null)
                    }
                    "task-failed" -> {
                        finished.set(true)
                        Log.w(TAG, "方言配音任务失败：$text")
                        done.countDown()
                        webSocket.close(1000, null)
                    }
                }
            }

            override fun onMessage(webSocket: WebSocket, bytes: ByteString) {
                out.write(bytes.toByteArray())
            }

            override fun onFailure(webSocket: WebSocket, t: Throwable, response: Response?) {
                // 任务已经收尾后我们自己 close，会走到这里报 "Socket is closed"，那不是错
                if (!finished.get()) Log.w(TAG, "方言配音连接失败：${t.message}")
                done.countDown()
            }
        })
        done.await(20, java.util.concurrent.TimeUnit.SECONDS)
        runCatching { ws.cancel() }
        out.toByteArray()
    }
}
