package com.wangzan101.mika.wechat

import android.content.Context
import android.media.AudioAttributes
import android.media.AudioDeviceInfo
import android.media.AudioFormat
import android.media.AudioManager
import android.media.AudioTrack
import android.os.Build
import android.speech.tts.TextToSpeech
import android.speech.tts.UtteranceProgressListener
import java.io.File
import java.util.Locale
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit

/**
 * 让微信通话的对端听到开场白。
 *
 * 微信 VoIP 没有可注入的电信上行(那是普通电话走 helper 的路子),所以只能走**声学**:
 * 把开场白 PCM 从手机扬声器/听筒放出来,靠本机麦克风收进微信上行。
 * 微信用软件 AEC,参考的是它自己的播放,我们这条独立 AudioTrack 不在参考里,不会被完全抵消。
 *
 * 播出方式由 [WeChatCallPrefs.greetingMode] 决定:
 * - [GreetingMode.SOFT](默认):走**听筒** + 软件增益压小声,本地基本听不到,对方多半还能听到;
 * - [GreetingMode.LOUD]:扬声器 + 音量顶满(3.25 的原有行为),对方最清楚、本地也最响;
 * - [GreetingMode.SILENT]:完全不发声,只把来电接起来。
 */
object WeChatGreeting {
    private const val CACHE = "wx-greeting.wav"

    /** 轻音模式的软件增益:约 −10 dB。系统音量柱不参与,换机型/被微信改音量都不影响。 */
    private const val SOFT_GAIN = 0.32f

    /** 开场白默认文案;用户在设置里改了之后以 [WeChatCallPrefs.greetingText] 为准。 */
    const val TEXT = WeChatCallPrefs.DEFAULT_GREETING

    enum class Spoken { DONE, SILENT, FAILED }

    /** App 启动时后台预合成,避免来电时 TTS 合成拖十几秒、对方已经挂了。 */
    fun warm(context: Context) {
        Thread {
            runCatching { synthesized(context.applicationContext, TEXT) }
        }.start()
    }

    fun speak(context: Context, text: String): Spoken {
        val app = context.applicationContext
        val mode = WeChatCallPrefs.forContext(app).greetingMode
        if (mode == GreetingMode.SILENT) {
            log(app, "greeting skipped: mode=silent")
            return Spoken.SILENT
        }
        return runCatching { speakWith(app, text, mode) }.getOrDefault(Spoken.FAILED)
    }

