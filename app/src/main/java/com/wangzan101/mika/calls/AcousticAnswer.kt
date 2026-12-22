package com.wangzan101.mika.calls

import com.wangzan101.mika.compat.AndroidCompat


import com.wangzan101.mika.i18n.tr

import android.Manifest
import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.media.AudioManager
import android.media.AudioRecord
import android.media.AudioTrack
import android.media.AudioAttributes
import android.media.AudioFormat
import android.media.MediaRecorder
import android.os.Build
import android.os.IBinder
import android.os.ParcelFileDescriptor
import android.speech.tts.TextToSpeech
import android.telecom.TelecomManager
import android.telephony.PhoneStateListener
import android.telephony.TelephonyManager
import com.wangzan101.mika.MikaApp
import com.wangzan101.mika.R
import com.wangzan101.mika.voice.Transcriber
import kotlinx.coroutines.*
import okhttp3.RequestBody.Companion.toRequestBody
import okhttp3.MediaType.Companion.toMediaType
import java.io.File
import java.io.FileOutputStream
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

/**
 * 免提代接:不依赖「通话伴侣」权限的做法。
 *
 * 系统中只有默认电话应用能拿 MANAGE_ONGOING_CALLS(荣耀锁死),所以改走三条都公开的能力:
 *   1) READ_PHONE_STATE 监听响铃
 *   2) ANSWER_PHONE_CALLS 自动接起(TelecomManager.acceptRingingCall)
 *   3) 免提 + 麦克风录音,通话结束后把录音转成文字(硅基流动 SenseVoice)
 *
 * 音质不如系统通话音频:对方声音靠扬声器外放、再由本机麦克风拾取,适合安静环境。
 */
class AcousticAnswerService : Service() {

    private fun log(msg: String) {
        android.util.Log.i("AcousticAnswer", msg)
        runCatching {
            File(filesDir, "acoustic.log").appendText(
                java.text.SimpleDateFormat("MM-dd HH:mm:ss", Locale.US).format(Date()) + " " + msg + "\n"
            )
        }
    }

    private var telephony: TelephonyManager? = null
    private var listener: PhoneStateListener? = null
    private var tts: TextToSpeech? = null
    private var record: AudioRecord? = null
    private var recordJob: Job? = null
private var answerJob: Job? = null
private var greetingJob: Job? = null
private var localBridgeJob: Job? = null
private var localRecord: AudioRecord? = null
private var localTrack: AudioTrack? = null
private var listening = false
private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
    private var pendingFile: File? = null
    private var lastState = TelephonyManager.CALL_STATE_IDLE
    // 1.47:免提代接也落通话记录(这条路径没有 InCallService,CallRuntime 写不到)。
    private var callNumber: String? = null
    private var answeredAtMs = 0L
    private var greetingState = tr(R.string.calls_more_acoustic_greeting_pending)

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onCreate() {
        super.onCreate()
        runCatching { File(filesDir, "acoustic.log").appendText("onCreate\n") }
        // 普通 App 拿不到 phoneCall 类型的前台服务,用 specialUse 即可(只监听响铃)
        prefetchGreeting()
        if (AndroidCompat.needsForegroundServiceType()) {
            startForeground(NOTIFY_ID, notification(tr(R.string.calls_more_acoustic_running)),
                AndroidCompat.foregroundServiceTypeSpecialUse())
        } else {
            startForeground(NOTIFY_ID, notification(tr(R.string.calls_more_acoustic_running)))
        }
        log("service created")
        tts = TextToSpeech(this) { }
        listen()
    }

override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
// 首次启动时权限弹窗可能还没点。权限授予后 AutoCallSetup 会再次 startService，
// 这里补注册电话监听；没有权限时直接返回，不能抛 SecurityException 让 App 闪退。
if (!listening) listen()
return START_STICKY
}

override fun onDestroy() {
runCatching { unregisterReceiver(phoneReceiver) }
stopLocalRealtimeBridge()
stopRecording()
        @Suppress("DEPRECATION")
        listener?.let { telephony?.listen(it, PhoneStateListener.LISTEN_NONE) }
        tts?.shutdown()
        scope.cancel()
        super.onDestroy()
    }

    private val phoneReceiver = object : android.content.BroadcastReceiver() {
        override fun onReceive(context: Context?, intent: Intent?) {
            val state = intent?.getStringExtra(TelephonyManager.EXTRA_STATE)
            log("broadcast -> " + state)
            when (state) {
                TelephonyManager.EXTRA_STATE_RINGING -> {
                    runCatching {
                        // 1.49:有些 ROM 给的是空串而不是 null,空串会原样落库、记录里看起来「没有号码」。
                        callNumber = intent?.getStringExtra(TelephonyManager.EXTRA_INCOMING_NUMBER)
                            ?.trim()?.takeIf { it.isNotEmpty() }
                    }
                    log("ringing number=" + (callNumber ?: "unknown"))
                    handleState(TelephonyManager.CALL_STATE_RINGING)
                }
                TelephonyManager.EXTRA_STATE_OFFHOOK -> handleState(TelephonyManager.CALL_STATE_OFFHOOK)
                TelephonyManager.EXTRA_STATE_IDLE -> handleState(TelephonyManager.CALL_STATE_IDLE)
            }
        }
    }

