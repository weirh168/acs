package com.wangzan101.mika.task

import android.content.Context
import android.media.AudioAttributes
import android.media.Ringtone
import android.media.RingtoneManager
import android.net.Uri
import android.os.Handler
import android.os.Looper
import android.util.Log

/**
 * 铃声试听:在定时任务页选铃声时先听几秒,再决定要不要用。
 *
 * 用系统的 [Ringtone] 而不是自己搭 MediaPlayer——它只播一遍、自带生命周期,
 * 到点调 [stop] 就干净结束。走闹钟流(和正式播报一致,通知流被静音也听得见)。
 */
object RingtonePreview {
    private const val TAG = "MikaRingtonePreview"
    private const val PREVIEW_MS = 4_000L

    private val handler = Handler(Looper.getMainLooper())
    private var ringtone: Ringtone? = null
    private var pendingStop: Runnable? = null

    fun play(context: Context, uri: Uri, millis: Long = PREVIEW_MS) {
        stop()
        val built = runCatching {
            RingtoneManager.getRingtone(context, uri)?.apply {
                audioAttributes = AudioAttributes.Builder()
                    .setUsage(AudioAttributes.USAGE_ALARM)
                    .setContentType(AudioAttributes.CONTENT_TYPE_SONIFICATION)
                    .build()
                isLooping = false
                play()
            }
        }.getOrElse {
            Log.w(TAG, "preview failed: ${it.javaClass.simpleName}")
            null
        }
        if (built == null) return
        ringtone = built
        val stopper = Runnable { stop() }
        pendingStop = stopper
        handler.postDelayed(stopper, millis)
    }

    fun stop() {
        pendingStop?.let { handler.removeCallbacks(it) }
        pendingStop = null
        val current = ringtone
        ringtone = null
        runCatching { if (current?.isPlaying == true) current.stop() }
    }
}