    private fun speakWith(context: Context, text: String, mode: GreetingMode): Spoken {
        val am = context.getSystemService(AudioManager::class.java)
        // 播报要把音量顶起来才有机会被对端听到,但播完必须还回去:
        // 3.25 是不还原的,一次代接之后用户的媒体音量就永久停在最大。
        val saved = VolumeSnapshot.of(am)
        try {
            val speaker = mode == GreetingMode.LOUD
            if (speaker) {
                runCatching {
                    am?.setStreamVolume(AudioManager.STREAM_MUSIC, am?.getStreamMaxVolume(AudioManager.STREAM_MUSIC) ?: 0, 0)
                    am?.setStreamVolume(AudioManager.STREAM_VOICE_CALL, am?.getStreamMaxVolume(AudioManager.STREAM_VOICE_CALL) ?: 0, 0)
                }
            }
            val armed = if (speaker) armSpeaker(context, am) else armEarpiece(am)
            // 微信在接通后的头一两秒还会按它自己的状态改路由,arm 一次经常被改回去(实测 routed=false、speaker=true)。
            // 轻音档在整段播报期间每 80ms 重新抢一次听筒,别让声音从扬声器出来。
            val keeper = if (speaker) null else keepEarpiece(am)
            log(context, "arm mode=" + mode + " routed=" + armed + " am=" + am?.mode +
                " music=" + am?.getStreamVolume(AudioManager.STREAM_MUSIC) + "/" + am?.getStreamMaxVolume(AudioManager.STREAM_MUSIC) +
                " devs=" + runCatching { am?.availableCommunicationDevices?.map { it.type } }.getOrNull())

            val raw = synthesized(context, text) ?: bundled(context) ?: return Spoken.FAILED
            val bytes = if (speaker) raw.bytes else PcmGain.apply(raw.bytes, SOFT_GAIN)
            val format = AudioFormat.Builder()
                .setSampleRate(raw.rate)
                .setEncoding(AudioFormat.ENCODING_PCM_16BIT)
                .setChannelMask(if (raw.channels >= 2) AudioFormat.CHANNEL_OUT_STEREO else AudioFormat.CHANNEL_OUT_MONO)
                .build()
            // 媒体流:微信的软件 AEC 只参考它自己播的声音;硬件 AEC 一般只参考通话下行。
            // 媒体流走另一条混音路径,不容易被当成回声消掉;通话流反而容易进 AEC 参考。
            val track = AudioTrack.Builder()
                .setAudioAttributes(
                    AudioAttributes.Builder()
                        .setUsage(AudioAttributes.USAGE_MEDIA)
                        .setContentType(AudioAttributes.CONTENT_TYPE_SPEECH)
                        .build(),
                )
                .setAudioFormat(format)
                .setTransferMode(AudioTrack.MODE_STREAM)
                .build()
            // 显式钉到目标设备:轻音钉听筒,响亮钉扬声器——媒体流默认跟媒体路由,通话中会被带走
            val want = if (speaker) AudioDeviceInfo.TYPE_BUILTIN_SPEAKER else AudioDeviceInfo.TYPE_BUILTIN_EARPIECE
            runCatching {
                val dev = am?.getDevices(AudioManager.GET_DEVICES_OUTPUTS)?.firstOrNull { it.type == want }
                if (dev != null) track.setPreferredDevice(dev)
            }
            track.play()
            val gainText = if (speaker) "1.0" else SOFT_GAIN.toString()
            log(context, "track mode=" + mode + " gain=" + gainText +
                " route=" + runCatching { track.routedDevice?.type }.getOrNull())
            var off = 0
            while (off < bytes.size) {
                val n = track.write(bytes, off, minOf(3200, bytes.size - off))
                if (n <= 0) break
                off += n
            }
            // write 是阻塞的,已经按播放速率走完;只留一点尾巴,别再整个时长睡一遍
            Thread.sleep(500)
            runCatching { track.stop(); track.release() }
            runCatching { keeper?.interrupt() }
            log(context, "greeting done mode=" + mode + " bytes=" + bytes.size + " rate=" + raw.rate +
                " speaker=" + am?.isSpeakerphoneOn +
                " commDev=" + runCatching { am?.communicationDevice?.type }.getOrNull() +
                " route=" + runCatching { track.routedDevice?.type }.getOrNull())
            return Spoken.DONE
        } finally {
            saved.restore(am)
        }
    }

    /** 播报前的音量快照:只还原「我们改过的那两条流」。 */
    private class VolumeSnapshot(
        private val music: Int,
        private val musicMax: Int,
        private val voice: Int,
        private val voiceMax: Int,
    ) {
        fun restore(am: AudioManager?) {
            if (am == null) return
            runCatching {
                if (music in 0..musicMax) am.setStreamVolume(AudioManager.STREAM_MUSIC, music, 0)
                if (voice in 0..voiceMax) am.setStreamVolume(AudioManager.STREAM_VOICE_CALL, voice, 0)
            }
        }

        companion object {
            fun of(am: AudioManager?): VolumeSnapshot = VolumeSnapshot(
                music = runCatching { am?.getStreamVolume(AudioManager.STREAM_MUSIC) }.getOrNull() ?: -1,
                musicMax = runCatching { am?.getStreamMaxVolume(AudioManager.STREAM_MUSIC) }.getOrNull() ?: -1,
                voice = runCatching { am?.getStreamVolume(AudioManager.STREAM_VOICE_CALL) }.getOrNull() ?: -1,
                voiceMax = runCatching { am?.getStreamMaxVolume(AudioManager.STREAM_VOICE_CALL) }.getOrNull() ?: -1,
            )
        }
    }

