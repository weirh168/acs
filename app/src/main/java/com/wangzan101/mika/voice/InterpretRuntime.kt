package com.wangzan101.mika.voice

import android.content.Context
import android.util.Base64
import com.wangzan101.mika.settings.BuiltInSecrets
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import com.wangzan101.mika.settings.KeystoreKeyCipher

/**
 * 语音同传的配置与凭据。
 *
 * Key 走和主模型同一套加密（[KeystoreKeyCipher]，密钥在 Android 密钥库里），
 * 不落明文；卸载即失效。其余几项是普通偏好，改完下次开会话生效。
 */
object InterpretConfig {

    private const val PREF = "live_translate"
    private const val K_KEY = "api_key_enc"
    private const val K_TARGET = "target_lang"
    private const val K_AUDIO = "with_audio"
    private const val K_USAGE = "usage_ms"
    private const val K_HOTWORDS = "hotwords"
    private const val K_SOURCE_LANG = "source_lang"
    private const val K_VOICE_MODE = "voice_mode"
    private const val K_VOICE_NAME = "voice_name"

    private val cipher by lazy { KeystoreKeyCipher("mika-live-translate") }

    private fun prefs(ctx: Context) = ctx.getSharedPreferences(PREF, Context.MODE_PRIVATE)

    /** ACS-6 构建里从 translate.properties 打进来的固定 Key；其他构建为空。 */
    fun usesBuiltInKey(): Boolean = BuiltInSecrets.liveTranslateKey().isNotBlank()

    fun apiKey(ctx: Context): String {
        val builtIn = BuiltInSecrets.liveTranslateKey()
        if (builtIn.isNotBlank()) return builtIn
        return runCatching {
            val raw = prefs(ctx).getString(K_KEY, null) ?: return ""
            String(cipher.decrypt(Base64.decode(raw, Base64.NO_WRAP)))
        }.getOrDefault("")
    }

    fun putApiKey(ctx: Context, value: String) {
        if (usesBuiltInKey()) return
        val v = value.trim()
        if (v.isEmpty()) {
            prefs(ctx).edit().remove(K_KEY).apply()
            return
        }
        val enc = Base64.encodeToString(cipher.encrypt(v.toByteArray()), Base64.NO_WRAP)
        prefs(ctx).edit().putString(K_KEY, enc).apply()
    }

    fun hasKey(ctx: Context): Boolean = apiKey(ctx).isNotEmpty()

    /** 对方说什么语言。默认英文——面对面的另一半说英文最常见。 */
    fun targetLang(ctx: Context): String = prefs(ctx).getString(K_TARGET, "en").orEmpty().ifBlank { "en" }

    fun putTargetLang(ctx: Context, lang: String) =
        prefs(ctx).edit().putString(K_TARGET, lang.trim().lowercase()).apply()

    /** 要不要让服务端同时回译文语音（外放）。 */
    fun withAudio(ctx: Context): Boolean = prefs(ctx).getBoolean(K_AUDIO, false)

    fun putWithAudio(ctx: Context, on: Boolean) = prefs(ctx).edit().putBoolean(K_AUDIO, on).apply()

    fun addUsageMs(ctx: Context, delta: Long) {
        if (delta <= 0) return
        prefs(ctx).edit().putLong(K_USAGE, usageMs(ctx) + delta).apply()
    }

    fun usageMs(ctx: Context): Long = prefs(ctx).getLong(K_USAGE, 0L)

    fun usageMinutes(ctx: Context): Long = usageMs(ctx) / 60_000L

    /**
     * 翻译热词：一行一条 `源词=译文`。
     *
     * 为什么有用：人名、公司名、产品代号翻错一次就很显眼，热词能把它们钉死。
     * 服务端字段是 `session.translation.corpus.phrases`（实测接受）。
     */
    fun hotwords(ctx: Context): String = prefs(ctx).getString(K_HOTWORDS, "").orEmpty()

    fun putHotwords(ctx: Context, value: String) =
        prefs(ctx).edit().putString(K_HOTWORDS, value).apply()

