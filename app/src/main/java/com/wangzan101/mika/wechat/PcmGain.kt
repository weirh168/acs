package com.wangzan101.mika.wechat

/**
 * 16 位单/双声道 PCM 的软件增益。
 *
 * 「轻音」播报靠这个压小声,而不是把系统媒体音量调到某个值——系统音量柱会被微信、
 * 免提状态改来改去,软件增益则只作用于我们这一条 AudioTrack,换机型也稳定。
 */
object PcmGain {
    fun apply(bytes: ByteArray, gain: Float): ByteArray {
        if (gain >= 0.999f || bytes.isEmpty()) return bytes
        val g = gain.coerceIn(0f, 1f)
        val out = bytes.copyOf()
        var i = 0
        while (i + 1 < out.size) {
            val lo = out[i].toInt() and 0xFF
            val hi = out[i + 1].toInt() // 保留符号位
            var v = ((hi shl 8) or lo).toShort().toInt()
            v = (v * g).toInt().coerceIn(Short.MIN_VALUE.toInt(), Short.MAX_VALUE.toInt())
            out[i] = (v and 0xFF).toByte()
            out[i + 1] = ((v shr 8) and 0xFF).toByte()
            i += 2
        }
        return out
    }
}