private fun listen() {
if (listening) return
if (checkSelfPermission(Manifest.permission.READ_PHONE_STATE) != PackageManager.PERMISSION_GRANTED) {
log("READ_PHONE_STATE not granted yet; wait for permission")
return
}
runCatching {
registerReceiver(phoneReceiver, android.content.IntentFilter(TelephonyManager.ACTION_PHONE_STATE_CHANGED))
log("receiver registered")
}.onFailure { log("receiver failed: " + it) }
val tm = getSystemService(TelephonyManager::class.java) ?: return
telephony = tm
if (AndroidCompat.supportsTelephonyCallback()) {
val callback = object : android.telephony.TelephonyCallback(),
android.telephony.TelephonyCallback.CallStateListener {
override fun onCallStateChanged(state: Int) = handleState(state)
}
runCatching { tm.registerTelephonyCallback(mainExecutor, callback) }
.onFailure { log("telephony callback failed: " + it) }
} else {
@Suppress("DEPRECATION")
val pl = object : PhoneStateListener() {
@Deprecated("Deprecated in Java")
override fun onCallStateChanged(state: Int, phoneNumber: String?) = handleState(state)
}
listener = pl
@Suppress("DEPRECATION")
runCatching { tm.listen(pl, PhoneStateListener.LISTEN_CALL_STATE) }
.onFailure { log("phone listener failed: " + it) }
}
listening = true
}

    private var bridgeOwner: android.os.Binder? = null
    private var bridgeJob: Job? = null
    private var lastBridgeError: String? = null

    /**
     * 把实时语音接上这通电话。成功时它会一直跑到挂断(返回 false 之前的判断只看「有没有立刻报错」)。
     * 这条路用助手开双向通话音频,所以对方能听到 AI、AI 也能听到对方。
     */
private fun startRealtimeBridge(): Boolean {
        val app = applicationContext as? com.wangzan101.mika.MikaApp ?: return false
        if (!app.calls.settings.state.value.enabled) return false
        val owner = android.os.Binder()
        bridgeOwner = owner
        var started = false
        val latch = java.util.concurrent.CountDownLatch(1)
        bridgeJob = scope.launch {
            val began = android.os.SystemClock.elapsedRealtime()
            var error: String? = null
            try {
                error = app.calls.startAcousticBridge(owner)
            } catch (e: Exception) {
                error = tr(R.string.calls_more_acoustic_bridge_error, e.message ?: e.javaClass.simpleName)
            }
            val elapsed = android.os.SystemClock.elapsedRealtime() - began
            if (error != null) {
                lastBridgeError = error
                log("realtime bridge: " + error + " (" + elapsed + "ms)")
            } else {
                log("realtime bridge ended normally after " + elapsed + "ms")
            }
            latch.countDown()
        }
        // 最多等 2.5 秒判断它有没有立刻失败:失败就退回扬声器代接。
        val ok = runCatching { !latch.await(2500, java.util.concurrent.TimeUnit.MILLISECONDS) }.getOrDefault(false)
        started = ok && lastBridgeError == null
        log("realtime bridge started=" + started + (lastBridgeError?.let { " err=" + it } ?: ""))
return started
}

private fun primaryReady(): Boolean = runCatching {
val app = applicationContext as MikaApp
app.phone.hub.shell.value != null && app.calls.state.value.autoAnswerReady
}.getOrDefault(false)