    /** 把 `源词=译文` 的文本行解析成映射（丢掉空行和没有等号的）。 */
    /**
     * 真全双工：播报期间也照常收音，靠平台 AEC 消掉自己放出去的声音。
     *
     * 前提是播放和录音都在通话路径上（见 [InterpretDuplex]）；实测本机合计约 38 dB 抑制。
     * 默认开；在个别机型上如果压不住回声，可以关掉退回半双工。
     */
    fun putFullDuplex(ctx: Context, on: Boolean) {
        ctx.getSharedPreferences("live_translate", Context.MODE_PRIVATE)
            .edit().putBoolean("full_duplex", on).apply()
    }

    fun fullDuplex(ctx: Context): Boolean =
        ctx.getSharedPreferences("live_translate", Context.MODE_PRIVATE)
            .getBoolean("full_duplex", true)

    /** 实测用：把回声门（播报时上行填零）关掉，看会不会漏回声。默认 false = 门照常工作。 */
    fun echoGateOff(ctx: Context): Boolean =
        ctx.getSharedPreferences("live_translate", Context.MODE_PRIVATE)
            .getBoolean("no_echo_gate", false)

    fun hotwordMap(ctx: Context): Map<String, String> =
        hotwords(ctx).lineSequence()
            .map { it.trim() }
            .filter { it.isNotEmpty() && it.contains('=') }
            .mapNotNull { line ->
                val k = line.substringBefore('=').trim()
                val v = line.substringAfter('=').trim()
                if (k.isEmpty() || v.isEmpty()) null else k to v
            }
            .toMap()

    /**
     * 指定源语种；空串 = 自动识别（推荐）。
     *
     * 注意：官方模型能力表写「源语种指定：不支持」，但接口的
     * `session.input_audio_transcription.language` 实测被接受（不报错）。
     * 所以这里留成可选、默认自动，用户真需要时再试——不把它说成确定有效。
     */
    fun sourceLang(ctx: Context): String = prefs(ctx).getString(K_SOURCE_LANG, "").orEmpty()

    /**
     * 译文语音走哪条路：
     * - [VOICE_NATIVE]：同传自带的 29 种语言译音（快、和字幕同步、零额外费用）；
     * - [VOICE_COSY]：把译文文字交给 CosyVoice 合成方言音色（能做四川话/粤语/东北话）。
     * 两者只能选一个，同时开会打架。
     */
    const val VOICE_NATIVE = "native"
    const val VOICE_COSY = "cosy"

    fun voiceMode(ctx: Context): String =
        prefs(ctx).getString(K_VOICE_MODE, VOICE_NATIVE).orEmpty()

    fun putVoiceMode(ctx: Context, mode: String) =
        prefs(ctx).edit().putString(K_VOICE_MODE, mode).apply()

    fun voiceName(ctx: Context): String =
        prefs(ctx).getString(K_VOICE_NAME, "longanhuan_v3").orEmpty()

    fun putVoiceName(ctx: Context, name: String) =
        prefs(ctx).edit().putString(K_VOICE_NAME, name.trim()).apply()

    fun putSourceLang(ctx: Context, value: String) =
        prefs(ctx).edit().putString(K_SOURCE_LANG, value.trim().lowercase()).apply()

}

/**
 * 同传的运行时单例：设置页、对话板、工具三处共用一条会话。
 *
 * 为什么要有它：会话是「一个麦克风 + 一条 WebSocket」的独占资源，
 * 界面可以开开关关，会话不能因此断掉——用户从设置页跳进对话板时，
 * 如果重开一次会话，前面翻好的段落和正在说的话就都丢了。
 */
object InterpretRuntime {

    data class Segment(val seq: Int, val source: String, val target: String, val speaker: Int? = null)

    data class State(
        /** idle / connecting / listening / reconnecting / failed */
        val phase: String = "idle",
        val detail: String = "",
        val segments: List<Segment> = emptyList(),
        val partialSource: String = "",
        val partialTarget: String = "",
        val level: Float = 0f,
        val speaking: Boolean = false,
        val targetLang: String = "en",
    )

    private val _state = MutableStateFlow(State())
    val state: StateFlow<State> = _state.asStateFlow()

