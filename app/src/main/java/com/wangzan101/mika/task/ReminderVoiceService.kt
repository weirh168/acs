package com.wangzan101.mika.task

import com.wangzan101.mika.compat.AndroidCompat

import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.content.pm.ServiceInfo
import android.media.AudioAttributes
import android.media.AudioManager
import android.media.AudioFormat
import android.media.AudioTrack
import android.media.MediaPlayer
import android.media.RingtoneManager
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
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.takeWhile
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull

/**
 * 把一条「仅提醒」念出来:优先火山实时语音(和 AI 通话同一个音色),连不上或超时退回系统 TTS。
 *
 * 像闹钟一样**重复**:按「定时任务」页设定的间隔念,最多到设定的轮数,
 * 通知上的「已收到」按下就停(机主确认)。走 USAGE_ALARM,通知流被静音也能听见。
 */
class ReminderVoiceService : Service() {
    private val scope = kotlinx.coroutines.CoroutineScope(Dispatchers.Main.immediate + kotlinx.coroutines.SupervisorJob())

    @Volatile
    private var acked = false
    @Volatile private var currentRound = 0

    @Volatile
    private var currentText: String = ""

    /** 正在响的铃声/正在念的音频:确认时当场掐断,不用等这一轮播完。 */
    @Volatile private var chimePlayer: MediaPlayer? = null
    @Volatile private var speechTrack: AudioTrack? = null

    /** 解锁就算「已收到」:闹钟式提醒里,拿起手机解锁本身就是确认。 */
    private val unlockReceiver = object : BroadcastReceiver() {
        override fun onReceive(context: Context?, intent: Intent?) {
            if (intent?.action != Intent.ACTION_USER_PRESENT) return
            if (currentText.isBlank() || acked) return
            if (!ReminderVoice.ackOnUnlock(this@ReminderVoiceService)) return
            acknowledge("unlock")
        }
    }
    private var unlockRegistered = false
    override fun onCreate() {
        super.onCreate()
        ensureChannel()
        val notification = NotificationCompat.Builder(this, CHANNEL)
            .setSmallIcon(R.drawable.ic_notification)
            .setContentTitle(getString(R.string.reminder_voice_channel))
            .setContentText(getString(R.string.reminder_voice_running))
            .setOngoing(true)
            .setSilent(true)
            .addAction(0, getString(R.string.reminder_voice_ack), ackIntent())
            .build()
        if (AndroidCompat.needsForegroundServiceType()) {
            startForeground(NOTIFICATION_ID, notification, AndroidCompat.foregroundServiceTypeSpecialUse())
        } else {
            startForeground(NOTIFICATION_ID, notification)
        }
        // 解锁监听:闹钟式提醒里,机主拿起手机解锁就等于确认
        runCatching {
            registerReceiver(unlockReceiver, IntentFilter(Intent.ACTION_USER_PRESENT))
            unlockRegistered = true
        }.onFailure { Log.w(TAG, "could not listen for unlock: ${it.javaClass.simpleName}") }
    }

    /**
     * 记为「已收到」:停掉正在响的铃声和正在念的语音,并把通知撤掉。
     * 三个来源共用同一条路径:通知上的「已收到」、解锁手机、以及服务被再次通知确认。
     */
    private fun acknowledge(source: String) {
        if (acked) return
        acked = true
        ReminderVoiceTestReceiver.probe(applicationContext, "acked by $source")
        runCatching { chimePlayer?.stop() }
        runCatching { speechTrack?.stop() }
        runCatching {
            runCatching { ReminderRun.remember(applicationContext, currentRound, true, currentText) }
        }
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        if (intent?.action == ACTION_ACK) {
            // 通知上的「已收到」:和解锁确认走同一条路径
            acknowledge("user")
            stopSelf()
            return START_NOT_STICKY
        }
        val text = intent?.let { ReminderVoice.textOf(it) }?.let { ReminderSpeech.normalize(it) }
        if (text.isNullOrBlank()) {
            stopSelf(startId)
            return START_NOT_STICKY
        }
        if (text != currentText) {
            acked = false
            currentText = text
        }
        val preview = intent?.let { ReminderVoice.previewOf(it) } == true
        val followUp = intent?.let { ReminderVoice.followUpOf(it) } == true
        scope.launch { runRounds(text, startId, preview = preview, followUp = followUp) }
        return START_NOT_STICKY
    }