/**
* 不依赖内置助手的本地免提 AI 通话：麦克风采扬声器里的对方声音，
* AudioTrack 播放 AI 声音。只要求普通运行时权限，适合手机流量/无 Wi-Fi 环境。
* 音质和回声表现不如系统通话音频，失败时调用方会退回开场白 + 通话后转写。
*/
private suspend fun startLocalRealtimeBridge(): Boolean {
if (checkSelfPermission(android.Manifest.permission.RECORD_AUDIO) != PackageManager.PERMISSION_GRANTED) return false
if (primaryReady()) return false
val app = applicationContext as? MikaApp ?: return false
val config = app.calls.settings.state.value
val profile = app.calls.voiceProfiles.get(config.activeVoiceProfileId) ?: run {
log("local bridge: no voice profile")
return false
}
val credentials = app.calls.voiceProfiles.credentials(profile.id) ?: run {
log("local bridge: no voice credentials")
return false
}
val session = runCatching {
VolcRealtimeProvider().connect(profile, credentials, config.systemPrompt)
}.getOrElse {
log("local bridge connect failed: " + (it.message ?: it.javaClass.simpleName))
return false
}
val audioManager = getSystemService(AudioManager::class.java)
runCatching {
audioManager?.mode = AudioManager.MODE_IN_COMMUNICATION
audioManager?.isSpeakerphoneOn = true
val voiceMax = audioManager?.getStreamMaxVolume(AudioManager.STREAM_VOICE_CALL) ?: 0
audioManager?.setStreamVolume(AudioManager.STREAM_VOICE_CALL, voiceMax, 0)
val musicMax = audioManager?.getStreamMaxVolume(AudioManager.STREAM_MUSIC) ?: 0
audioManager?.setStreamVolume(AudioManager.STREAM_MUSIC, musicMax, 0)
}
val minRec = AudioRecord.getMinBufferSize(16000, AudioFormat.CHANNEL_IN_MONO, AudioFormat.ENCODING_PCM_16BIT)
val rec = runCatching {
AudioRecord(
MediaRecorder.AudioSource.MIC, 16000, AudioFormat.CHANNEL_IN_MONO,
AudioFormat.ENCODING_PCM_16BIT, maxOf(minRec, 32000),
)
}.getOrElse {
runCatching { session.close() }
log("local bridge AudioRecord failed: " + (it.message ?: it.javaClass.simpleName))
return false
}
val minTrack = AudioTrack.getMinBufferSize(24000, AudioFormat.CHANNEL_OUT_MONO, AudioFormat.ENCODING_PCM_16BIT)
val track = runCatching {
AudioTrack.Builder()
.setAudioAttributes(
AudioAttributes.Builder()
.setUsage(AudioAttributes.USAGE_VOICE_COMMUNICATION)
.setContentType(AudioAttributes.CONTENT_TYPE_SPEECH)
.build(),
)
.setAudioFormat(
AudioFormat.Builder()
.setEncoding(AudioFormat.ENCODING_PCM_16BIT)
.setSampleRate(24000)
.setChannelMask(AudioFormat.CHANNEL_OUT_MONO)
.build(),
)
.setTransferMode(AudioTrack.MODE_STREAM)
.setBufferSizeInBytes(maxOf(minTrack, 9600))
.build()
}.getOrElse {
runCatching { rec.release() }
runCatching { session.close() }
log("local bridge AudioTrack failed: " + (it.message ?: it.javaClass.simpleName))
return false
}
if (rec.state != AudioRecord.STATE_INITIALIZED || track.state != AudioTrack.STATE_INITIALIZED) {
runCatching { rec.release() }
runCatching { track.release() }
runCatching { session.close() }
log("local bridge audio not initialized")
return false
}
runCatching {
rec.startRecording()
track.play()
}.onFailure {
runCatching { rec.release() }
runCatching { track.release() }
runCatching { session.close() }
log("local bridge audio start failed: " + (it.message ?: it.javaClass.simpleName))
return false
}
localRecord = rec
localTrack = track
val capture = AudioRecordPcmStream(rec)
val playback = AudioTrackPcmStream(track)
localBridgeJob = scope.launch {
try {
CallPcmBridge(capture, playback) { true }.run(
session,
config.greeting,
null,
{ _, _ -> },
{ role, text -> if (role == "assistant") lastText = text },
)
} catch (e: Exception) {
log("local bridge failed: " + (e.message ?: e.javaClass.simpleName))
} finally {
runCatching { session.close() }
runCatching { capture.close() }
runCatching { playback.close() }
}
}
log("local realtime bridge started")
return true
}

private fun stopLocalRealtimeBridge() {
localBridgeJob?.cancel()
localBridgeJob = null
localRecord?.let {
runCatching { it.stop() }
runCatching { it.release() }
}
localRecord = null
localTrack?.let {
runCatching { it.stop() }
runCatching { it.release() }
}
localTrack = null
}

