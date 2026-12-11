package com.wangzan101.mika.voice

import android.media.AudioAttributes
import android.media.AudioFormat
import android.media.AudioTrack
import android.os.SystemClock
import android.util.Base64
import android.util.Log
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.channels.ReceiveChannel
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withTimeout
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.buildJsonArray
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.intOrNull
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.put
import kotlinx.serialization.json.putJsonObject

/**
 * 面对面语音同传：把「麦克风 → 百炼实时同传 → 字幕/译文语音」串成一条会话。
 *
 * ## 为什么单开一条链路，而不复用 [LiveSpeech]（按住说话）
 *
 * 按住说话是「说一句 → 拿一段最终文字」。同传是**长时间双向**：边说边出、对方说完再翻回来、
 * 中途换方向、断网要自愈。生命周期完全不同，硬塞进 [LiveSpeech] 会把两个场景都搞坏。
 * 但底下那层（[LiveAsrTransport] 的 WebSocket、[PcmRecorder]、[Wav]）是共用的，这里直接拿。
 *
 * ## 三个和识别链路不同的地方
 *
 * 1. **不断句**。断句由服务端的 `speaker_detection` 做，客户端只连续推流。
 *    客户端再写一份 VAD，两份断句会互相打架，译文被切碎。
 * 2. **静音门只决定发不发**（省钱），不决定句子边界；由 [InterpretAudio.Gate] 负责。
 * 3. **播报时要闭嘴**。外放的中文会被自己的麦克风收进去再翻一遍，越滚越大。
 *    所以播报期间照常发包但把样本清零（[echoGate]），而不是停发——停发会让时间轴断开。
 *
 * ## 协议（实测校准，见 docs）
 *
 * 上行：`session.update`（目标语种 / 输出模态 / 16k PCM）→ 连续 `input_audio_buffer.append`（base64 PCM16）
 * 下行：`session.created/updated`、`input_audio_buffer.speech_started`、
 *       `conversation.item.input_audio_transcription.delta`（原文）、`response.text.delta`（译文）、
 *       `response.audio.delta`（24k PCM 译文语音）、`response.audio_transcript.delta`（语音的伴随文本）、
 *       `response.inference_unit_finished`（一个语义单元翻完）
 */
