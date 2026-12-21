package com.wangzan101.mika.voice

import kotlin.math.sqrt
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * 回声门与自动增益：真机上没法稳定复现的场景（有回声、太小声、噪声抬升）在这里钉住。
 *
 * 这些参数是对着真实录音标出来的（见 voice-interpreter-plan.md），改判据要连着标定一起改。
 */
class InterpretAudioTest {

    /** 生成一块 PCM16：按目标 RMS 造方波，方便断言。 */
    private fun tone(amp: Int, count: Int = 1600): ShortArray =
        ShortArray(count) { if (it % 2 == 0) amp.toShort() else (-amp).toShort() }

    private fun silence(count: Int = 1600): ShortArray = ShortArray(count)

    @Test
    fun rmsOfSilenceIsZero() {
        assertEquals(0.0, rmsOf(silence()), 0.0001)
    }

    @Test
    fun rmsOfToneMatchesAmplitude() {
        // 方波：RMS 就等于幅度
        assertEquals(1000.0, rmsOf(tone(1000)), 1.0)
    }

    @Test
    fun gainLiftsQuietSpeechButStopsAtTheCeiling() {
        val gain = InterpretAudio.Gain()
        // 打十块 300 幅度，增益应该逐步抬起来（攻击而不是一步到位）
        var last = 0.0
        repeat(12) {
            gain.process(tone(300))
            val cur = rmsOf(gain.process(tone(300)))
            last = cur
        }
        assertTrue("小声应该被抬起来，实际 RMS=$last", last > 300)
        assertTrue("不该无限放大，实际 RMS=$last", last <= 30_000)
    }

    @Test
    fun gainNeverClipsPastPeakCeiling() {
        val gain = InterpretAudio.Gain()
        repeat(6) { gain.process(tone(20000)) }
        val out = gain.process(tone(20000))
        assertTrue("峰值不能顶到爆音", out.maxOf { kotlin.math.abs(it.toInt()) } <= 30_000)
    }

    @Test
    fun silenceIsNotAmplified() {
        val gain = InterpretAudio.Gain()
        repeat(5) { gain.process(silence()) }
        val out = gain.process(silence())
        assertTrue("静音不能被放大成噪声", out.maxOf { kotlin.math.abs(it.toInt()) } == 0)
    }

    @Test
    fun gateStaysClosedOnRoomNoiseAlone() {
        val gate = InterpretAudio.Gate()
        // 先喂一段稳定的底噪，让它把 floor 标上去
        repeat(12) { gate.onBlock(tone(120), it * 100L) }
        var sent = 0
        var now = 1200L
        repeat(10) {
            if (gate.onBlock(tone(100), now) is InterpretAudio.Gate.Decision.Send) sent++
            now += 100
        }
        assertEquals("底噪不该被当成说话", 0, sent)
        assertFalse(gate.isOpen)
    }

    @Test
    fun gateOpensOnSpeechAndKeepsShortPausesInsideAUtterance() {
        val gate = InterpretAudio.Gate()
        repeat(12) { gate.onBlock(tone(120), it * 100L) }   // 标底噪
        var now = 1200L

        val opened = gate.onBlock(tone(3000), now)           // 明显高于阈值 → 开口
        assertTrue("说话要开口", opened is InterpretAudio.Gate.Decision.Send)
        assertTrue("第一次开口要标 justOpened", (opened as InterpretAudio.Gate.Decision.Send).justOpened)
        now += 100

        // 句中的短暂停顿：低于开口阈值但还在 keep 阈值上，应该继续发
        val held = gate.onBlock(tone(1500), now)
        assertTrue("句中停顿不该断句", held is InterpretAudio.Gate.Decision.Send)
    }

    @Test
    fun gateClosesAfterLongSilence() {
        val gate = InterpretAudio.Gate()
        repeat(12) { gate.onBlock(tone(120), it * 100L) }
        var now = 1200L
        gate.onBlock(tone(3000), now)
        now += 100

        // 超过 hang 时间（2 秒）的静音 → 关门
        var closed = false
        repeat(30) {
            now += 100
            val d = gate.onBlock(silence(), now)
            if (d is InterpretAudio.Gate.Decision.Skip) closed = true
        }
        assertTrue("长时间没声要关门，否则一直往云上发空音频", closed)
        assertFalse(gate.isOpen)
    }

    @Test
    fun gateSendsPreRollWhenItOpens() {
        val gate = InterpretAudio.Gate()
        repeat(12) { gate.onBlock(tone(120), it * 100L) }
        // 开口那一块应该带上前面几块（避免把第一个字削掉）
        val first = gate.onBlock(tone(3000), 1200L) as InterpretAudio.Gate.Decision.Send
        assertTrue("开口要补上 pre-roll，否则首字被吃掉", first.pcm.size > tone(3000).size)
    }

    @Test
    fun echoGateIsNotPartOfTheGate() {
        // 回声门是"播报期间上行填零"，由 LiveTranslate 负责；这条只是提醒别混在一起改
        val gate = InterpretAudio.Gate()
        assertNotNull(gate)
    }

    private fun assertNotNull(v: Any?) = assertTrue(v != null)

    private fun rmsOf(pcm: ShortArray): Double {
        if (pcm.isEmpty()) return 0.0
        var sum = 0.0
        for (s in pcm) {
            val v = s.toDouble()
            sum += v * v
        }
        return sqrt(sum / pcm.size)
    }
}