    /**
     * 把通话路由切到扬声器。`isSpeakerphoneOn` 在微信通话里经常设了立刻被改回 false
     * (实测 arm 时读回 false,声音走了听筒),所以 API 31+ 再显式 setCommunicationDevice。
     */
    private fun armSpeaker(context: Context, am: AudioManager?): Boolean {
        if (am == null) return false
        var on = false
        repeat(8) {
            runCatching { am.isSpeakerphoneOn = true }
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
                runCatching {
                    val spk = am.availableCommunicationDevices
                        .firstOrNull { it.type == AudioDeviceInfo.TYPE_BUILTIN_SPEAKER }
                    if (spk != null && am.communicationDevice?.type != AudioDeviceInfo.TYPE_BUILTIN_SPEAKER) {
                        am.setCommunicationDevice(spk)
                    }
                }
            }
            on = runCatching { am.isSpeakerphoneOn }.getOrDefault(false) ||
                (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S &&
                    runCatching { am.communicationDevice?.type }.getOrNull() == AudioDeviceInfo.TYPE_BUILTIN_SPEAKER)
            if (on) return true
            Thread.sleep(120)
        }
        return on
    }

    /**
     * 播报期间每 80ms 抢一次听筒:微信会按它自己的扬声器状态把路由改回去,只 arm 一次不够。
     * 返回的线程由调用方在播报结束时 interrupt。
     */
    private fun keepEarpiece(am: AudioManager?): Thread? {
        if (am == null) return null
        val thread = Thread {
            try {
                while (!Thread.currentThread().isInterrupted) {
                    runCatching { am.isSpeakerphoneOn = false }
                    if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
                        runCatching {
                            if (am.communicationDevice?.type != AudioDeviceInfo.TYPE_BUILTIN_EARPIECE) {
                                am.availableCommunicationDevices
                                    .firstOrNull { it.type == AudioDeviceInfo.TYPE_BUILTIN_EARPIECE }
                                    ?.let { am.setCommunicationDevice(it) }
                            }
                        }
                    }
                    Thread.sleep(80)
                }
            } catch (_: InterruptedException) {
            } catch (_: Throwable) {
            }
        }
        thread.isDaemon = true
        thread.start()
        return thread
    }

    /**
     * 轻音:把通话路由切到听筒。微信会在接听时把路由推到扬声器,所以同样要重试几次,
     * 并且以 `communicationDevice` 为准(它比 `isSpeakerphoneOn` 可靠)。
     */
    private fun armEarpiece(am: AudioManager?): Boolean {
        if (am == null) return false
        repeat(8) {
            runCatching { am.isSpeakerphoneOn = false }
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
                runCatching {
                    val ear = am.availableCommunicationDevices
                        .firstOrNull { it.type == AudioDeviceInfo.TYPE_BUILTIN_EARPIECE }
                    if (ear != null && am.communicationDevice?.type != AudioDeviceInfo.TYPE_BUILTIN_EARPIECE) {
                        am.setCommunicationDevice(ear)
                    }
                }
                if (runCatching { am.communicationDevice?.type }.getOrNull() == AudioDeviceInfo.TYPE_BUILTIN_EARPIECE) return true
            } else {
                if (runCatching { am.isSpeakerphoneOn }.getOrDefault(true).not()) return true
            }
            Thread.sleep(120)
        }
        return Build.VERSION.SDK_INT >= Build.VERSION_CODES.S &&
            runCatching { am.communicationDevice?.type }.getOrNull() == AudioDeviceInfo.TYPE_BUILTIN_EARPIECE
    }

    /** 优先用 TTS 合成原本文案并缓存;失败返回 null。 */
    private fun synthesized(context: Context, text: String): Pcm? {
        val f = File(context.cacheDir, CACHE)
        if (f.length() > 2048) readWav(f)?.let { return it }
        for (engine in listOf<String?>(null, "com.hihonor.magicvoice", "com.iflytek.speechsuite")) {
            val ready = CountDownLatch(1)
            var ok = false
            val tts = runCatching {
                if (engine == null) TextToSpeech(context) { s -> ok = s == TextToSpeech.SUCCESS; ready.countDown() }
                else TextToSpeech(context, { s -> ok = s == TextToSpeech.SUCCESS; ready.countDown() }, engine)
            }.getOrNull() ?: continue
            if (!ready.await(3, TimeUnit.SECONDS) || !ok) {
                runCatching { tts.shutdown() }
                continue
            }
            val lang = runCatching { tts.setLanguage(Locale.SIMPLIFIED_CHINESE) }.getOrDefault(-1)
            if (lang == TextToSpeech.LANG_MISSING_DATA || lang == TextToSpeech.LANG_NOT_SUPPORTED) {
                runCatching { tts.shutdown() }
                continue
            }
            val done = CountDownLatch(1)
            val doneOk = java.util.concurrent.atomic.AtomicBoolean(false)
            tts.setOnUtteranceProgressListener(object : UtteranceProgressListener() {
                override fun onStart(id: String?) {}
                override fun onDone(id: String?) {
                    doneOk.set(true)
                    done.countDown()
                }
                @Deprecated("Deprecated in Java")
                override fun onError(id: String?) {
                    done.countDown()
                }
            })
            val tmp = File(context.cacheDir, CACHE + ".tmp")
            runCatching { tmp.delete() }
            runCatching { tts.synthesizeToFile(text, null, tmp, "wx-greeting") }
            done.await(8, TimeUnit.SECONDS)
            runCatching { tts.shutdown() }
            if (doneOk.get() && tmp.length() > 2048) {
                runCatching { tmp.renameTo(f) }
                readWav(f)?.let { return it }
            }
            runCatching { tmp.delete() }
        }
        log(context, "tts synthesize failed, fallback to bundled")
        return null
    }

    /** 内置录音兜底(与普通电话声学兜底同一段)。 */
    private fun bundled(context: Context): Pcm? = runCatching {
        val bytes = context.assets.open("call/greeting_zh.wav").use { it.readBytes() }
        val off = findData(bytes) ?: return null
        Pcm(bytes.copyOfRange(off, bytes.size), 16000, 1)
    }.getOrNull()

    private data class Pcm(val bytes: ByteArray, val rate: Int, val channels: Int)

    private fun readWav(f: File): Pcm? = runCatching {
        val all = f.readBytes()
        if (all.size < 44) return null
        var i = 12
        var rate = 16000
        var ch = 1
        var dataOff = -1
        while (i + 8 <= all.size) {
            val id = String(all, i, 4, Charsets.US_ASCII)
            val size = le32(all, i + 4)
            val body = i + 8
            if (id == "fmt ") {
                ch = le16(all, body + 2)
                rate = le32(all, body + 4)
            } else if (id == "data") {
                dataOff = body
                break
            }
            i = body + size + (size and 1)
        }
        if (dataOff < 0 || dataOff >= all.size) return null
        Pcm(all.copyOfRange(dataOff, all.size), if (rate <= 0) 16000 else rate, if (ch <= 0) 1 else ch)
    }.getOrNull()

    private fun findData(b: ByteArray): Int? {
        var i = 12
        while (i + 8 <= b.size) {
            val id = String(b, i, 4, Charsets.US_ASCII)
            val size = le32(b, i + 4)
            if (id == "data") return i + 8
            i += 8 + size + (size and 1)
        }
        return null
    }

    private fun le16(b: ByteArray, o: Int) = (b[o].toInt() and 0xFF) or ((b[o + 1].toInt() and 0xFF) shl 8)

    private fun le32(b: ByteArray, o: Int) = (b[o].toInt() and 0xFF) or
        ((b[o + 1].toInt() and 0xFF) shl 8) or
        ((b[o + 2].toInt() and 0xFF) shl 16) or
        ((b[o + 3].toInt() and 0xFF) shl 24)

    private fun log(context: Context, line: String) = WeChatCallLog.append(context, "wechat-call.log", line)
}