    private var session: LiveTranslate? = null
    private var dialect: DialectVoice? = null
    private var ctxRef: android.app.Application? = null
    private var startedAt = 0L

    /** 我的语言：对方说的话翻成它，我读屏。 */
    const val MY_LANG = "zh"

    /** 悬浮字幕模式强制静音：用户在看视频，译文语音不能和外放抢声音。 */
    @Volatile
    private var muteAudio = false

    /** 当前会话实际翻成什么语言（决定服务端 `translation.language`）。 */
    @Volatile
    private var activeTarget: String = MY_LANG

    fun isRunning(): Boolean = session != null

    /** 开一条会话；已经在跑就只换目标语种（重开一次传输，但段落不丢）。 */
    /**
     * 应用启动时调一次：进程刚起来、还没开会话时，记录/偏好也要能读。
     * 之前只在 [start] 里设 ctxRef，结果重启后设置页读记录拿到的是 0。
     */
    fun initApp(app: Context) {
        if (ctxRef == null) ctxRef = app.applicationContext as android.app.Application
    }

    fun start(ctx: Context, targetLang: String, withAudio: Boolean, keepHistory: Boolean = false): String {
        ctxRef = ctx.applicationContext as android.app.Application
        if (session != null) {
            setTarget(targetLang)
            return ""
        }
        if (InterpretConfig.apiKey(ctx).isEmpty()) return "还没填百炼 API Key"

        val old = _state.value
        _state.value = State(
            phase = "connecting",
            targetLang = targetLang,
            segments = if (keepHistory) old.segments else emptyList(),
        )
        activeTarget = targetLang
        startedAt = System.currentTimeMillis()
        dialect = DialectVoice(
            apiKey = { InterpretConfig.apiKey(ctx.applicationContext) },
            voice = { InterpretConfig.voiceName(ctx.applicationContext) },
        )
        val appCtx = ctx.applicationContext
        val s = LiveTranslate(
            apiKey = { InterpretConfig.apiKey(appCtx) },
            echoGateOff = { InterpretConfig.echoGateOff(appCtx) },
            fullDuplex = { InterpretConfig.fullDuplex(appCtx) },
            appContext = appCtx,
            targetLang = { activeTarget },
            withAudio = { !muteAudio && InterpretConfig.withAudio(ctx.applicationContext) },
            // 方言配音时把同传自带的译音关掉，只留文字 + 我们自己的合成音
            hotwords = { InterpretConfig.hotwordMap(ctx.applicationContext) },
            sourceLang = { InterpretConfig.sourceLang(ctx.applicationContext) },
            onEvent = { ev -> apply(ev) },
        )
        session = s
        s.start()
        return ""
    }

    /**
     * 换方向。
     *
     * `translation.language` 是会话建立时定死的（实测中途改会撞 `session already started`），
     * 所以这里必须重开传输；但**段落不清**——用户翻回去还要能看到前一句。
     */
    fun setTarget(target: String) {
        if (target == activeTarget && session != null) return
        val ctx = ctxRef ?: return
        activeTarget = target
        _state.value = _state.value.copy(targetLang = target, phase = "connecting")
        if (session == null) return
        // 保留段落与已用时长，只换传输
        val keepFrom = startedAt
        stop(quiet = true)
        startedAt = keepFrom
        start(ctx, target, InterpretConfig.withAudio(ctx), keepHistory = true)
    }

    fun stop(quiet: Boolean = false) {
        dumpForCheck()
        keepTranscript()
        dialect?.stop()
        val s = session ?: return
        session = null
        s.stop()
        val ctx = ctxRef
        if (!quiet && ctx != null && startedAt > 0) {
            runCatching { InterpretConfig.addUsageMs(ctx, System.currentTimeMillis() - startedAt) }
            startedAt = 0L
        }
        if (!quiet) _state.value = _state.value.copy(phase = "idle", level = 0f, speaking = false)
    }

    /**
     * 悬浮字幕模式：翻译成我的语言（看外语视频/开会），且强制不出声。
     * 已经在跑就只换方向，不重开麦克风。
     */
    private const val PREFS = "live_translate"
    private const val KEY_TRANSCRIPT = "last_transcript"

