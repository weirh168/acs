package com.wangzan101.mika.wechat

import android.content.Context
import android.os.Environment
import java.io.File
import android.media.AudioFormat
import android.media.AudioRecord
import android.media.MediaRecorder

/** 本机录音能力分级:A=OEM 通话录音文件、B=能拿到麦克风(单向)、C=拿不到(只记元数据)。 */
object WeChatCapability {
    /** 返回 "A" / "B" / "C"。 */
    fun probe(context: Context): String {
        if (oemRecordingAvailable(context)) return "A"
        val allowed = androidx.core.content.ContextCompat.checkSelfPermission(
            context, android.Manifest.permission.RECORD_AUDIO,
        ) == android.content.pm.PackageManager.PERMISSION_GRANTED
        return if (allowed && micUsable(context)) "B" else "C"
    }

    private fun oemRecordingAvailable(context: Context): Boolean {
        // HONOR/华为没有「应用通话录音」;这里只做目录探测,命中才认 A 档
        val candidates = listOf(
            File(Environment.getExternalStorageDirectory(), "Recordings").path,
            File(Environment.getExternalStorageDirectory(), "MIUI/sound_recorder").path,
            File(Environment.getExternalStorageDirectory(), "Android/data/com.android.soundrecorder/files").path,
        )
        return candidates.any { java.io.File(it).isDirectory }
    }

    private fun micUsable(context: Context): Boolean {
        if (androidx.core.content.ContextCompat.checkSelfPermission(
                context, android.Manifest.permission.RECORD_AUDIO,
            ) != android.content.pm.PackageManager.PERMISSION_GRANTED
        ) return false
        val rate = 16_000
        val min = AudioRecord.getMinBufferSize(rate, AudioFormat.CHANNEL_IN_MONO, AudioFormat.ENCODING_PCM_16BIT)
        if (min <= 0) return false
        val rec = runCatching {
            AudioRecord(MediaRecorder.AudioSource.MIC, rate, AudioFormat.CHANNEL_IN_MONO, AudioFormat.ENCODING_PCM_16BIT, min * 2)
        }.getOrNull() ?: return false
        return try {
            if (rec.state != AudioRecord.STATE_INITIALIZED) return false
            rec.startRecording()
            val buf = ShortArray(min)
            var peak = 0
            val until = System.currentTimeMillis() + 400
            while (System.currentTimeMillis() < until) {
                val n = rec.read(buf, 0, buf.size)
                if (n > 0) for (i in 0 until n) peak = maxOf(peak, kotlin.math.abs(buf[i].toInt()))
            }
            rec.stop()
            peak > 0
        } catch (_: Exception) {
            false
        } finally {
            runCatching { rec.release() }
        }
    }
}
