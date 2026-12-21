package com.wangzan101.mika.voice

import kotlin.math.abs
import kotlin.math.max
import kotlin.math.min
import kotlin.math.sqrt

/**
 * 同传用的两小块音频处理：远场增益、静音门。
 *
 * 和识别链路的分工：`PcmRecorder` 只管把麦克风搬成 16k PCM16 的块；
 * 「太轻了要放大」「没人说话就别发」这两件属于业务取舍，放在这里，纯逻辑、可单测。
 *
 * 为什么不用系统自带的 AGC：`AudioSource.MIC` 是原始信号，没有增益；
 * `VOICE_RECOGNITION` 自带的那套是为贴嘴近场调的，远场那点能量会被当成噪音压掉。
 * 面对面是手机放桌上、人退到 1 米，只能自己做。
 */
internal object InterpretAudio {

    /** 增益后目标 RMS（PCM16 满量程 32767）。 */
    private const val TARGET_RMS = 1800.0
    private const val MAX_GAIN = 6f
    private const val PEAK_CEILING = 30_000

    /**
     * 把这一块的 RMS 拉到 [TARGET_RMS] 附近。
     *
     * - 变响时跟得快、变轻时退得慢，避免句子中间换气把音量呼吸式地放大；
     * - **峰值限幅**：先看这一块的峰值，增益不能把它推过 [PEAK_CEILING]。
     *   削顶比小声更致命——识别对削顶几乎全错。
     */
    class Gain {
        @Volatile
        var value: Float = 1f
            private set

        private var smoothed = 1f

        fun process(pcm: ShortArray): ShortArray {
            if (pcm.isEmpty()) return pcm
            val rms = rmsOf(pcm)
            if (rms <= 0.0) return pcm
            val want = (TARGET_RMS / rms).toFloat().coerceIn(1f, MAX_GAIN)
            smoothed = if (want < smoothed) smoothed + (want - smoothed) * 0.35f
            else smoothed + (want - smoothed) * 0.10f
            value = smoothed

            var peak = 0
            for (s in pcm) {
                val a = abs(s.toInt())
                if (a > peak) peak = a
            }
            val eff = if (peak <= 0) smoothed else min(smoothed, PEAK_CEILING.toFloat() / peak)
            if (eff <= 1.001f) return pcm
            return ShortArray(pcm.size) { i ->
                (pcm[i] * eff).toInt().coerceIn(-32768, 32767).toShort()
            }
        }

        fun reset() {
            smoothed = 1f
            value = 1f
        }
    }

    /**
     * 静音门：只决定「这段要不要发出去」，**不决定断句**（断句永远是服务端的）。
     *
     * 阈值是**相对底噪**的：安静房间（底噪 ~20）门限压到 100，正常音量就能开；
     * 嘈杂环境（底噪 ~150）自动抬到 300，只对明显压过噪音的声音开口。
     * 开口瞬间把预卷（默认 200ms）一起发出去，否则永远切掉字头。
     */
    class Gate(
        private val openMin: Double = 100.0,
        private val keepMin: Double = 60.0,
        private val openRatio: Double = 2.0,
        private val keepRatio: Double = 1.4,
        private val hangMs: Long = 2_000,
        private val preRollBlocks: Int = 4,
        /** 开头这一段只学底噪、不开口：一上来就按最大灵敏度判，餐厅第一声噪音就会被当人声。 */
        private val calibrationBlocks: Int = 10,
    ) {
        private var open = false
        private var lastVoiceAt = 0L
        private var blocks = 0
        private var preRoll = ArrayDeque<ShortArray>()

        @Volatile
        var noiseFloor: Double = 0.0
            private set

        val openThreshold: Double get() = max(openMin, noiseFloor * openRatio)
        private val keepThreshold: Double get() = max(keepMin, noiseFloor * keepRatio)
        val isOpen: Boolean get() = open

        sealed interface Decision {
            /** 照发（可能就是当前块，也可能是「预卷 + 当前块」）。 */
            class Send(val pcm: ShortArray, val voice: Boolean, val justOpened: Boolean) : Decision
            /** 不发（静音）。 */
            class Skip(val justClosed: Boolean, val rms: Double) : Decision
        }

        fun onBlock(pcm: ShortArray, nowMs: Long): Decision {
            if (pcm.isEmpty()) return Decision.Skip(false, 0.0)
            val rms = rmsOf(pcm)

            blocks++
            if (blocks <= calibrationBlocks) {
                updateFloor(rms, 0.4)
                return Decision.Skip(false, rms)
            }

            val voice = if (open) rms >= keepThreshold else rms >= openThreshold
            if (voice) {
                lastVoiceAt = nowMs
                if (!open) {
                    open = true
                    val buffered = preRoll.toList()
                    preRoll = ArrayDeque()
                    val merged = ShortArray(buffered.sumOf { it.size } + pcm.size)
                    var off = 0
                    for (b in buffered) { b.copyInto(merged, off); off += b.size }
                    pcm.copyInto(merged, off)
                    return Decision.Send(merged, voice = true, justOpened = true)
                }
                return Decision.Send(pcm, voice = true, justOpened = false)
            }

            updateFloor(rms, 0.03)
            if (!open) {
                push( pcm)
                return Decision.Skip(false, rms)
            }
            if (nowMs - lastVoiceAt >= hangMs) {
                open = false
                push(pcm)
                return Decision.Skip(true, rms)
            }
            // 说话中的静音块继续发：给服务端留断句证据
            return Decision.Send(pcm, voice = true, justOpened = false)
        }

        fun reset() {
            open = false
            lastVoiceAt = 0L
            blocks = 0
            preRoll = ArrayDeque()
            noiseFloor = 0.0
        }

        private fun push(pcm: ShortArray) {
            if (preRollBlocks <= 0) return
            preRoll.addLast(pcm.copyOf())
            while (preRoll.size > preRollBlocks) preRoll.removeFirst()
        }

        private fun updateFloor(rms: Double, weight: Double) {
            if (rms <= 1.0) return
            noiseFloor = if (noiseFloor <= 0.0) rms else noiseFloor * (1 - weight) + rms * weight
        }
    }

    fun rmsOf(pcm: ShortArray): Double {
        if (pcm.isEmpty()) return 0.0
        var sum = 0.0
        for (s in pcm) sum += s.toDouble() * s
        return sqrt(sum / pcm.size)
    }
}
