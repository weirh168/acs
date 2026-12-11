package com.wangzan101.mika.voice

import android.app.Activity
import android.media.AudioAttributes
import android.media.AudioFormat
import android.media.AudioManager
import android.media.AudioRecord
import android.media.AudioTrack
import android.media.MediaRecorder
import android.media.audiofx.AcousticEchoCanceler
import android.os.Bundle
import android.util.Log
import java.io.File
import java.io.RandomAccessFile
import kotlin.concurrent.thread
import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.sin
import kotlin.math.sqrt

/**
 * AEC 实测验证（临时入口，验证完就删）。
 *
 * 要回答的问题只有一个：**这台手机的音频 HAL 到底能不能把外放的声音从麦克风里减掉**。
 *
 * - 如果能（AEC 关闭 vs 打开，采集能量差出 10dB 以上）→ 用平台 AEC 就够，不必上 WebRTC
 * - 如果不能 → 才值得引入 WebRTC 的 AEC3（那要接管整条音频链路）
 *
 * 做法：放 5 秒测试音（多条正弦 + 噪声，能量恒定，便于算 ERLE），
 * 同时用两个「采集」各录一遍：AEC 关一次、AEC 开一次，把波形存成 wav 拉回电脑比对。
 *
 * 触发：adb shell am start -n com.wangzan101.mika.mod.a3/com.wangzan101.mika.voice.AecProbeActivity
 */
class AecProbeActivity : Activity() {

