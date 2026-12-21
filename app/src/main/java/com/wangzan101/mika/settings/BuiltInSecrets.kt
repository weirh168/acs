package com.wangzan101.mika.settings

import com.wangzan101.mika.BuildConfig

/**
 * ACS-6 构建内置 Key 的轻量混淆读取。
 *
 * 构建脚本把 Key 按字节 XOR 后写成十六进制放进 BuildConfig，避免 `strings` 直接搜到明文；
 * 真正要防逆向提取必须靠服务端/账号，这层只提高随手查看和改包的门槛。
 */
object BuiltInSecrets {
    private fun decode(encoded: String): String {
        if (encoded.isEmpty() || encoded.length % 2 != 0) return ""
        val bytes = ByteArray(encoded.length / 2)
        for (i in bytes.indices) {
            val hi = Character.digit(encoded[i * 2], 16)
            val lo = Character.digit(encoded[i * 2 + 1], 16)
            if (hi < 0 || lo < 0) return ""
            bytes[i] = (((hi shl 4) or lo) xor 0x5A).toByte()
        }
        return String(bytes, Charsets.UTF_8)
    }

    fun agnesKey(): String = decode(BuildConfig.AGNES_API_KEY)
    fun acs3AgnesKey(): String = decode(BuildConfig.ACS3_AGNES_API_KEY)
    fun liveTranslateKey(): String = decode(BuildConfig.LIVE_TRANSLATE_API_KEY)
    fun streamingVoiceKey(): String = decode(BuildConfig.STREAMING_VOICE_API_KEY)
    fun adminLicenseKey(): String = decode(BuildConfig.ADMIN_LICENSE_KEY)
}
