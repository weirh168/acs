package com.wangzan101.mika.core.vision

import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import java.util.concurrent.atomic.AtomicLong

/**
 * 1.57:看图定位(接地)的尝试/命中统计,进程内累计。
 * 设置页直接显示这行数,真机上不用 logcat 也能看出接地面灵不灵。
 */
object GroundingStats {
    data class Counts(val attempts: Long = 0, val hits: Long = 0, val misses: Long = 0, val bySight: Long = 0)

    private val attempts = AtomicLong()
    private val hits = AtomicLong()
    private val misses = AtomicLong()
    private val bySight = AtomicLong()
    private val _counts = MutableStateFlow(Counts())
    val counts: StateFlow<Counts> = _counts.asStateFlow()

    /** 1.80:每次定位一行明细(时间、目标、命中/未命中、耗时),写文件供真机分析。 */
    var logSink: ((String) -> Unit)? = null

    fun note(line: String) {
        runCatching { logSink?.invoke(line) }
    }

    /** 1.79:给宿主一个出口(写成文件),HONOR 上没有 logcat 也能看统计。 */
    var sink: ((Counts) -> Unit)? = null
    /** 1.99:一次成功接地的「同帧截图 + 框」,给离线复核用(外部真值要同帧才可靠)。 */
    var shotSink: ((ByteArray, IntArray?, String) -> Unit)? = null

    fun shot(png: ByteArray, box: IntArray?, target: String) {
        runCatching { shotSink?.invoke(png, box, target) }
    }

    private fun publish() {
        val c = Counts(attempts.get(), hits.get(), misses.get(), bySight.get())
        _counts.value = c
        runCatching { sink?.invoke(c) }
    }

    /** 1.85:启动时把上次累计的数读回来(HONOR 没 logcat,重启后统计不该归零)。 */
    fun restore(c: Counts) {
        attempts.set(c.attempts); hits.set(c.hits); misses.set(c.misses); bySight.set(c.bySight)
        publish()
    }

    fun attempt() { attempts.incrementAndGet(); publish() }

    fun hit(sight: Boolean) { hits.incrementAndGet(); if (sight) bySight.incrementAndGet(); publish() }

    fun miss() { misses.incrementAndGet(); publish() }
}