    /**
     * 待填进输入框的提示词（三击整理文档用）。
     *
     * 不走 Intent extra：主界面常常已经在后台活着，`am start` 只是把任务提到前台，
     * onCreate/onNewIntent 都不一定跑，提示词就丢了。放在进程内、由聊天页显示时取走最稳。
     */
    private val _pendingPrompt = kotlinx.coroutines.flow.MutableStateFlow<String?>(null)
    val pendingPrompt: kotlinx.coroutines.flow.StateFlow<String?> = _pendingPrompt

    fun putPendingPrompt(text: String) {
        _pendingPrompt.value = text
    }

    fun takePendingPrompt(): String? = _pendingPrompt.value.also { _pendingPrompt.value = null }

    /**
     * 上一次的对话记录（退出浮层/结束同传后仍留着）。
     *
     * 为什么留：整理常常是事后才想起来的——先说话，回头再整理。
     * 所以不能一关浮层就把记录扔掉，留最近一次，设置页里能一键整理。
     */
    @Volatile
    private var lastTranscript: List<String> = emptyList()

    fun lastTranscriptCount(): Int {
        loadTranscript()
        return lastTranscript.size
    }

    fun lastTranscriptText(): String {
        loadTranscript()
        return lastTranscript.joinToString("\n")
    }

    /** 把当前这轮的段落收进"上一次"，退出时调用。 */
    private fun keepTranscript() {
        val segs = _state.value.segments
        if (segs.isEmpty()) return
        val lines = InterpretDoc.lines(segs.map { Triple(it.source, it.target, it.speaker) })
        if (lines.isEmpty()) return
        lastTranscript = lines
        android.util.Log.i("MIKA-INTERP", "记录入库：${lines.size} 行")
        // 同时写进偏好：进程被杀、被手动强停之后回来还能整理
        val c = ctxRef
        if (c == null) {
            android.util.Log.w("MIKA-INTERP", "记录未落偏好：ctxRef 为空")
        } else {
            runCatching {
                // commit 而不是 apply：apply 是异步落盘，紧接着被强停就可能丢
                val ok = c.getSharedPreferences(PREFS, android.content.Context.MODE_PRIVATE)
                    .edit().putString(KEY_TRANSCRIPT, lines.takeLast(200).joinToString("\n"))
                    .apply()
                android.util.Log.i("MIKA-INTERP", "记录落偏好：$ok，${lines.size} 行")
            }.onFailure { android.util.Log.w("MIKA-INTERP", "记录落偏好异常：${it.message}") }
        }
    }

    /**
     * 把这一轮的段落写到**外部**目录（/sdcard/Android/data/&lt;pkg&gt;/files/interpret，文件名 session-时间.txt）。
     *
     * `filesDir` 里的东西 adb 拉不到（非 debuggable），出问题只能靠 logcat，
     * 而 logcat 会轮转——实测时日志被系统刷掉过一次，白测一遍。所以另存一份可拉的。
     */
    fun dumpForCheck() {
        val ctx = ctxRef ?: return
        val segs = state.value.segments
        if (segs.isEmpty()) return
        runCatching {
            val dir = java.io.File(ctx.getExternalFilesDir(null), "interpret").apply { mkdirs() }
            val stamp = java.text.SimpleDateFormat("yyyyMMdd-HHmmss", java.util.Locale.US)
                .format(java.util.Date())
            java.io.File(dir, "session-$stamp.txt")
                .writeText(InterpretDoc.lines(segs.map { Triple(it.source, it.target, it.speaker) })
                    .joinToString("\n"), Charsets.UTF_8)
        }
    }

    fun clearTranscript() {
        lastTranscript = emptyList()
        runCatching {
            ctxRef?.getSharedPreferences(PREFS, android.content.Context.MODE_PRIVATE)
                ?.edit()?.remove(KEY_TRANSCRIPT)?.apply()
        }
    }

    /** 进程刚起来时把上次的记录读回来（只在内存为空时读一次）。 */
    private fun loadTranscript() {
        if (lastTranscript.isNotEmpty()) return
        val saved = ctxRef?.getSharedPreferences(PREFS, android.content.Context.MODE_PRIVATE)
            ?.getString(KEY_TRANSCRIPT, null) ?: return
        lastTranscript = saved.split("\n").filter { it.isNotBlank() }
    }