    /** 重复播报:念一轮 → 等一轮 → 再念,直到机主确认、次数用完或服务被停。[preview] 只念一轮。 */
    private suspend fun runRounds(text: String, startId: Int, preview: Boolean = false, followUp: Boolean = false) {
        ReminderVoiceTestReceiver.probe(applicationContext, if (preview) "preview text=$text" else "speak text=$text")
        // 先确认闹钟音量够大:很多人把音量调到很低,USAGE_ALARM 也会跟着小
        val audio = getSystemService(AudioManager::class.java)
        val savedAlarm = runCatching { audio?.getStreamVolume(AudioManager.STREAM_ALARM) }.getOrNull() ?: -1
        runCatching {
            if (audio != null && savedAlarm >= 0) {
                val max = audio.getStreamMaxVolume(AudioManager.STREAM_ALARM)
                val target = maxOf(1, max * 80 / 100)
                // 读到的值总记一笔:确认这条路径真的跑了(设备本来就够大时不会改动)
                ReminderVoiceTestReceiver.probe(applicationContext, "alarm volume now=$savedAlarm max=$max target=$target")
                if (savedAlarm < target) {
                    audio.setStreamVolume(AudioManager.STREAM_ALARM, target, 0)
                    ReminderVoiceTestReceiver.probe(applicationContext, "alarm volume raised to $target")
                }
            }
        }
        var round = 0
        val limit = if (preview) 1 else ReminderVoice.rounds(applicationContext)
        while (!acked && round < limit) {
            round++
            currentRound = round
            notifyRound(round)
            ReminderVoiceTestReceiver.probe(applicationContext, "round=$round")
            // 先响 5 秒系统铃声(闹钟铃声优先),再念具体内容
            playChime()
            val spoken = runCatching { speakRealtime(text) }.getOrElse {
                Log.w(TAG, "realtime reminder voice failed: ${it.javaClass.simpleName}")
                false
            }
            if (!spoken) {
                ReminderVoiceTestReceiver.probe(applicationContext, "round=$round fallback tts")
                runCatching { speakSystemTts(text) }
            }
            if (acked || round >= limit) break
            // 等下一轮,期间随时可以被打断
            val until = System.currentTimeMillis() + ReminderVoice.gapSeconds(applicationContext) * 1000L
            while (System.currentTimeMillis() < until && !acked) delay(200)
        }
        // 还原闹钟音量(只还原我们调高的那种)
        runCatching {
            if (audio != null && savedAlarm >= 0) audio.setStreamVolume(AudioManager.STREAM_ALARM, savedAlarm, 0)
        }
        ReminderVoiceTestReceiver.probe(applicationContext, "rounds done=${round} acked=$acked")
        // 响完仍没人确认:过一会儿再补一次(闹钟的贪睡语义);补响的那次不再排下一次
        if (!acked && !preview && !followUp) {
            val minutes = ReminderVoice.followUpMinutes(applicationContext)
            if (minutes > 0) ReminderFollowUpReceiver.schedule(applicationContext, text, minutes)
        }
        // 给设置页「上次提醒」留一句摘要:响了几轮、有没有被确认
        runCatching {
            com.wangzan101.mika.task.ReminderRun.remember(applicationContext, round, acked, currentText)
        }
        ReminderVoiceTestReceiver.disarm()
        stopSelf(startId)
    }

    private fun ackIntent(): PendingIntent {
        val intent = Intent(this, ReminderVoiceService::class.java).setAction(ACTION_ACK)
        return PendingIntent.getService(
            this, ACK_REQUEST_CODE, intent,
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
        )
    }

    private fun notifyRound(round: Int) {
        val manager = getSystemService(NotificationManager::class.java) ?: return
        val notification = NotificationCompat.Builder(this, CHANNEL)
            .setSmallIcon(R.drawable.ic_notification)
            .setContentTitle(currentText.ifBlank { getString(R.string.reminder_voice_channel) })
            .setContentText(getString(R.string.reminder_voice_round, round, ReminderVoice.rounds(applicationContext)))
            .setOngoing(true)
            .setSilent(true)
            .setOnlyAlertOnce(true)
            .addAction(0, getString(R.string.reminder_voice_ack), ackIntent())
            .build()
        runCatching { manager.notify(NOTIFICATION_ID, notification) }
    }

    override fun onDestroy() {
        scope.coroutineContext[kotlinx.coroutines.Job]?.cancel()
        if (unlockRegistered) runCatching { unregisterReceiver(unlockReceiver) }
        super.onDestroy()
    }

    override fun onBind(intent: Intent?): IBinder? = null

