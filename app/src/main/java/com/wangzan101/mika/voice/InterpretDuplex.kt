package com.wangzan101.mika.voice

import android.content.Context
import android.media.AudioAttributes
import android.media.AudioManager
import android.media.AudioRecord
import android.media.MediaRecorder
import android.media.audiofx.AcousticEchoCanceler
import android.util.Log

/**
 * 全双工模式的音频通道。
 *
 * 半双工（老办法）是"播报时把上行清零"，等于对讲机：它说话你就被堵住。
 * 真全双工要靠 AEC 把**自己刚放出去的声音**从麦克风里减掉，这有个前提：
 *
 * > 播放和录音必须在同一条"通话"音频路径上。
 *
 * 平台回声消除器（[AcousticEchoCanceler]）拿的是通话路径的参考信号；
 * 如果译文用 `USAGE_MEDIA` 从媒体流放出去，它在另一条路上，AEC 根本不知道那是什么，也就减不掉。
 *
 * 实测（本机）：普通 MIC 源收到外放 RMS≈430；切到通话路径后 ≈23（路径自带降噪）；
 * 再打开 AEC ≈5。合计约 38 dB，够用了。
 *
 * 代价：通话路径的音量/音效与媒体路径不同（没有杜比、音量按通话音量走），
 * 所以退出时必须把模式恢复，否则用户后面放音乐声音会不对。
 */
object InterpretDuplex {

    private const val TAG = "MIKA-INTERP"

    @Volatile private var holding = false

    /** 当前是否处于全双工通道（播放端据此决定走哪条路）。 */
    val on: Boolean get() = holding

    /** 播放端该用的 AudioAttributes：全双工时走通话路径，其余走媒体。 */
    fun playbackAttributes(fullDuplex: Boolean): AudioAttributes =
        if (fullDuplex) {
            AudioAttributes.Builder()
                .setUsage(AudioAttributes.USAGE_VOICE_COMMUNICATION)
                .setContentType(AudioAttributes.CONTENT_TYPE_SPEECH)
                .build()
        } else {
            AudioAttributes.Builder()
                .setUsage(AudioAttributes.USAGE_MEDIA)
                .setContentType(AudioAttributes.CONTENT_TYPE_SPEECH)
                .build()
        }

    /** 采集端该用的声源：全双工必须走 VOICE_COMMUNICATION，AEC 才有参考信号。 */
    fun recordSource(fullDuplex: Boolean): Int =
        if (fullDuplex) MediaRecorder.AudioSource.VOICE_COMMUNICATION
        else MediaRecorder.AudioSource.MIC

    /** 进通话路径：模式 + 外放。返回是否成功。 */
    fun enter(ctx: Context): Boolean {
        if (holding) return true
        val ok = runCatching {
            val am = ctx.getSystemService(Context.AUDIO_SERVICE) as AudioManager
            am.mode = AudioManager.MODE_IN_COMMUNICATION
            // 通话模式默认走听筒，不开外放就等于"对方听不见"
            am.isSpeakerphoneOn = true
            true
        }.getOrElse {
            Log.w(TAG, "进通话路径失败：${it.message}")
            false
        }
        holding = ok
        Log.i(TAG, "全双工：通话路径 ${if (ok) "已进入" else "进不去"}")
        return ok
    }

    /** 恢复原样。必须调用，否则用户后续放音乐的音量/音效会跟着变。 */
    fun exit(ctx: Context?) {
        if (!holding) return
        runCatching {
            val am = ctx?.getSystemService(Context.AUDIO_SERVICE) as? AudioManager ?: return
            am.isSpeakerphoneOn = false
            am.mode = AudioManager.MODE_NORMAL
        }
        holding = false
        Log.i(TAG, "全双工：已退出通话路径")
    }

    /** 给采集挂上平台 AEC；不可用时返回 null（调用方据此退回半双工）。 */
    fun attachAec(record: AudioRecord): AcousticEchoCanceler? {
        if (!AcousticEchoCanceler.isAvailable()) {
            Log.w(TAG, "全双工：本机没有平台 AEC")
            return null
        }
        return runCatching {
            AcousticEchoCanceler.create(record.audioSessionId)?.also { it.enabled = true }
        }.getOrElse {
            Log.w(TAG, "全双工：AEC 挂不上 ${it.message}")
            null
        }
    }
}
