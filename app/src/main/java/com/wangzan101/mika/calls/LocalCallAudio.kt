package com.wangzan101.mika.calls

import android.media.AudioRecord
import android.media.AudioTrack
import java.io.IOException
import java.io.InputStream
import java.io.OutputStream

/**
 * 免提代接的本地 PCM 流。
 *
 * 不依赖内置 shell 助手：用普通麦克风采集扬声器外放的对方声音，
 * 用 USAGE_VOICE_COMMUNICATION 的 AudioTrack 播放 AI 声音。音质不如系统通话音频，
 * 但无需无线调试配对，适合没有 Wi-Fi/电脑的首次安装场景。
 */
internal class AudioRecordPcmStream(private val record: AudioRecord) : InputStream() {
  override fun read(): Int = -1

  override fun read(b: ByteArray, off: Int, len: Int): Int {
    if (len == 0) return 0
    var total = 0
    while (total < len) {
      val n = record.read(b, off + total, len - total)
      if (n < 0) return if (total == 0) -1 else total
      if (n == 0) continue
      total += n
    }
    return total
  }

  override fun close() {
    runCatching { record.stop() }
    runCatching { record.release() }
  }
}

internal class AudioTrackPcmStream(private val track: AudioTrack) : OutputStream() {
  override fun write(b: Int) {
    write(byteArrayOf(b.toByte()), 0, 1)
  }

  override fun write(b: ByteArray, off: Int, len: Int) {
    var total = 0
    while (total < len) {
      val n = track.write(b, off + total, len - total)
      if (n < 0) throw IOException("AudioTrack write failed: $n")
      total += n
    }
  }

  override fun close() {
    runCatching { track.stop() }
    runCatching { track.release() }
  }
}