private fun stopRealtimeBridge() {
        val owner = bridgeOwner ?: return
        bridgeOwner = null
        runCatching {
            val shell = (applicationContext as? com.wangzan101.mika.MikaApp)?.phone?.hub?.shell?.value
            shell?.stopCallAudio(owner)
        }
        bridgeJob?.cancel()
        bridgeJob = null
    }

    private fun handleState(state: Int) {
        log("call state -> " + state + " (last " + lastState + ")")
        when {
            state == TelephonyManager.CALL_STATE_RINGING && lastState != TelephonyManager.CALL_STATE_RINGING -> {
answerJob = scope.launch {
delay(AcousticAnswer.answerDelayMs(this@AcousticAnswerService).toLong())
if (primaryReady()) {
// 已有内置 shell 助手时交给主 AI 接听链路，避免和 CallRuntime 抢接同一通电话。
log("helper connected; primary call runtime will answer")
return@launch
}
answer()
}
            }
            state == TelephonyManager.CALL_STATE_OFFHOOK -> {
                answerJob?.cancel()
                // 只处理「打进来并被我们接起」的电话:拨出去的通话不接管,免得 AI 自言自语。
                val incoming = lastState == TelephonyManager.CALL_STATE_RINGING
                log("offhook incoming=" + incoming + " (last=" + lastState + ")")
                // 1.44:先开免提,再把开场白写进通话上行,最后才开麦克风录音——realme 上先开 AudioRecord 会占住 MIC,导致上行注入 EPIPE、对方听不到开场白。
                // 不再先试「双向通话音频」——realme 采不到对方声音,而且它失败后会把
                // telephony 设备弄脏,导致紧接着的上行注入 EPIPE(1.40–1.42 的回归)。
                if (false) {
                } else {
                    speaker(true)
                    answeredAtMs = System.currentTimeMillis()
                    greetingState = tr(R.string.calls_more_acoustic_greeting_pending)
                    // 1.45:开场白要按实时速率往管道里写满整段(约 11 秒),挪到工作线程做;
                    // 顺序不变:免提 → 开场白 → 录音,录音在开场白写完后立刻开始。
greetingJob?.cancel()
greetingJob = scope.launch {
if (primaryReady()) {
log("helper connected; skip acoustic bridge")
return@launch
}
if (startLocalRealtimeBridge()) {
greetingState = tr(R.string.calls_more_acoustic_local_ai)
return@launch
}
speakGreeting()
if (lastState == TelephonyManager.CALL_STATE_OFFHOOK) startRecording()
}
                }
            }
state == TelephonyManager.CALL_STATE_IDLE && lastState != TelephonyManager.CALL_STATE_IDLE -> {
greetingJob?.cancel()
greetingJob = null
stopLocalRealtimeBridge()
stopRealtimeBridge()
                stopRecording()
                speaker(false)
                if (answeredAtMs > 0) {
                    val started = answeredAtMs
                    val heard = lastTranscript()?.let { listOf(CallTranscriptLine("remote", it)) } ?: emptyList()
                    runCatching {
                        val id = (applicationContext as MikaApp).calls.recordAcousticAnswer(
                            callNumber?.takeIf { it.isNotBlank() } ?: recentCallerNumber(), started, System.currentTimeMillis(),
                            tr(R.string.calls_more_acoustic_notification, greetingState), heard,
                        )
                        log("history appended id=" + id)
                    }.onFailure { log("history write failed: " + it) }
                    answeredAtMs = 0L
                }
                lastTranscript()?.let { notify(tr(R.string.calls_more_acoustic_done), it) }
            }
        }
        lastState = state
    }

    /**
     * 通过内置助手(uid shell)把开场白写进通话上行。
     *
     * 普通 App 在通话里播音频只会走扬声器,对方听不到;只有 shell 身份能拿到
     * TYPE_TELEPHONY 输出设备。这里复用助手的 openCallAudio:它返回一个 uplink 管道,
     * 我们写 PCM 进去,助手把它送进通话。
     */
    private fun speakThroughHelper(): Boolean {
        val shell = runCatching { (applicationContext as com.wangzan101.mika.MikaApp).phone.hub.shell.value }.getOrNull()
        if (shell == null) {
            log("helper not connected, skip call-audio injection")
            return false
        }
        repeat(3) { attempt ->
            // 1.45:OFFHOOK 后立刻开管道时助手播放端还没就绪,write 会 EPIPE(13:12 那通)。
            // 首试先等 700ms,EPIPE 后每次重试再等 1200ms;这段在工作线程里,不占主线程。
            Thread.sleep(if (attempt == 0) 700L else 1200L)
            val done = injectGreetingOnce(shell, attempt)
            if (done) return true
        }
        return false
    }

    private fun injectGreetingOnce(shell: com.wangzan101.mika.shell.IMikaShell, attempt: Int): Boolean {
        var owner: android.os.IBinder? = null
        return runCatching {
            val bytes = assets.open("call/greeting_zh.wav").use { it.readBytes() }
            if (bytes.size < 64) return@runCatching false
            val pcm16 = bytes.copyOfRange(44, bytes.size)          // 16 kHz 16-bit 单声道
            val pcm24 = resample16to24(pcm16)
            val binder = android.os.Binder()
            owner = binder
            // 先试「只开上行」:它不要求 Telecom 静音手机麦(realme 没有 InCallService,没有人去静音)。
            var result = shell.openCallAudioUplink(binder)
            var ready = result?.getBoolean("ready") == true
            log("helper openCallAudioUplink ready=" + ready + " reason=" + (result?.getString("reason") ?: ""))
            if (!ready) {
                result = shell.openCallAudio(1 /* DIRECT */, binder)
                ready = result?.getBoolean("ready") == true
                log("helper openCallAudio ready=" + ready + " reason=" + (result?.getString("reason") ?: ""))
            }
            if (!ready) return@runCatching false
            val up = result?.getParcelable<ParcelFileDescriptor>("uplink")
            log("uplink attempt=" + attempt + " fd=" + (up != null) + " keys=" + (result?.keySet()?.joinToString(",") ?: "none"))
            if (up == null) return@runCatching false
            ParcelFileDescriptor.AutoCloseOutputStream(up).use { out ->
                var offset = 0
                while (offset < pcm24.size) {
                    val n = minOf(4800, pcm24.size - offset)
                    out.write(pcm24, offset, n)
                    offset += n
                }
                out.flush()
                log("uplink wrote bytes=" + offset)
            }
            // 1.45:开场白已全部写进上行,马上开录音;下面那段保持睡眠是为了别过早关掉播放管道,
            // 但等它结束再录音就太晚了(短电话会先挂断)。
            startRecording()
            val millis = pcm24.size * 1000L / (24000 * 2)
            Thread.sleep(minOf(millis + 400, 16000))
            true
        }.onFailure { e ->
            log("helper injection failed: " + (e.message ?: e.javaClass.simpleName))
        }.also {
            owner?.let { b -> runCatching { shell.stopCallAudio(b) } }
        }.getOrDefault(false)
    }

    /** 16 kHz → 24 kHz 线性插值,助手播放管道是 24k。 */
    private fun resample16to24(src: ByteArray): ByteArray {
        val inCount = src.size / 2
        val outCount = (inCount * 3) / 2
        val out = ByteArray(outCount * 2)
        val ratio = 1.5
        for (i in 0 until outCount) {
            val pos = i / ratio
            val idx = pos.toInt()
            val frac = pos - idx
            fun sample(at: Int): Int {
                if (at < 0 || at >= inCount) return 0
                val b0 = src[at * 2].toInt() and 0xff
                val b1 = src[at * 2 + 1].toInt()
                return ((b1 shl 8) or b0).toShort().toInt()
            }
            val v = (sample(idx) * (1 - frac) + sample(idx + 1) * frac).toInt().coerceIn(-32768, 32767)
            out[i * 2] = (v and 0xff).toByte()
            out[i * 2 + 1] = ((v shr 8) and 0xff).toByte()
        }
        return out
    }

    /**
     * 内置开场白:系统没有可用 TTS 引擎时,直接播 APK 里自带的一段中文录音。
     * 这样不依赖任何语音服务,也不会因为没设默认引擎就没声音。
     */
    private fun playBundledGreeting(): Boolean = runCatching {
        val bytes = assets.open("call/greeting_zh.wav").use { it.readBytes() }
        if (bytes.size < 64) return@runCatching false
        // 跳过 44 字节 WAV 头(标准 PCM 文件)
        val pcm = bytes.copyOfRange(44, bytes.size)
        val am = getSystemService(AudioManager::class.java)
        runCatching {
            am?.mode = AudioManager.MODE_IN_CALL
            am?.isSpeakerphoneOn = true
            val max = am?.getStreamMaxVolume(AudioManager.STREAM_VOICE_CALL) ?: 0
            am?.setStreamVolume(AudioManager.STREAM_VOICE_CALL, max, 0)
        }
        val format = android.media.AudioFormat.Builder()
            .setSampleRate(16000)
            .setEncoding(android.media.AudioFormat.ENCODING_PCM_16BIT)
            .setChannelMask(android.media.AudioFormat.CHANNEL_OUT_MONO)
            .build()
        val track = android.media.AudioTrack.Builder()
            .setAudioAttributes(
                android.media.AudioAttributes.Builder()
                    .setUsage(android.media.AudioAttributes.USAGE_VOICE_COMMUNICATION)
                    .setContentType(android.media.AudioAttributes.CONTENT_TYPE_SPEECH)
                    .build(),
            )
            .setAudioFormat(format)
            .setTransferMode(android.media.AudioTrack.MODE_STREAM)
            .build()
        log("greeting from bundled wav bytes=" + pcm.size)
        track.play()
        var offset = 0
        while (offset < pcm.size) {
            com.wangzan101.mika.core.agent.LatencyTrace.markOnce("tts.first")
            val n = track.write(pcm, offset, minOf(3200, pcm.size - offset))
            if (n <= 0) break
            offset += n
        }
        // 等缓冲播完再返回,避免马上 stop 把声音掐断
        val millis = pcm.size * 1000L / (16000 * 2)
        Thread.sleep(minOf(millis + 300, 15000))
        runCatching { track.stop(); track.release() }
        true
    }.getOrDefault(false)

    /**
     * 系统 TTS 说开场白。很多机型(realme/ColorOS)没设默认引擎(`tts_default_synth` 为 null),
     * 直接 new TextToSpeech 会初始化失败,所以先按已知引擎名显式指定,再退回默认引擎。
     */
    private fun speakWithSystemTts(): Boolean {
        for (engine in listOf("com.iflytek.speechsuite", "com.hihonor.magicvoice", "com.huawei.hiai", "com.huawei.hms.tts", null)) {
            if (tryTts(engine)) return true
        }
        log("no usable TTS engine")
        return false
    }

    private fun tryTts(engine: String?): Boolean = runCatching {
        val greeting = AcousticAnswer.greeting(this)
        val ready = java.util.concurrent.CountDownLatch(1)
        var ok = false
        val tts = if (engine == null) {
            TextToSpeech(this) { status -> ok = status == TextToSpeech.SUCCESS; ready.countDown() }
        } else {
            TextToSpeech(this, { status -> ok = status == TextToSpeech.SUCCESS; ready.countDown() }, engine)
        }
        if (!ready.await(4, java.util.concurrent.TimeUnit.SECONDS) || !ok) {
            runCatching { tts.shutdown() }
            return@runCatching false
        }
        val lang = tts.setLanguage(java.util.Locale.SIMPLIFIED_CHINESE)
        if (lang == TextToSpeech.LANG_MISSING_DATA || lang == TextToSpeech.LANG_NOT_SUPPORTED) {
            runCatching { tts.shutdown() }
            return@runCatching false
        }
        runCatching {
            tts.setAudioAttributes(
                android.media.AudioAttributes.Builder()
                    .setUsage(android.media.AudioAttributes.USAGE_VOICE_COMMUNICATION)
                    .setContentType(android.media.AudioAttributes.CONTENT_TYPE_SPEECH)
                    .build(),
            )
        }
        val am = getSystemService(AudioManager::class.java)
        runCatching {
            am?.mode = AudioManager.MODE_IN_CALL
            am?.isSpeakerphoneOn = true
            val max = am?.getStreamMaxVolume(AudioManager.STREAM_VOICE_CALL) ?: 0
            am?.setStreamVolume(AudioManager.STREAM_VOICE_CALL, max, 0)
        }
        log("greeting via TTS engine=" + (engine ?: "default"))
        tts.speak(greeting, TextToSpeech.QUEUE_FLUSH, null, "acs-greeting")
        true
    }.getOrDefault(false)

    /**
     * 先用系统 TTS 说开场白(不依赖任何服务商,离线可用);系统没有中文引擎时,
     * 才退回「硅基流动 /audio/speech」那条路。
     */
    private fun speakGreeting() {
        if (speakThroughHelper()) { greetingState = tr(R.string.calls_more_acoustic_greeting_in_uplink); return }
        greetingState = tr(R.string.calls_more_acoustic_greeting_local_only)
        if (speakWithSystemTts()) return
        if (playBundledGreeting()) return
        scope.launch {
            val cached = File(cacheDir, "greeting.mp3").takeIf { it.length() > 1000 }
            val file = cached ?: runCatching {
                val app = applicationContext as MikaApp
                val provider = app.providers.providers.value.firstOrNull { it.name.contains("硅基") }
                    ?: return@runCatching null
                val key = app.providers.providerKey(provider.id) ?: return@runCatching null
                val body = kotlinx.serialization.json.buildJsonObject {
                    put("model", kotlinx.serialization.json.JsonPrimitive("FunAudioLLM/CosyVoice2-0.5B"))
                    put("input", kotlinx.serialization.json.JsonPrimitive(AcousticAnswer.greeting(this@AcousticAnswerService)))
                    put("voice", kotlinx.serialization.json.JsonPrimitive("FunAudioLLM/CosyVoice2-0.5B:alex"))
                    put("response_format", kotlinx.serialization.json.JsonPrimitive("mp3"))
                }.toString()
                val request = okhttp3.Request.Builder()
                    .url(provider.baseUrl.trimEnd('/') + "/audio/speech")
                    .addHeader("Authorization", "Bearer " + key)
                    .post(body.toRequestBody("application/json".toMediaType()))
                    .build()
                val response = okhttp3.OkHttpClient().newCall(request).execute()
                if (!response.isSuccessful) {
                    log("tts http " + response.code)
                    return@runCatching null
                }
                val bytes = response.body?.bytes() ?: return@runCatching null
                val f = File(cacheDir, "greeting.mp3")
                f.writeBytes(bytes)
                f
            }.getOrNull()
            if (file == null) {
                log("greeting audio unavailable")
                return@launch
            }
            log("greeting audio ready " + file.length())
            withContext(Dispatchers.Main) {
                runCatching {
                    // 通话中要让对方听见:走通话音频流,并把扬声器与音量拉满
                    val am = getSystemService(AudioManager::class.java)
                    runCatching {
                        am?.mode = AudioManager.MODE_IN_CALL
                        am?.isSpeakerphoneOn = true
                        val max = am?.getStreamMaxVolume(AudioManager.STREAM_VOICE_CALL) ?: 0
                        am?.setStreamVolume(AudioManager.STREAM_VOICE_CALL, max, 0)
                        val maxMusic = am?.getStreamMaxVolume(AudioManager.STREAM_MUSIC) ?: 0
                        am?.setStreamVolume(AudioManager.STREAM_MUSIC, maxMusic, 0)
                    }
                    val player = android.media.MediaPlayer()
                    player.setAudioAttributes(
                        android.media.AudioAttributes.Builder()
                            .setUsage(android.media.AudioAttributes.USAGE_VOICE_COMMUNICATION)
                            .setContentType(android.media.AudioAttributes.CONTENT_TYPE_SPEECH)
                            .setLegacyStreamType(AudioManager.STREAM_VOICE_CALL)
                            .build(),
                    )
                    player.setDataSource(file.absolutePath)
                    player.prepare()
                    player.start()
                    player.setOnCompletionListener { player.release() }
                    log("greeting played")
                }.onFailure { log("greeting play failed: " + it) }
            }
        }
    }

    /** 提前把开场白下好,通话接通时直接播,不给对方干等。 */
    private fun prefetchGreeting() {
        scope.launch {
            val target = File(cacheDir, "greeting.mp3")
            if (target.length() > 1000) return@launch
            runCatching {
                val app = applicationContext as MikaApp
                val provider = app.providers.providers.value.firstOrNull { it.name.contains("硅基") }
                    ?: return@launch
                val key = app.providers.providerKey(provider.id) ?: return@launch
                val body = kotlinx.serialization.json.buildJsonObject {
                    put("model", kotlinx.serialization.json.JsonPrimitive("FunAudioLLM/CosyVoice2-0.5B"))
                    put("input", kotlinx.serialization.json.JsonPrimitive(AcousticAnswer.greeting(this@AcousticAnswerService)))
                    put("voice", kotlinx.serialization.json.JsonPrimitive("FunAudioLLM/CosyVoice2-0.5B:alex"))
                    put("response_format", kotlinx.serialization.json.JsonPrimitive("mp3"))
                }.toString()
                val request = okhttp3.Request.Builder()
                    .url(provider.baseUrl.trimEnd('/') + "/audio/speech")
                    .addHeader("Authorization", "Bearer " + key)
                    .post(body.toRequestBody("application/json".toMediaType()))
                    .build()
                val response = okhttp3.OkHttpClient().newCall(request).execute()
                if (response.isSuccessful) {
                    response.body?.bytes()?.let { target.writeBytes(it); log("greeting prefetched " + it.size) }
                } else log("prefetch http " + response.code)
            }.onFailure { log("prefetch failed: " + it) }
        }
    }

    private fun answer() {
        if (checkSelfPermission(Manifest.permission.ANSWER_PHONE_CALLS) != PackageManager.PERMISSION_GRANTED) {
            notify(tr(R.string.calls_more_acoustic_answer_failed_title), tr(R.string.calls_more_acoustic_need_phone_permission))
            return
        }
        val telecom = getSystemService(TelecomManager::class.java)
        val result = runCatching { telecom?.acceptRingingCall() }
        log("acceptRingingCall -> " + result.toString())
        result.onFailure { notify(tr(R.string.calls_more_acoustic_answer_failed_title), it.message ?: tr(R.string.calls_more_acoustic_answer_failed)) }
    }

    private fun speaker(on: Boolean) {
        runCatching {
            val am = getSystemService(AudioManager::class.java) ?: return
            am.isSpeakerphoneOn = on
        }
    }

    private fun startRecording() {
        if (record != null) return
        if (checkSelfPermission(android.Manifest.permission.RECORD_AUDIO) != PackageManager.PERMISSION_GRANTED) return
        runCatching {
            val dir = File(filesDir, "acoustic").apply { mkdirs() }
            val name = SimpleDateFormat("yyyyMMdd-HHmmss", Locale.US).format(Date()) + ".wav"
            val file = File(dir, name)
            pendingFile = file
            val rate = 16000
            val min = AudioRecord.getMinBufferSize(rate, android.media.AudioFormat.CHANNEL_IN_MONO,
                android.media.AudioFormat.ENCODING_PCM_16BIT)
            val rec = AudioRecord(MediaRecorder.AudioSource.MIC, rate,
                android.media.AudioFormat.CHANNEL_IN_MONO, android.media.AudioFormat.ENCODING_PCM_16BIT,
                maxOf(min, rate))
            rec.startRecording()
            record = rec
            log("recording started " + name)
            recordJob = scope.launch {
                val pcm = java.io.ByteArrayOutputStream()
                val buf = ByteArray(4096)
                while (isActive) {
                    val n = rec.read(buf, 0, buf.size)
                    if (n > 0) pcm.write(buf, 0, n)
                }
                writeWav(file, pcm.toByteArray(), rate)
            }
        }
    }

    private fun stopRecording() {
        val rec = record ?: return
        record = null
        runCatching { rec.stop(); rec.release() }
        recordJob?.cancel()
        recordJob = null
    }

    private fun writeWav(file: File, pcm: ByteArray, rate: Int) = runCatching {
        FileOutputStream(file).use { out ->
            val len = pcm.size
            val header = java.nio.ByteBuffer.allocate(44).order(java.nio.ByteOrder.LITTLE_ENDIAN)
            header.put("RIFF".toByteArray()); header.putInt(36 + len); header.put("WAVE".toByteArray())
            header.put("fmt ".toByteArray()); header.putInt(16); header.putShort(1); header.putShort(1)
            header.putInt(rate); header.putInt(rate * 2); header.putShort(2); header.putShort(16)
            header.put("data".toByteArray()); header.putInt(len)
            out.write(header.array())
            out.write(pcm)
        }
        transcribeAsync(file)
    }

    /** 通话结束后把录音转成文字,结果写进最新一条通话摘要。 */
    private fun transcribeAsync(file: File) {
        scope.launch {
            val text = runCatching {
                val app = applicationContext as MikaApp
                val wav = file.readBytes()
                val choice = app.speech.choice.value
                val spec = com.wangzan101.mika.voice.SpeechResolver.resolve(
                    choice,
                    com.wangzan101.mika.voice.SystemSpeech.capability(this@AcousticAnswerService, app.speech.systemSilent.value),
                    app.providers.providers.value,
                )
                if (spec !is com.wangzan101.mika.voice.SpeechEngineSpec.Provider) return@runCatching null
                Transcriber(okhttp3.OkHttpClient()).transcribe(
                    spec.provider, app.providers.providerKey(spec.provider.id), spec.model, spec.method, wav, "zh",
                )
            }.getOrNull()
            if (!text.isNullOrBlank()) {
                lastText = text
                File(file.parentFile, file.nameWithoutExtension + ".txt").writeText(text)
                notify(tr(R.string.calls_more_acoustic_transcript_title), text.take(120))
            }
        }
    }

    /** 1.48:号码兜底。EXTRA_INCOMING_NUMBER 在部分 ROM/未读通话记录权限时为空,
     * 退一步读系统通话记录里最近 3 分钟的一条来电。 */
    private fun recentCallerNumber(): String? = runCatching {
        if (checkSelfPermission(android.Manifest.permission.READ_CALL_LOG) != PackageManager.PERMISSION_GRANTED) return@runCatching null
        val since = System.currentTimeMillis() - 3 * 60_000L
        contentResolver.query(
            android.provider.CallLog.Calls.CONTENT_URI,
            arrayOf(android.provider.CallLog.Calls.NUMBER),
            android.provider.CallLog.Calls.DATE + " >= ? AND " + android.provider.CallLog.Calls.TYPE + " = ?",
            arrayOf(since.toString(), android.provider.CallLog.Calls.INCOMING_TYPE.toString()),
            android.provider.CallLog.Calls.DATE + " DESC",
        )?.use { c -> if (c.moveToFirst()) c.getString(0) else null }
    }.getOrNull()

    private fun lastTranscript(): String? = lastText ?: runCatching {
        val dir = File(filesDir, "acoustic")
        dir.listFiles { f -> f.name.endsWith(".txt") }?.maxByOrNull { it.lastModified() }?.readText()
    }.getOrNull()

    private fun notification(text: String): Notification {
        val manager = getSystemService(NotificationManager::class.java)
        manager.createNotificationChannel(
            NotificationChannel(CHANNEL, tr(R.string.ch_acoustic_answer), NotificationManager.IMPORTANCE_LOW),
        )
        return Notification.Builder(this, CHANNEL)
            .setContentTitle(getString(R.string.app_name))
            .setContentText(text)
            .setSmallIcon(android.R.drawable.sym_action_call)
            .setOngoing(true)
            .build()
    }

    private fun notify(title: String, text: String) {
        runCatching {
            val manager = getSystemService(NotificationManager::class.java) ?: return
            manager.notify((System.currentTimeMillis() % 10000).toInt(),
                Notification.Builder(this, CHANNEL)
                    .setContentTitle(title).setContentText(text)
                    .setSmallIcon(android.R.drawable.sym_action_call)
                    .setStyle(Notification.BigTextStyle().bigText(text))
                    .build())
        }
    }

    companion object {
        private const val CHANNEL = "mika_acoustic_answer"
        private const val NOTIFY_ID = 4201
        private var lastText: String? = null

        fun start(context: Context) {
            runCatching {
                context.startForegroundService(Intent(context, AcousticAnswerService::class.java))
            }
        }

        fun stop(context: Context) {
            runCatching { context.stopService(Intent(context, AcousticAnswerService::class.java)) }
        }
    }
}

