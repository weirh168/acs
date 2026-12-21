package com.wangzan101.mika.wechat

import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Test

class PcmGainTest {
    private fun samples(vararg v: Int): ByteArray {
        val b = ByteArray(v.size * 2)
        v.forEachIndexed { i, s ->
            b[i * 2] = (s and 0xFF).toByte()
            b[i * 2 + 1] = ((s shr 8) and 0xFF).toByte()
        }
        return b
    }

    private fun read(b: ByteArray): List<Int> = (0 until b.size / 2).map { i ->
        (((b[i * 2 + 1].toInt()) shl 8) or (b[i * 2].toInt() and 0xFF)).toShort().toInt()
    }

    @Test
    fun `一半音量把样本减半`() {
        val out = PcmGain.apply(samples(32767, -32768, 1000, -1000), 0.5f)
        assertEquals(listOf(16383, -16384, 500, -500), read(out))
    }

    @Test
    fun `增益为 1 时原样返回`() {
        val src = samples(1234, -5678)
        assertSame(src, PcmGain.apply(src, 1f))
    }

    @Test
    fun `过零增益得到静音`() {
        val out = PcmGain.apply(samples(32767, -32768), 0f)
        assertEquals(listOf(0, 0), read(out))
    }

    @Test
    fun `增益越界按 0 到 1 夹紧`() {
        val src = samples(1000, -1000)
        assertEquals(read(src), read(PcmGain.apply(src, 3f)))
        assertEquals(listOf(0, 0), read(PcmGain.apply(src, -1f)))
    }

    @Test
    fun `奇数字节只处理完整样本`() {
        val src = byteArrayOf(0x10, 0x20, 0x7F)
        val out = PcmGain.apply(src, 0.5f)
        assertEquals(3, out.size)
        assertEquals(0x7F.toByte(), out[2])
        assertArrayEquals(byteArrayOf(0x08, 0x10, 0x7F), out)
    }

    @Test
    fun `空数组不炸`() {
        assertTrue(PcmGain.apply(ByteArray(0), 0.5f).isEmpty())
    }
}