    private val out: File by lazy { File(filesDir, "aec").apply { mkdirs() } }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        // 只改开关：adb ... --ez gate_off true
        intent?.let { i ->
            if (i.hasExtra("gate_off")) {
                val off = i.getBooleanExtra("gate_off", false)
                getSharedPreferences("live_translate", MODE_PRIVATE).edit()
                    .putBoolean("no_echo_gate", off).apply()
                Log.i(TAG, "回声门实测开关 no_echo_gate=$off")
                finish()
                return
            }
        }
        val vol = (getSystemService(AUDIO_SERVICE) as AudioManager)
        // 尽量把外放拉到 80%，贴近真实使用（外放越大声越难消）
        runCatching {
            val max = vol.getStreamMaxVolume(AudioManager.STREAM_MUSIC)
            vol.setStreamVolume(AudioManager.STREAM_MUSIC, (max * 0.8f).toInt(), 0)
            val svMax = vol.getStreamMaxVolume(AudioManager.STREAM_VOICE_CALL)
            vol.setStreamVolume(AudioManager.STREAM_VOICE_CALL, (svMax * 0.8f).toInt(), 0)
        }
        thread {
            runCatching {
                Log.i(TAG, "开始，音量 ${vol.getStreamVolume(AudioManager.STREAM_MUSIC)}")
                // 对照：普通 MIC 源 + 默认模式，不设通话模式、不碰 AEC。
                // 这一遍的能量决定"喇叭到底有没有进麦克风"，是整个实验成立的前提。
                val plain = pass("plain_mic", aecOn = false, voiceMode = false)
                val off = pass("aec_off", aecOn = false)
                val on = pass("aec_on", aecOn = true)
                val erle = if (off > 0) 10 * kotlin.math.log10(off / on) else Double.NaN
                Log.i(
                    TAG,
                    "对照 plain=${"%.0f".format(plain)} / 关=${"%.0f".format(off)} / 开=${"%.0f".format(on)} " +
                        "ERLE=${"%.1f".format(erle)} dB",
                )
                if (plain < 300) Log.w(TAG, "对照能量过低：麦克风几乎没听到外放，这组数据不能用")
            }.onFailure { Log.e(TAG, "失败：${it.message}", it) }
            runOnUiThread { finish() }
        }
    }

    /** 放一遍测试音，同时录一遍；返回采集 RMS。 */
    private fun pass(name: String, aecOn: Boolean, voiceMode: Boolean = true): Double {
        val rate = 48000
        val seconds = 5
        val total = rate * seconds

        val src = AudioRecord(
            if (voiceMode) MediaRecorder.AudioSource.VOICE_COMMUNICATION else MediaRecorder.AudioSource.MIC, rate,
            AudioFormat.CHANNEL_IN_MONO, AudioFormat.ENCODING_PCM_16BIT,
            AudioRecord.getMinBufferSize(rate, AudioFormat.CHANNEL_IN_MONO, AudioFormat.ENCODING_PCM_16BIT) * 4,
        )
        val aec = if (aecOn && AcousticEchoCanceler.isAvailable()) {
            AcousticEchoCanceler.create(src.audioSessionId)?.apply { enabled = true }
        } else null

        val track = AudioTrack.Builder()
            .setAudioAttributes(
                AudioAttributes.Builder()
                    .setUsage(AudioAttributes.USAGE_VOICE_COMMUNICATION)
                    .setContentType(AudioAttributes.CONTENT_TYPE_SPEECH)
                    .build(),
            )
            .setAudioFormat(
                AudioFormat.Builder()
                    .setSampleRate(rate)
                    .setEncoding(AudioFormat.ENCODING_PCM_16BIT)
                    .setChannelMask(AudioFormat.CHANNEL_OUT_MONO)
                    .build(),
            )
            .setBufferSizeInBytes(rate)
            .setTransferMode(AudioTrack.MODE_STREAM)
            .build()

        // 测试音：440/880/1760 + 一路噪声，整体幅度恒定
        val pcm = ShortArray(total)
        var seed = 12345
        for (i in 0 until total) {
            seed = seed * 1103515245 + 12345
            val noise = ((seed shr 16) and 0x7FFF) / 32768.0 - 0.5
            val t = i.toDouble() / rate
            val v = 0.22 * sin(2 * PI * 440 * t) + 0.15 * sin(2 * PI * 880 * t) +
                0.10 * sin(2 * PI * 1760 * t) + 0.12 * noise
            pcm[i] = (v.coerceIn(-1.0, 1.0) * 32767).toInt().toShort()
        }

        val am = getSystemService(AUDIO_SERVICE) as AudioManager
        if (voiceMode) {
            runCatching { am.mode = AudioManager.MODE_IN_COMMUNICATION }
            // 通话模式下默认走听筒，必须显式开外放，否则麦克风根本听不到播放声，测不出回声
            runCatching { am.isSpeakerphoneOn = true }
        }
        Log.i(TAG, "$name:AudioRecord 状态=${src.state == AudioRecord.STATE_INITIALIZED} 模式=${am.mode}")
        src.startRecording()
        Thread.sleep(300)
        track.play()
        val captured = ShortArray(total)
        var read = 0
        val chunk = IntArray(1)
        // 边放边录：一个线程喂播放，本线程读采集
        val feeder = thread {
            var w = 0
            while (w < total) {
                val n = minOf(rate / 10, total - w)
                track.write(pcm, w, n)
                w += n
            }
        }
        while (read < total) {
            val n = src.read(captured, read, minOf(rate / 10, total - read))
            if (n <= 0) break
            read += n
        }
        feeder.join(3000)
        runCatching { track.stop() }
        runCatching { src.stop() }
        runCatching { aec?.release() }
        runCatching { track.release() }
        runCatching { src.release() }
        runCatching { am.isSpeakerphoneOn = false }
        runCatching { am.mode = AudioManager.MODE_NORMAL }

        if (read <= 0) {
            Log.w(TAG, "$name:一个点都没录到，重试一次")
            runCatching { am.mode = AudioManager.MODE_NORMAL }
            return pass(name, aecOn, voiceMode)
        }
        val used = minOf(read, total)
        writeWav(File(out, "$name.wav"), captured, used, rate)
        var sum = 0.0
        var peak = 0
        for (i in 0 until used) {
            val v = captured[i].toDouble()
            sum += v * v
            peak = maxOf(peak, abs(captured[i].toInt()))
        }
        val rms = sqrt(sum / maxOf(used, 1))
        Log.i(TAG, "$name:AEC=${aecOn && aec != null} 采到 $used 点 RMS=${"%.0f".format(rms)} 峰值=$peak")
        chunk[0] = used
        return rms
    }

    private fun writeWav(file: File, pcm: ShortArray, len: Int, rate: Int) {
        RandomAccessFile(file, "rw").use { f ->
            f.setLength(0)
            val dataLen = len * 2
            f.write("RIFF".toByteArray()); f.write(intLe(36 + dataLen))
            f.write("WAVEfmt ".toByteArray()); f.write(intLe(16))
            f.write(shortLe(1)); f.write(shortLe(1))
            f.write(intLe(rate)); f.write(intLe(rate * 2))
            f.write(shortLe(2)); f.write(shortLe(16))
            f.write("data".toByteArray()); f.write(intLe(dataLen))
            val bytes = ByteArray(dataLen)
            for (i in 0 until len) {
                bytes[i * 2] = (pcm[i].toInt() and 0xFF).toByte()
                bytes[i * 2 + 1] = ((pcm[i].toInt() shr 8) and 0xFF).toByte()
            }
            f.write(bytes)
        }
    }

    private fun intLe(v: Int) = byteArrayOf(
        (v and 0xFF).toByte(), ((v shr 8) and 0xFF).toByte(),
        ((v shr 16) and 0xFF).toByte(), ((v shr 24) and 0xFF).toByte(),
    )

    private fun shortLe(v: Int) = byteArrayOf((v and 0xFF).toByte(), ((v shr 8) and 0xFF).toByte())

    private companion object {
        const val TAG = "MIKA-AEC"
    }
}
