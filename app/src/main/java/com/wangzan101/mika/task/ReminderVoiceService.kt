package com.wangzan101.mika.task

import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.Service
import android.content.Intent
import android.content.pm.ServiceInfo
import android.media.AudioAttributes
import android.media.AudioFormat
import android.media.AudioTrack
import android.os.Build
import android.os.IBinder
import android.speech.tts.TextToSpeech
import android.speech.tts.UtteranceProgressListener
import android.util.Log
import androidx.core.app.NotificationCompat
import com.wangzan101.mika.R
import com.wangzan101.mika.calls.CallSettings
import com.wangzan101.mika.calls.CallVoiceProfile
import com.wangzan101.mika.calls.CallVoiceProfileStore
import com.wangzan101.mika.calls.VolcRealtimeEvent
import com.wangzan101.mika.calls.VolcRealtimeProvider
import com.wangzan101.mika.core.trigger.ReminderSpeech
import java.util.Locale
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.takeWhile
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull

/**
 * 把一条「仅提醒」念出来:优先火山实时语音(和 AI 通话同一个音色),连不上或超时退回系统 TTS。
 *
 * 为什么是前台服务:闹钟由广播唤起,在广播里连 WebSocket 再播十秒会被判 ANR;
 * 前台服务带一条低优先级通知,播完立刻 stopSelf。
 */
class ReminderVoiceService : Service() {
    private val scope = kotlinx.coroutines.CoroutineScope(Dispatchers.Main.immediate + kotlinx.coroutines.SupervisorJob())

