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
 * 微信 VoIP 没有可注入的电信上行(那是 AcousticAnswer 走 helper 的路子,普通电话才行),
 * 所以只能走**声学**:开免提 + 最大音量,把开场白 PCM 用 USAGE_VOICE_COMMUNICATION
 * 从扬声器放出来,靠本机麦克风收进微信上行。微信用软件 AEC,参考的是它自己的播放,
 * 我们这条独立 AudioTrack 不在参考里,所以不会被它完全抵消。
 */
object WeChatGreeting {
    private const val CACHE = "wx-greeting.wav"

    /** true = 走通话流(更容易被 AEC 当回声消掉);默认走媒体流。 */
    private const val USE_VOICE_USAGE = false

    /** 开场白默认文案;用户在设置里改了之后以 [WeChatCallPrefs.greetingText] 为准。 */
    const val TEXT = WeChatCallPrefs.DEFAULT_GREETING

    /** App 启动时后台预合成,避免来电时 TTS 合成拖十几秒、对方已经挂了。 */
    fun warm(context: Context) {
        Thread {
            runCatching { synthesized(context.applicationContext, TEXT) }
        }.start()
    }

    fun speak(context: Context, text: String): Boolean = runCatching {
        val am = context.getSystemService(AudioManager::class.java)
        // 播报要把音量顶到最大才有机会被对端听到,但播完必须还回去:
        // 3.25 是不还原的,一次代接之后用户的媒体音量就永久停在最大。
        val saved = VolumeSnapshot.of(am)
        try {
            val speakerOn = armSpeaker(context, am)
            runCatching {
                am?.setStreamVolume(AudioManager.STREAM_MUSIC, am?.getStreamMaxVolume(AudioManager.STREAM_MUSIC) ?: 0, 0)
                am?.setStreamVolume(AudioManager.STREAM_VOICE_CALL, am?.getStreamMaxVolume(AudioManager.STREAM_VOICE_CALL) ?: 0, 0)
            }
            log(context, "arm mode=" + am?.mode + " speaker=" + speakerOn +
                " music=" + am?.getStreamVolume(AudioManager.STREAM_MUSIC) + "/" + am?.getStreamMaxVolume(AudioManager.STREAM_MUSIC) +
                " devs=" + runCatching { am?.availableCommunicationDevices?.map { it.type } }.getOrNull())

            val pcm = synthesized(context, text) ?: bundled(context) ?: return false
            val format = AudioFormat.Builder()
                .setSampleRate(pcm.rate)
                .setEncoding(AudioFormat.ENCODING_PCM_16BIT)
                .setChannelMask(if (pcm.channels >= 2) AudioFormat.CHANNEL_OUT_STEREO else AudioFormat.CHANNEL_OUT_MONO)
                .build()
            // 媒体流:微信的软件 AEC 只参考它自己播的声音;硬件 AEC 一般只参考通话下行。
            // 媒体流走另一条混音路径,不容易被当成回声消掉;通话流反而容易进 AEC 参考。
            val usage = if (USE_VOICE_USAGE) AudioAttributes.USAGE_VOICE_COMMUNICATION else AudioAttributes.USAGE_MEDIA
            val track = AudioTrack.Builder()
                .setAudioAttributes(
                    AudioAttributes.Builder()
                        .setUsage(usage)
                        .setContentType(AudioAttributes.CONTENT_TYPE_SPEECH)
                        .build(),
                )
                .setAudioFormat(format)
                .setTransferMode(AudioTrack.MODE_STREAM)
                .build()
            // 显式钉到扬声器:媒体流默认跟媒体路由,通话中可能被带到听筒
            runCatching {
                val spk = am?.getDevices(AudioManager.GET_DEVICES_OUTPUTS)
                    ?.firstOrNull { it.type == AudioDeviceInfo.TYPE_BUILTIN_SPEAKER }
                if (spk != null) track.setPreferredDevice(spk)
            }
            track.play()
            log(context, "track usage=" + usage + " route=" + runCatching { track.routedDevice?.type }.getOrNull())
            var off = 0
            while (off < pcm.bytes.size) {
                val n = track.write(pcm.bytes, off, minOf(3200, pcm.bytes.size - off))
                if (n <= 0) break
                off += n
            }
            // write 是阻塞的,已经按播放速率走完;只留一点尾巴,别再整个时长睡一遍
            Thread.sleep(500)
            runCatching { track.stop(); track.release() }
            log(context, "greeting done bytes=" + pcm.bytes.size + " rate=" + pcm.rate +
                " mode=" + am?.mode + " speaker=" + am?.isSpeakerphoneOn)
            true
        } finally {
            saved.restore(am)
        }
    }.getOrDefault(false)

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

    private data class Pcm(val bytes: ByteArray, val rate: Int, val channels: Int)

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

    private fun log(context: Context, line: String) {
        runCatching {
            val dir = context.getExternalFilesDir(null) ?: context.filesDir
            java.io.File(dir, "wechat-call.log").appendText(System.currentTimeMillis().toString() + " " + line + "\n")
        }
    }
}