/** 免提代接的开关与偏好(存在独立的一小份设置里,不动通话主配置)。 */
object AcousticAnswer {
    private const val PREFS = "mika_acoustic"
    private const val ON = "enabled"
    private const val DELAY = "delay_seconds"

    fun enabled(context: Context): Boolean =
        context.getSharedPreferences(PREFS, Context.MODE_PRIVATE).getBoolean(ON, false)

    fun setEnabled(context: Context, on: Boolean) {
        context.getSharedPreferences(PREFS, Context.MODE_PRIVATE).edit().putBoolean(ON, on).apply()
        if (on) AcousticAnswerService.start(context) else AcousticAnswerService.stop(context)
    }

    fun answerDelayMs(context: Context): Int =
        context.getSharedPreferences(PREFS, Context.MODE_PRIVATE).getInt(DELAY, 3) * 1000

    fun greeting(context: Context): String =
        tr(R.string.calls_more_acoustic_greeting_text)

    /** 能不能用:需要负责接听和读状态的权限。 */
    fun available(context: Context): Boolean =
        context.checkSelfPermission(android.Manifest.permission.ANSWER_PHONE_CALLS) == PackageManager.PERMISSION_GRANTED &&
            context.checkSelfPermission(Manifest.permission.READ_PHONE_STATE) == PackageManager.PERMISSION_GRANTED
}