    override fun onCreate() {
        super.onCreate()
        ensureChannel()
        val notification = NotificationCompat.Builder(this, CHANNEL)
            .setSmallIcon(R.drawable.ic_notification)
            .setContentTitle(getString(R.string.reminder_voice_channel))
            .setContentText(getString(R.string.reminder_voice_running))
            .setOngoing(true)
            .setSilent(true)
            .build()
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.UPSIDE_DOWN_CAKE) {
            startForeground(NOTIFICATION_ID, notification, ServiceInfo.FOREGROUND_SERVICE_TYPE_SPECIAL_USE)
        } else {
            startForeground(NOTIFICATION_ID, notification)
        }
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        val text = intent?.let { ReminderVoice.textOf(it) }?.let { ReminderSpeech.normalize(it) }
        if (text.isNullOrBlank()) {
            stopSelf(startId)
            return START_NOT_STICKY
        }
        scope.launch {
            Log.i(TAG, "reminder voice begin: ${text.length} chars")
            ReminderVoiceTestReceiver.probe(applicationContext, "speak text=$text")
            ReminderVoiceTestReceiver.probe(applicationContext, "service begin")
            val spoken = runCatching { speakRealtime(text) }.getOrElse {
                Log.w(TAG, "realtime reminder voice failed: ${it.javaClass.simpleName}")
                false
            }
            Log.i(TAG, "realtime spoken=$spoken")
            ReminderVoiceTestReceiver.probe(applicationContext, "realtime spoken=$spoken")
            if (!spoken) Log.i(TAG, "falling back to system tts")
            ReminderVoiceTestReceiver.probe(applicationContext, "spoken=$spoken")
            if (!spoken) runCatching { speakSystemTts(text) }
            ReminderVoiceTestReceiver.disarm()
            stopSelf(startId)
        }
        return START_NOT_STICKY
    }

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onDestroy() {
        scope.coroutineContext[kotlinx.coroutines.Job]?.cancel()
        super.onDestroy()
    }

    /** 复用通话那套实时语音:同一份凭证、同一个音色;只为播一句,播完就关。 */
    private suspend fun speakRealtime(text: String): Boolean = withContext(Dispatchers.IO) {
        val activeId = CallSettings.create(this@ReminderVoiceService).state.value.activeVoiceProfileId
        val store = CallVoiceProfileStore.create(this@ReminderVoiceService)
        val profile = store.get(activeId) ?: store.get(CallVoiceProfile.DEFAULT_ID) ?: return@withContext false
        val credentials = store.credentials(profile.id) ?: return@withContext false
        val session = VolcRealtimeProvider().connect(profile, credentials, SYSTEM_PROMPT)
        var track: AudioTrack? = null
        try {
            if (!session.sendGreeting(text)) return@withContext false
            val rate = session.outputSampleRate
            val built = buildTrack(rate)
            track = built
            built.play()
            ReminderVoiceTestReceiver.probe(applicationContext, "track state=${built.state} play=${built.playState} buf=${built.bufferSizeInFrames}f rate=$rate")
            var bytes = 0
            withTimeoutOrNull(PLAY_TIMEOUT_MS) {
                session.events
                    .takeWhile { it !is VolcRealtimeEvent.AssistantAudioEnded && it !is VolcRealtimeEvent.Closed }
                    .collect { event ->
                        when (event) {
                            is VolcRealtimeEvent.Audio -> {
                            val wrote = built.write(event.pcm, 0, event.pcm.size)
                            if (wrote > 0) bytes += wrote
                            if (wrote < 0) ReminderVoiceTestReceiver.probe(applicationContext, "track write failed=$wrote")
                            }
                            is VolcRealtimeEvent.Failed -> throw event.error
                            else -> Unit
                        }
                    }
            }
            // 等最后一段播完,别把尾巴截掉
            // 等扬声器把缓冲里的音频真正放完(24kHz/16bit 单声道,一帧两字节),否则会截尾,也读不到表头
            // 补一小段静音把缓冲推满:这台 ROM 上短音频(不足 1 秒缓冲)不补就会一直不出声
            val padFrames = rate * 3 / 10
            val silence = ByteArray(padFrames * 2)
            val padded = runCatching { built.write(silence, 0, silence.size) }.getOrDefault(0)
            ReminderVoiceTestReceiver.probe(applicationContext, "pad written=$padded")
            // 按音频长度等它放完(短音频的表头在这台机上不可靠,只能当优化条件);24kHz/16bit 单声道
            val totalFrames = bytes / 2
            val expectedMs = if (rate > 0) totalFrames.toLong() * 1000L / rate else 1000L
            val deadline = System.currentTimeMillis() + expectedMs + 400L
            while (System.currentTimeMillis() < deadline) {
                val played = runCatching { built.playbackHeadPosition }.getOrDefault(0)
                if (played >= totalFrames) break
                Thread.sleep(40)
            }
            ReminderVoiceTestReceiver.probe(applicationContext, "played frames=${runCatching { built.playbackHeadPosition }.getOrDefault(0)} of $totalFrames waited=${expectedMs}ms")
            runCatching { built.stop(); built.flush() }
            Log.i(TAG, "realtime audio bytes=$bytes")
            ReminderVoiceTestReceiver.probe(applicationContext, "realtime bytes=$bytes")
            bytes > 0
        } finally {
            runCatching { track?.release() }
            session.close()
        }
    }

    /** 系统 TTS:音色一般,但离线、零成本,实时语音失败时兜底。 */
    /** 系统 TTS 兜底。这台荣耀 `tts_default_synth` 是 null:直接 new TextToSpeech 会初始化失败,
     *  所以先按已知引擎名逐个试,最后才用默认引擎(和 AcousticAnswer 的做法一致)。 */
    private suspend fun speakSystemTts(text: String): Boolean = withContext(Dispatchers.IO) {
        for (engine in KNOWN_TTS_ENGINES + listOf(null)) {
            if (trySystemTts(text, engine)) return@withContext true
        }
        Log.w(TAG, "no usable tts engine")
        false
    }

    private fun trySystemTts(text: String, engine: String?): Boolean = runCatching {
        val theContext = applicationContext
        val ready = CountDownLatch(1)
        var ok = false
        val tts = if (engine == null) {
            TextToSpeech(this) { status -> ok = status == TextToSpeech.SUCCESS; ready.countDown() }
        } else {
            TextToSpeech(this, { status -> ok = status == TextToSpeech.SUCCESS; ready.countDown() }, engine)
        }
        try {
            if (!ready.await(4, TimeUnit.SECONDS) || !ok) return@runCatching false
            val lang = tts.setLanguage(Locale.SIMPLIFIED_CHINESE)
            if (lang == TextToSpeech.LANG_MISSING_DATA || lang == TextToSpeech.LANG_NOT_SUPPORTED) {
                return@runCatching false
            }
            tts.setAudioAttributes(
                AudioAttributes.Builder()
                    .setUsage(AudioAttributes.USAGE_NOTIFICATION)
                    .setContentType(AudioAttributes.CONTENT_TYPE_SPEECH)
                    .build(),
            )
            val done = CountDownLatch(1)
            tts.setOnUtteranceProgressListener(object : UtteranceProgressListener() {
                override fun onStart(utteranceId: String?) { ReminderVoiceTestReceiver.probe(theContext, "tts start") }
                override fun onDone(utteranceId: String?) { ReminderVoiceTestReceiver.probe(theContext, "tts done"); done.countDown() }
                @Deprecated("legacy signature") override fun onError(utteranceId: String?) = done.countDown()
                override fun onError(utteranceId: String?, errorCode: Int) = done.countDown()
            })
            Log.i(TAG, "system tts engine=${engine ?: "default"}")
            ReminderVoiceTestReceiver.probe(applicationContext, "tts engine=${engine ?: "default"}")
            tts.speak(text, TextToSpeech.QUEUE_FLUSH, null, UTTERANCE_ID)
            done.await(TTS_TIMEOUT_MS, TimeUnit.MILLISECONDS)
            true
        } finally {
            runCatching { tts.stop(); tts.shutdown() }
        }
    }.getOrElse {
        Log.w(TAG, "system tts failed on ${engine ?: "default"}: ${it.javaClass.simpleName}")
        false
    }

    private fun buildTrack(rateHz: Int): AudioTrack {
        val min = AudioTrack.getMinBufferSize(
            rateHz, AudioFormat.CHANNEL_OUT_MONO, AudioFormat.ENCODING_PCM_16BIT,
        ).coerceAtLeast(rateHz)
        return AudioTrack.Builder()
            .setAudioAttributes(
                AudioAttributes.Builder()
                    .setUsage(AudioAttributes.USAGE_NOTIFICATION)
                    .setContentType(AudioAttributes.CONTENT_TYPE_SPEECH)
                    .build(),
            )
            .setAudioFormat(
                AudioFormat.Builder()
                    .setEncoding(AudioFormat.ENCODING_PCM_16BIT)
                    .setSampleRate(rateHz)
                    .setChannelMask(AudioFormat.CHANNEL_OUT_MONO)
                    .build(),
            )
            .setBufferSizeInBytes(min * 2)
            .setTransferMode(AudioTrack.MODE_STREAM)
            .build()
    }

    private fun ensureChannel() {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.O) return
        val manager = getSystemService(NotificationManager::class.java)
        if (manager.getNotificationChannel(CHANNEL) != null) return
        manager.createNotificationChannel(
            NotificationChannel(CHANNEL, getString(R.string.reminder_voice_channel), NotificationManager.IMPORTANCE_LOW)
                .apply { setShowBadge(false) },
        )
    }

    private companion object {
        const val TAG = "MikaReminderVoice"
        const val CHANNEL = "reminder_voice"
        const val NOTIFICATION_ID = 0x52454D
        const val UTTERANCE_ID = "mika-reminder"
        const val PLAY_TIMEOUT_MS = 20_000L
        const val TTS_TIMEOUT_MS = 20_000L
        const val SYSTEM_PROMPT = "你是一个提醒播报员。只把用户给你的那一条提醒原样读出来,不要寒暄、不要解释、不要追问。"
        val KNOWN_TTS_ENGINES = listOf(
            // 这台荣耀的引擎(tts_default_synth 为 null,必须点名);其余是常见机型
            "com.hihonor.voiceengine",
            "com.hihonor.aipluginengine",
            "com.iflytek.speechsuite",
            "com.hihonor.magicvoice",
            "com.google.android.tts",
        )
    }
}
