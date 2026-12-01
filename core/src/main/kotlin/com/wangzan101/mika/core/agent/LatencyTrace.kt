package com.wangzan101.mika.core.agent

/**
 * 首响/分段的统一打点:一个 requestId 串起"说完 → 识别终稿 → 模型首 token → 第一个动作 → 第一声播放"。
 * App 把 [sink] 接到 files/latency.log,一行一个 span;PC 侧脚本按 rid 算 P50/P90/P99。
 */
object LatencyTrace {
    var sink: ((String) -> Unit)? = null

    @Volatile
    private var rid: String = ""

    @Volatile
    private var beganAt: Long = 0L

    /** 一次语音输入的开始(按下说话)。 */
    fun begin(): String {
        rid = "r" + System.currentTimeMillis().toString(36)
        beganAt = System.currentTimeMillis()
        once.clear()
        emit("voice.start")
        return rid
    }

    fun current(): String = rid

    /** 这次任务是不是刚由语音发起(6 秒内开始过语音输入)。 */
    fun isRecentVoice(now: Long = System.currentTimeMillis()): Boolean = beganAt > 0L && now - beganAt < 6_000L

    fun mark(span: String) {
        if (rid.isEmpty()) rid = "r" + System.currentTimeMillis().toString(36)
        // 不是从语音开始的(打字/广播/定时):第一笔就是这次请求的起点
        if (beganAt == 0L) beganAt = System.currentTimeMillis()
        emit(span)
    }

    private val once = HashSet<String>()
    private var onceRid = ""

    /** 同一次请求只记一次(首 token、第一个动作);换了 rid 就重新计。 */
    fun markOnce(span: String) {
        if (onceRid != rid) {
            once.clear()
            onceRid = rid
        }
        if (!once.add(span)) return
        mark(span)
    }

    /** 新任务开始:语音那次已在 5 秒内就沿用它的 rid,否则另起一次。 */
    fun beginTask() {
        val now = System.currentTimeMillis()
        if (rid.isEmpty() || beganAt == 0L || now - beganAt > 5_000L) {
            rid = "r" + now.toString(36)
            beganAt = now
            once.clear()
            onceRid = rid
        }
        mark("task.start")
    }

    private fun emit(span: String) {
        val fn = sink ?: return
        val now = System.currentTimeMillis()
        val since = if (beganAt > 0L) now - beganAt else 0L
        runCatching { fn("ts=" + now + " rid=" + rid + " span=" + span + " since=" + since) }
    }
}
