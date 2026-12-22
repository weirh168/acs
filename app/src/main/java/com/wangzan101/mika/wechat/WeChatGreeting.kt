package com.wangzan101.mika.wechat

import com.wangzan101.mika.compat.AndroidCompat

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
    private const val SOFT_GAIN = 0.45f

    /** 视频通话走听筒时用大一点的增益:听筒音量本来就小,要靠麦克风把声音收进去。 */
    private const val VIDEO_GAIN = 0.8f

    /** 开场白默认文案;用户在设置里改了之后以 [WeChatCallPrefs.greetingText] 为准。 */
    const val TEXT = WeChatCallPrefs.DEFAULT_GREETING

    enum class Spoken { DONE, SILENT, FAILED }

    /** App 启动时后台预合成,避免来电时 TTS 合成拖十几秒、对方已经挂了。 */
    fun warm(context: Context) {
        Thread {
            runCatching { synthesized(context.applicationContext, TEXT) }
        }.start()
    }

    fun speak(context: Context, text: String, video: Boolean = false): Spoken {
        val app = context.applicationContext
        val mode = WeChatCallPrefs.forContext(app).greetingMode
        if (mode == GreetingMode.SILENT) {
            log(app, "greeting skipped: mode=silent")
            return Spoken.SILENT
        }
        return runCatching { speakWith(app, text, mode, video) }.getOrDefault(Spoken.FAILED)
    }

    private fun speakWith(context: Context, text: String, mode: GreetingMode, video: Boolean = false): Spoken {
        val am = context.getSystemService(AudioManager::class.java)
        // 播报要把音量顶起来才有机会被对端听到,但播完必须还回去:
        // 3.25 是不还原的,一次代接之后用户的媒体音量就永久停在最大。
        val saved = VolumeSnapshot.of(am)
        // 轻音不再走听筒:实测听筒的声学耦合传不到对方麦克风(对方听到的是静音),而微信语音没有可注入的上行音频,
        // 只能靠扬声器出声被对方拾音。轻音与响亮的差别只剩"音量多高、增益多大"。
        val speaker = true
        val full = mode == GreetingMode.LOUD
        // 播报期间动过的媒体音量,播完还原;-1 表示没动过
        var musicKept = -1
        try {
            runCatching {
                if (am != null) {
                    musicKept = am.getStreamVolume(AudioManager.STREAM_MUSIC)
                    val max = am.getStreamMaxVolume(AudioManager.STREAM_MUSIC)
                    val target = if (full) max else maxOf(1, max / 3)
                    am.setStreamVolume(AudioManager.STREAM_MUSIC, target, 0)
                    if (full) am.setStreamVolume(AudioManager.STREAM_VOICE_CALL, am.getStreamMaxVolume(AudioManager.STREAM_VOICE_CALL), 0)
                }
            }
            val armed = armSpeaker(context, am)

            log(context, "arm mode=" + mode + " routed=" + armed + " am=" + am?.mode +
                " music=" + am?.getStreamVolume(AudioManager.STREAM_MUSIC) + "/" + am?.getStreamMaxVolume(AudioManager.STREAM_MUSIC) +
                " devs=" + runCatching {
                    if (android.os.Build.VERSION.SDK_INT >= 31) am?.availableCommunicationDevices?.map { it.type } else null
                }.getOrNull())

            val raw = synthesized(context, text) ?: bundled(context) ?: return Spoken.FAILED
            val gain = if (full) 1.0f else if (video) VIDEO_GAIN else SOFT_GAIN
            val bytes = if (full) raw.bytes else PcmGain.apply(raw.bytes, gain)
            val format = AudioFormat.Builder()
                .setSampleRate(raw.rate)
                .setEncoding(AudioFormat.ENCODING_PCM_16BIT)
                .setChannelMask(if (raw.channels >= 2) AudioFormat.CHANNEL_OUT_STEREO else AudioFormat.CHANNEL_OUT_MONO)
                .build()
            // 媒体用法:微信的软件 AEC 只参考它自己播的声音,媒体流不容易被当成回声消掉;
            // 但通话中媒体流默认走扬声器(实测 route=2),轻音档先试「助手」用法——它更容易跟到听筒。
            // 视频通话:微信的视频 AEC 会把扬声器里我们播的声音当成回声消掉,对方就听不到 AI。
        // 视频时改走听筒(离麦克风最近的出声口),并对端才不会听到一片安静。
        // 语音通话能跑通的组合是「通话走听筒 + 播报走扬声器」:扬声器漏出来的声音被麦克风收进去。
        // 视频通话默认把通话放在扬声器上,微信的 AEC 会把我们播的声音当回声消掉,所以视频时先把通话切回听筒。
        val want = AudioDeviceInfo.TYPE_BUILTIN_SPEAKER
        if (video && am != null) {
            // 微信在视频通话里会把通话放在扬声器上,反复把它关掉并回读确认(AEC 只看扬声器输出)
            repeat(3) {
                runCatching { am.isSpeakerphoneOn = false }
                Thread.sleep(120)
                if (!am.isSpeakerphoneOn) return@repeat
            }
            log(context, "video speakerphone=" + am.isSpeakerphoneOn)
        }
            val dev = runCatching {
                am?.getDevices(AudioManager.GET_DEVICES_OUTPUTS)?.firstOrNull { it.type == want }
            }.getOrNull()
            val usages = listOf(AudioAttributes.USAGE_MEDIA)
            var track: AudioTrack? = null
            var usedUsage = -1
            for (usage in usages) {
                val candidate = AudioTrack.Builder()
                    .setAudioAttributes(
                        AudioAttributes.Builder()
                            .setUsage(usage)
                            .setContentType(AudioAttributes.CONTENT_TYPE_SPEECH)
                            .build(),
                    )
                    .setAudioFormat(format)
                    .setTransferMode(AudioTrack.MODE_STREAM)
                    .build()
                if (dev != null) runCatching { candidate.setPreferredDevice(dev) }
                candidate.play()
                Thread.sleep(150)
                val route = runCatching { candidate.routedDevice?.type }.getOrNull() ?: -1
                log(context, "probe usage=" + usage + " route=" + route)
                if (route == want || usage == usages.last()) {
                    track = candidate
                    usedUsage = usage
                    break
                }
                runCatching { candidate.stop(); candidate.release() }
            }
            val tr = track ?: return Spoken.FAILED
            val routedType = runCatching { tr.routedDevice?.type }.getOrNull() ?: -1
            // 已经进听筒就不必再压音量(压了只有坏处:对方也会变小);落到扬声器才压到 2/5
            if (!speaker && am != null && routedType != AudioDeviceInfo.TYPE_BUILTIN_EARPIECE) {
                val now = runCatching { am.getStreamVolume(AudioManager.STREAM_MUSIC) }.getOrNull() ?: -1
                val max = runCatching { am.getStreamMaxVolume(AudioManager.STREAM_MUSIC) }.getOrDefault(0)
                val cap = if (max > 0) maxOf(1, max * 2 / 5) else 0
                if (cap > 0 && now > cap) {
                    musicKept = now
                    runCatching { am.setStreamVolume(AudioManager.STREAM_MUSIC, cap, 0) }
                }
            }
            val gainText = gain.toString()
            log(context, "track mode=" + mode + " gain=" + gainText + " usage=" + usedUsage +
                " route=" + runCatching { tr.routedDevice?.type }.getOrNull())
            var off = 0
            while (off < bytes.size) {
                val n = tr.write(bytes, off, minOf(3200, bytes.size - off))
                if (n <= 0) break
                off += n
            }
            // write 是阻塞的,已经按播放速率走完;只留一点尾巴,别再整个时长睡一遍
            Thread.sleep(500)
            runCatching { tr.stop(); tr.release() }
            log(context, "greeting done mode=" + mode + " bytes=" + bytes.size + " rate=" + raw.rate +
                " speaker=" + am?.isSpeakerphoneOn +
                " commDev=" + runCatching {
                    if (android.os.Build.VERSION.SDK_INT >= 31) am?.communicationDevice?.type else null
                }.getOrNull() +
                " route=" + runCatching { tr.routedDevice?.type }.getOrNull())
            return Spoken.DONE
        } finally {
            runCatching {
                // musicKept 记的是压音量前的值,但那时微信往往已经把它顶到最大了——照着还原等于还原成最大。
                // 记到的是最大值就还原到 4/5(常见的手动音量),否则还原原值。
                val max = runCatching { am?.getStreamMaxVolume(AudioManager.STREAM_MUSIC) }.getOrNull() ?: 0
                if (am != null && max > 1 && musicKept in 1..max) {
                    val target = if (musicKept >= max) maxOf(1, max * 4 / 5) else musicKept
                    am.setStreamVolume(AudioManager.STREAM_MUSIC, target, 0)
                }
            }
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
                // 0 多半是微信响铃期间自己压到 0 的,照着还原会把手机静音(实测踩过一次)
                if (music in 1..musicMax) am.setStreamVolume(AudioManager.STREAM_MUSIC, music, 0)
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
            if (AndroidCompat.supportsCommunicationDeviceRouting()) {
                runCatching {
                    val spk = am.availableCommunicationDevices
                        .firstOrNull { it.type == AudioDeviceInfo.TYPE_BUILTIN_SPEAKER }
                    if (spk != null && am.communicationDevice?.type != AudioDeviceInfo.TYPE_BUILTIN_SPEAKER) {
                        am.setCommunicationDevice(spk)
                    }
                }
            }
            on = runCatching { am.isSpeakerphoneOn }.getOrDefault(false) ||
                (AndroidCompat.supportsCommunicationDeviceRouting() &&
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
                    if (AndroidCompat.supportsCommunicationDeviceRouting()) {
                        runCatching {
                            if (am.communicationDevice?.type != AudioDeviceInfo.TYPE_BUILTIN_EARPIECE) {
                                am.availableCommunicationDevices
                                    .firstOrNull { it.type == AudioDeviceInfo.TYPE_BUILTIN_EARPIECE }
                                    ?.let { am.setCommunicationDevice(it) }
                            }
                        }
                    }
                    Thread.sleep(250)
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
            if (AndroidCompat.supportsCommunicationDeviceRouting()) {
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
        return AndroidCompat.supportsCommunicationDeviceRouting() &&
            runCatching { am.communicationDevice?.type }.getOrNull() == AudioDeviceInfo.TYPE_BUILTIN_EARPIECE
    }

    /** 优先用 TTS 合成原本文案并缓存;失败返回 null。 */
    private fun synthesized(context: Context, text: String): Pcm? {
        val f = File(context.cacheDir, CACHE)
        if (f.length() > 2048) readWav(f)?.let { return it }
        for (engine in listOf<String?>(null, "com.hihonor.magicvoice", "com.huawei.hiai", "com.huawei.hms.tts", "com.iflytek.speechsuite")) {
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