internal class LiveTranslate(
    private val apiKey: () -> String,
    private val targetLang: () -> String,
    private val withAudio: () -> Boolean,
    /** 翻译热词：源词 → 译文。空表就不发。 */
    private val hotwords: () -> Map<String, String> = { emptyMap() },
    /** 指定源语种；空串 = 自动识别。 */
    private val sourceLang: () -> String = { "" },
    /** 实测开关：true 时播报期间不清零上行（验证回声泄漏用）。 */
    private val echoGateOff: () -> Boolean = { false },
    /** 真全双工：播报也照常收音，靠平台 AEC 消掉自己的声音。 */
    private val fullDuplex: () -> Boolean = { false },
    private val appContext: android.content.Context? = null,
    private val onEvent: (Event) -> Unit,
    private val scope: CoroutineScope = CoroutineScope(SupervisorJob() + Dispatchers.IO),
) {

    sealed interface Event {
        /** 阶段变化（连接中/在听/重连/失败）。 */
        data class Phase(val value: String, val detail: String = "") : Event
        /** 实时电平（0..1，相对当前开口门限），UI 画波形/电平条用。 */
        data class Level(val value: Float) : Event
        /** 还在翻的半成品：原文 + 译文。 */
        data class Partial(val source: String, val target: String) : Event
        /** 一个语义单元定稿。[speaker] 是服务端给的说话人编号（null = 这次没给）。 */
        data class Segment(val seq: Int, val source: String, val target: String, val speaker: Int? = null) : Event
        /** 正在播报译文语音（此时上行被清零）。 */
        data class Speaking(val speaking: Boolean) : Event
        data class Failed(val reason: String) : Event
    }

    private var recorder: PcmRecorder? = null
    private var work: Job? = null
    private var player: Player? = null
    private var socket: LiveAsrSocket? = null

    private val gain = InterpretAudio.Gain()
    private val gate = InterpretAudio.Gate()

    private val srcBuf = StringBuilder()
    private val dstBuf = StringBuilder()
    private val altBuf = StringBuilder()
    private var seq = 0
    /** 本次发言的说话人编号（服务端在 speech_started 里给）。 */
    @Volatile private var speaker: Int? = null
    private var lastEventAt = 0L

    @Volatile private var speaking = false
    /** 实测开关：true 时播报期间不清零，用来验证回声泄漏。 */
    private var gateOff = false
    /** 本轮实际是否进入全双工（开关想要 ≠ 真能用）。 */
    @Volatile private var duplexActive = false
    @Volatile private var running = false

    fun start() {
        gateOff = echoGateOff()
        if (gateOff) Log.w(TAG, "回声门已被关闭（实测模式）")
        if (running) return
        running = true
        val duplex = fullDuplex()
        // 想要全双工，但没 AEC 就用不了——宁可退回半双工，也不要让回声漏进转写
        val aecReady = android.media.audiofx.AcousticEchoCanceler.isAvailable()
        val duplexOk = duplex && aecReady && appContext != null && InterpretDuplex.enter(appContext)
        if (duplex && !duplexOk) {
            Log.w(TAG, "全双工不可用（AEC=${aecReady}），退回半双工门")
        }
        duplexActive = duplexOk
        val rec = PcmRecorder(
            streaming = true, unbounded = true,
            source = InterpretDuplex.recordSource(duplexOk),
            aec = duplexOk,
        )
        if (!rec.start()) {
            running = false
            onEvent(Event.Failed("麦克风打不开"))
            return
        }
        recorder = rec
        if (withAudio()) {
            player = Player(
                onSpeaking = { v ->
                    speaking = v
                    onEvent(Event.Speaking(v))
                },
                duplex = { fullDuplex() },
            ).also { it.start() }
        }
        work = scope.launch { runLoop(rec) }
        // 播报结束的判定需要有人定期问一句：写完后 350ms 才敢把上行打开（喇叭里还压着尾音）
        scope.launch {
            while (running) {
                delay(100)
                player?.tick()
            }
        }
    }

    fun stop() {
        InterpretDuplex.exit(appContext)
        running = false
        runCatching { socket?.close() }
        socket = null
        runCatching { player?.release() }
        player = null
        runCatching { recorder?.cancel() }
        recorder = null
        work?.cancel()
        work = null
        onEvent(Event.Phase("idle"))
    }

    // ── 主循环：连接 → 推流 → 断了退避重连 ──────────────────

    private suspend fun runLoop(rec: PcmRecorder) {
        var firstFailureAt = 0L
        var attempt = 0
        while (running && scope.isActive) {
            try {
                onEvent(Event.Phase(if (attempt == 0) "connecting" else "reconnecting"))
                Log.i(TAG, "连接同传 endpoint=$ENDPOINT target=${targetLang()} audio=${withAudio()} attempt=$attempt")
                val s = LiveAsrTransport().connect(
                    url = ENDPOINT,
                    headers = mapOf("Authorization" to "Bearer ${apiKey()}"),
                )
                socket = s
                s.sendText(sessionUpdate())
                // 等下服务端把配置回显（session.created/updated）再推音频
                withTimeout(8_000) { awaitReady(s) }
                onEvent(Event.Phase("listening"))
                Log.i(TAG, "会话就绪 target=${targetLang()} audio=${withAudio()}")
                attempt = 0
                firstFailureAt = 0L
                pump(rec, s) // 正常返回 = 被主动停止
                return
            } catch (e: CancellationException) {
                throw e
            } catch (e: InterpreterAuthError) {
                onEvent(Event.Failed("鉴权失败，请检查百炼 API Key"))
                return
            } catch (e: Exception) {
                if (!running) return
                Log.w(TAG, "同传断开：${e.message}")
                runCatching { socket?.close() }
                socket = null
                if (firstFailureAt == 0L) firstFailureAt = SystemClock.elapsedRealtime()
                // 面对面是分钟级使用，断 7 秒就放弃等于碰一下就废：两分钟内一直退避重试
                if (SystemClock.elapsedRealtime() - firstFailureAt > RETRY_WINDOW_MS) {
                    onEvent(Event.Failed("网络中断太久，已停止"))
                    return
                }
                attempt++
                val backoff = minOf(15_000L, 1_000L shl (attempt - 1).coerceAtMost(4))
                onEvent(Event.Phase("reconnecting", "第 ${attempt} 次"))
                Log.i(TAG, "第 $attempt 次重连，${backoff}ms 后重试")
                delay(backoff)
            }
        }
    }

    private suspend fun awaitReady(s: LiveAsrSocket) {
        while (true) {
            val text = s.incoming.receive()
            val type = typeOf(text)
            when (type) {
                "session.created", "session.updated" -> return
                "error" -> throw InterpreterAuthError(errorMessage(text))
            }
        }
    }

    /** 收发并行：一边推音频、一边收事件。 */
    private suspend fun pump(rec: PcmRecorder, s: LiveAsrSocket) {
        val sender = scope.launch { sendLoop(rec, s) }
        val reader = scope.launch { receiveLoop(s) }
        try {
            withTimeout(Long.MAX_VALUE) { reader.join() }
        } finally {
            sender.cancelAndJoin()
        }
    }

    private suspend fun sendLoop(rec: PcmRecorder, s: LiveAsrSocket) {
        try {
            for (chunk in rec.chunks) {
                if (!running) break
                val gained = gain.process(chunk)
                val d = gate.onBlock(gained, SystemClock.elapsedRealtime())
                onEvent(Event.Level((InterpretAudio.rmsOf(chunk) / gate.openThreshold).toFloat().coerceIn(0f, 1f)))
                when (d) {
                    is InterpretAudio.Gate.Decision.Send -> {
                        // 播报期间把样本清零：照发但不让服务端听见我们自己的喇叭
                        val silence = speaking && !gateOff && !duplexActive
                    val out = if (silence) ShortArray(d.pcm.size) else d.pcm
                        s.sendText(appendAudio(out))
                    }
                    is InterpretAudio.Gate.Decision.Skip -> Unit
                }
            }
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            Log.w(TAG, "上行中断：${e.message}")
        }
    }

    private suspend fun receiveLoop(s: LiveAsrSocket) {
        for (text in s.incoming) {
            lastEventAt = SystemClock.elapsedRealtime()
            val root = runCatching { Json.parseToJsonElement(text).jsonObject }.getOrNull() ?: continue
            val type = root["type"]?.jsonPrimitive?.contentOrNull ?: continue
            when (type) {
                "input_audio_buffer.speech_started" -> {
                    // 说话人分离：每段发言开始时服务端给 speaker_id
                    speaker = root["speaker_id"]?.jsonPrimitive?.intOrNull
                }
                "conversation.item.input_audio_transcription.delta" -> {
                    srcBuf.append(root["delta"]?.jsonPrimitive?.contentOrNull.orEmpty())
                    emitPartial()
                }
                "response.text.delta" -> {
                    dstBuf.append(root["delta"]?.jsonPrimitive?.contentOrNull.orEmpty())
                    emitPartial()
                }
                "response.audio_transcript.delta" -> {
                    // 要语音时 text.delta 可能整个缺席，用语音的伴随文本兜底
                    altBuf.append(root["delta"]?.jsonPrimitive?.contentOrNull.orEmpty())
                    emitPartial()
                }
                "response.audio.delta" -> {
                    val b64 = root["delta"]?.jsonPrimitive?.contentOrNull
                    if (b64 != null) player?.write(b64)
                }
                "response.inference_unit_finished" -> seal()
                "error" -> {
                    Log.w(TAG, "服务端错误：${errorMessage(text)}")
                }
            }
        }
        throw java.io.IOException("同传连接关闭")
    }

    private fun emitPartial() {
        onEvent(Event.Partial(srcBuf.toString().trim(), targetText().trim()))
    }

    private fun targetText(): String =
        dstBuf.toString().ifBlank { altBuf.toString() }

    /** 一个语义单元翻完 → 定稿一段。 */
    private fun seal() {
        val src = srcBuf.toString()
        val dst = targetText()
        srcBuf.setLength(0)
        dstBuf.setLength(0)
        altBuf.setLength(0)
        if (src.isBlank() && dst.isBlank()) return
        Log.i(TAG, "封段 #$seq src=${src.trim().take(60)} dst=${dst.trim().take(60)}")
        onEvent(Event.Segment(seq++, src.trim(), dst.trim(), speaker))
        onEvent(Event.Partial("", ""))
    }

    // ── 协议 ─────────────────────────────────────────────

    private fun sessionUpdate() = buildJsonObject {
        put("type", "session.update")
        putJsonObject("session") {
            val src = sourceLang()
            if (src.isNotBlank()) {
                // 3.8 的 ASR 常开；language 就是"翻译源语种"，不填则自动识别
                putJsonObject("input_audio_transcription") { put("language", src) }
            }
            putJsonObject("translation") {
                put("language", targetLang())
                val words = hotwords()
                if (words.isNotEmpty()) {
                    putJsonObject("corpus") {
                        putJsonObject("phrases") { words.forEach { (k, v) -> put(k, v) } }
                    }
                }
            }
            put(
                "output_modalities",
                buildJsonArray {
                    add(kotlinx.serialization.json.JsonPrimitive("text"))
                    if (withAudio()) add(kotlinx.serialization.json.JsonPrimitive("audio"))
                },
            )
            put("input_modalities", buildJsonArray { add(kotlinx.serialization.json.JsonPrimitive("audio")) })
            putJsonObject("audio") {
                putJsonObject("input") {
                    putJsonObject("format") { put("type", "pcm16"); put("sample_rate", Wav.RATE) }
                }
            }
        }
    }.toString()

    private fun appendAudio(pcm: ShortArray): String {
        val bytes = pcmBytes(pcm)
        val b64 = Base64.encodeToString(bytes, Base64.NO_WRAP)
        return buildJsonObject {
            put("type", "input_audio_buffer.append")
            put("audio", b64)
        }.toString()
    }

    /** PCM16 小端字节化（协议要 base64 的字节流，不是裸 short）。 */
    private fun pcmBytes(pcm: ShortArray): ByteArray {
        val out = ByteArray(pcm.size * 2)
        var i = 0
        while (i < pcm.size) {
            val v = pcm[i].toInt()
            out[i * 2] = (v and 0xFF).toByte()
            out[i * 2 + 1] = ((v shr 8) and 0xFF).toByte()
            i++
        }
        return out
    }

    private fun typeOf(text: String): String =
        runCatching { Json.parseToJsonElement(text).jsonObject["type"]?.jsonPrimitive?.contentOrNull }
            .getOrNull().orEmpty()

    private fun errorMessage(text: String): String = runCatching {
        val root = Json.parseToJsonElement(text).jsonObject
        val e = root["error"] as? JsonObject
        e?.get("message")?.jsonPrimitive?.contentOrNull ?: "对话服务报错"
    }.getOrDefault("对话服务报错")

    private class InterpreterAuthError(message: String) : Exception(message)

    // ── 译文语音播放（24kHz / 单声道 / PCM16）─────────────

    private class Player(
        private val onSpeaking: (Boolean) -> Unit,
        private val duplex: () -> Boolean,
    ) {
        private var track: AudioTrack? = null
        @Volatile private var released = false
        @Volatile private var speaking = false
        @Volatile private var lastWriteAt = 0L
        private var watchdog: Job? = null

        fun start(): Boolean {
            val min = AudioTrack.getMinBufferSize(
                OUTPUT_RATE, AudioFormat.CHANNEL_OUT_MONO, AudioFormat.ENCODING_PCM_16BIT,
            )
            if (min <= 0) return false
            val t = runCatching {
                AudioTrack.Builder()
                    .setAudioAttributes(InterpretDuplex.playbackAttributes(duplex()))
                    .setAudioFormat(
                        AudioFormat.Builder()
                            .setEncoding(AudioFormat.ENCODING_PCM_16BIT)
                            .setSampleRate(OUTPUT_RATE)
                            .setChannelMask(AudioFormat.CHANNEL_OUT_MONO)
                            .build(),
                    )
                    .setBufferSizeInBytes(maxOf(min * 2, OUTPUT_RATE / 2))
                    .setTransferMode(AudioTrack.MODE_STREAM)
                    .build()
            }.getOrNull() ?: return false
            if (t.state != AudioTrack.STATE_INITIALIZED) { t.release(); return false }
            t.play()
            track = t
            return true
        }

        fun write(b64: String) {
            val t = track ?: return
            if (released) return
            val pcm = runCatching { Base64.decode(b64, Base64.DEFAULT) }.getOrNull() ?: return
            lastWriteAt = SystemClock.elapsedRealtime()
            markSpeaking(true)
            runCatching { t.write(pcm, 0, pcm.size) }
        }

        /** 由外部按 100ms 调，判断"播报是否结束"。 */
        fun tick() {
            if (speaking && SystemClock.elapsedRealtime() - lastWriteAt > TAIL_MS) markSpeaking(false)
        }

        private fun markSpeaking(v: Boolean) {
            if (speaking == v) return
            speaking = v
            Log.i(TAG, if (v) "回声门：关上行（开始播报）" else "回声门：开上行（播报结束）")
            runCatching { onSpeaking(v) }
        }

        fun release() {
            released = true
            markSpeaking(false)
            runCatching { track?.stop() }
            runCatching { track?.release() }
            track = null
        }
    }

    companion object {
        private const val TAG = "MIKA-INTERP"

        /** 实测：通用端点即可用，不必带业务空间。 */
        const val ENDPOINT =
            "wss://dashscope.aliyuncs.com/api-ws/v1/realtime?model=qwen3.8-livetranslate-flash-realtime"

        /** 下行固定 24kHz（上行是 16k）：按 16k 播会变调。 */
        private const val OUTPUT_RATE = 24_000
        private const val TAIL_MS = 350L
        private const val RETRY_WINDOW_MS = 120_000L
    }
}