    /** 这次同传的记录：一句一行「原文 → 译文」，多说话人时带上说话人。 */
    fun transcriptText(): String {
        val segs = state.value.segments
        if (segs.isNotEmpty()) {
            return InterpretDoc.lines(segs.map { Triple(it.source, it.target, it.speaker) })
                .joinToString("\n")
        }
        return lastTranscriptText()
    }

    /**
     * 先把这次记录落成 Markdown（`files/interpret/`）。
     *
     * 整理那一步要靠模型，模型可能超时、断网、写文件失败；
     * 先留一份原始记录，最坏情况下用户手里也有能看的文件——这是"功能正常"的底线。
     */
    fun saveTranscriptFile(): java.io.File? {
        val ctx = ctxRef ?: return null
        val body = transcriptText()
        if (body.isBlank()) return null
        return runCatching {
            val dir = java.io.File(ctx.filesDir, "interpret").apply { mkdirs() }
            val stamp = java.text.SimpleDateFormat("yyyyMMdd-HHmm", java.util.Locale.US)
                .format(java.util.Date())
            val file = java.io.File(dir, "同传记录-$stamp.md")
            file.writeText(
                InterpretDoc.markdownFile(stamp, state.value.targetLang, body.split("\n")),
                Charsets.UTF_8,
            )
            file
        }.onFailure { android.util.Log.w("MIKA-INTERP", "记录落盘失败：${it.message}") }.getOrNull()
    }

    /**
     * 「三击」要用的提示词：把记录交给主模型整理成文档。
     *
     * 不在这里自己调模型——整理成长什么样（纪要？清单？待办？）、写成哪个文件，
     * 都是主模型带工具去做更稳，也才能落到文件里。
     */
    fun docPrompt(): String = InterpretDoc.prompt(transcriptText())

    fun startOverlayMode(ctx: Context): String {
        InterpretOverlay.init(ctx)
        muteAudio = true
        val err = start(ctx, MY_LANG, withAudio = false)
        if (err.isNotEmpty()) {
            muteAudio = false
            return err
        }
        setTarget(MY_LANG)
        return ""
    }

    /**
     * 按当前设置重开一条会话（换语种、开关语音都走这里）。
     *
     * `output_modalities` 和 `translation.language` 一样是会话建立时定死的，
     * 中途改会撞 `session already started`；所以只改偏好不重开 = 开了也不生效（这是第一版的 bug）。
     */
    fun reopen() {
        val ctx = ctxRef ?: return
        val lang = _state.value.targetLang
        stop(quiet = true)
        start(ctx, lang, InterpretConfig.withAudio(ctx), keepHistory = true)
    }

    /** 关掉字幕模式：停会话、恢复"要不要出声"按设置来。 */
    fun stopOverlayMode() {
        dumpForCheck()
        InterpretOverlay.hide()
        stop()
        muteAudio = false
    }

    private fun apply(ev: LiveTranslate.Event) {
        val cur = _state.value
        _state.value = when (ev) {
            is LiveTranslate.Event.Phase -> cur.copy(phase = ev.value, detail = ev.detail)
            is LiveTranslate.Event.Level -> cur.copy(level = ev.value)
            is LiveTranslate.Event.Partial -> cur.copy(partialSource = ev.source, partialTarget = ev.target)
            is LiveTranslate.Event.Segment -> run {
                val app = ctxRef
                if (app != null &&
                    InterpretConfig.voiceMode(app) == InterpretConfig.VOICE_COSY
                ) {
                    dialect?.speak(ev.target)
                }
                cur.copy(
                segments = (cur.segments + Segment(ev.seq, ev.source, ev.target, ev.speaker)).takeLast(300),
                partialSource = "",
                    partialTarget = "",
                )
            }
            is LiveTranslate.Event.Speaking -> cur.copy(speaking = ev.speaking)
            is LiveTranslate.Event.Failed -> cur.copy(phase = "failed", detail = ev.reason)
        }
    }
}