    /** 复用通话那套实时语音:同一份凭证、同一个音色;播一轮就关。 */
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
            speechTrack = built
            ReminderVoiceTestReceiver.probe(applicationContext, "track state=${built.state} play=${built.playState} buf=${built.bufferSizeInFrames}f rate=$rate")
            built.play()
            var bytes = 0
            withTimeoutOrNull(PLAY_TIMEOUT_MS) {
                session.events
                    .takeWhile { !acked && it !is VolcRealtimeEvent.AssistantAudioEnded && it !is VolcRealtimeEvent.Closed }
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
            ReminderVoiceTestReceiver.probe(applicationContext, "realtime bytes=$bytes")
            bytes > 0
        } finally {
            runCatching { track?.release() }
            session.close()
        }
    }

    /** 每轮开头响 5 秒手机自带的铃声;取不到铃声就静默跳过,不影响后面的朗读。 */
    /** 每轮开头响 15 秒手机自带的铃声;用户可在定时任务页换铃声或关掉。 */
    private suspend fun playChime() = withContext(Dispatchers.IO) {
        val chimeMs = ReminderVoice.chimeSeconds(applicationContext) * 1000L
        val chosen = ReminderVoice.ringtoneUri(applicationContext)
        if (chosen == ReminderVoice.SILENT) return@withContext
        val uri = when {
            chosen != null -> runCatching { android.net.Uri.parse(chosen) }.getOrNull()
            else -> {
                val manager = RingtoneManager(applicationContext)
                manager.getRingtoneUri(RingtoneManager.TYPE_ALARM)
                    ?: RingtoneManager.getActualDefaultRingtoneUri(applicationContext, RingtoneManager.TYPE_ALARM)
                    ?: RingtoneManager.getActualDefaultRingtoneUri(applicationContext, RingtoneManager.TYPE_RINGTONE)
            }
        } ?: return@withContext
        var player: MediaPlayer? = null
        try {
            player = MediaPlayer().apply {
                chimePlayer = this
                setAudioAttributes(
                    AudioAttributes.Builder()
                        .setUsage(AudioAttributes.USAGE_ALARM)
                        .setContentType(AudioAttributes.CONTENT_TYPE_SONIFICATION)
                        .build(),
                )
                setDataSource(applicationContext, uri)
                isLooping = true
                prepare()
                start()
            }
            ReminderVoiceTestReceiver.probe(applicationContext, "chime start ${chimeMs}ms ${uri.lastPathSegment} chosen=$chosen")
            // 分小段等,机主一确认就立刻停(不用等满 15 秒)
            var waited = 0L
            while (waited < chimeMs && !acked) {
                delay(100)
                waited += 100
            }
        } catch (e: Exception) {
            Log.w(TAG, "chime failed: ${e.javaClass.simpleName}")
            ReminderVoiceTestReceiver.probe(applicationContext, "chime failed: ${e.javaClass.simpleName}")
        } finally {
            chimePlayer = null
            runCatching { player?.stop() }
            runCatching { player?.release() }
        }
    }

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
                    .setUsage(AudioAttributes.USAGE_ALARM)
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
            ReminderVoiceTestReceiver.probe(theContext, "tts engine=${engine ?: "default"}")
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
                    .setUsage(AudioAttributes.USAGE_ALARM)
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
        if (!AndroidCompat.supportsNotificationChannels()) return
        val manager = getSystemService(NotificationManager::class.java)
        val existing = manager.getNotificationChannel(CHANNEL)
        if (existing != null) {
            // 老版本建的是 LOW(不弹横幅),系统不会自动升级,这里主动改一次
            if (existing.importance < NotificationManager.IMPORTANCE_HIGH) {
                existing.importance = NotificationManager.IMPORTANCE_HIGH
            }
            return
        }
        manager.createNotificationChannel(
            NotificationChannel(CHANNEL, getString(R.string.reminder_voice_channel), NotificationManager.IMPORTANCE_HIGH)
                .apply { setShowBadge(false) },
        )
    }

    companion object {
        const val ACTION_ACK = "com.wangzan101.mika.action.REMINDER_ACK"
        private const val TAG = "MikaReminderVoice"
        /** 提醒通道 id:设置页跳通道、自检卡查「允许打扰」都要用。 */
        const val CHANNEL_ID = "reminder_voice"
        private const val CHANNEL = CHANNEL_ID
        private const val NOTIFICATION_ID = 0x52454D
        private const val ACK_REQUEST_CODE = 0x5245
        private const val UTTERANCE_ID = "mika-reminder"
        private const val PLAY_TIMEOUT_MS = 20_000L
        private const val TTS_TIMEOUT_MS = 20_000L
        // 响铃时长、间隔、轮数都改成可在「定时任务」页调,默认见 ReminderVoice

        /** 最多念几轮,念完不再打扰(机主一直没确认时)。 */

        private const val SYSTEM_PROMPT = "你是一个提醒播报员。只把用户给你的那一条提醒原样读出来,不要寒暄、不要解释、不要追问。"
        private val KNOWN_TTS_ENGINES = listOf(
            // 这台荣耀的引擎(tts_default_synth 为 null,必须点名);其余是常见机型
            "com.hihonor.voiceengine",
            "com.hihonor.aipluginengine",
            "com.iflytek.speechsuite",
            "com.hihonor.magicvoice",
            "com.huawei.hiai",
            "com.huawei.hms.tts",
            "com.google.android.tts",
        )
    }
}
