package com.wangzan101.mika.core.macro

/**
 * 一条自动化的**成功判据**：写清楚"世界的哪个可观测状态变了才算做成"。
 *
 * 为什么要有它：任务的完成状态一直是模型自己说的。
 * 说"我发出去了"、"我设好闹钟了"，都没有独立证据。这里把"做成"翻译成
 * 机器能读的东西——系统里的闹钟、磁盘上的文件、屏幕上的控件、会话里的一条消息。
 *
 * 判据由**执行者之外**的一步去读（[CriteriaProbe]），执行者无权填"成功"。
 */
sealed interface Criteria {

    /** 设闹钟：系统的"下一个闹钟"里应该有这个时间。 */
    data class Alarm(val hour: Int, val minute: Int, val label: String? = null) : Criteria

    /** 写文件：文件存在且不小于 [minBytes]。 */
    data class FileExists(val path: String, val minBytes: Long = 1) : Criteria

    /** 界面到位：当前屏上应该出现 [label] 这个控件/文字。 */
    data class ScreenNode(val label: String) : Criteria

    /** 发消息：目标会话里应该出现 [text]。 */
    data class Message(val target: String, val text: String) : Criteria

    /**
     * 文件内容指纹：文件的 sha256 应以 [sha256Prefix] 开头。
     *
     * 为什么需要它：只判"文件存在"挡不住"内容还是旧的"。
     * 比如定时把报表写到同一个路径，昨天的文件也在，存在判据会误报成功；
     * 对内容指纹就能确认这次真的写进去了（写坏的、没写的都对不上）。
     *
     * 前缀匹配（8~64 位十六进制）：太长写不进表单，太短又容易撞。
     */
    data class FileHash(val path: String, val sha256Prefix: String) : Criteria
}

/**
 * 探针读回来的**观测事实**。执行者只负责产生它，不能改写成"成功"。
 */
data class Observed(
    /** 闹钟：读到的下一个闹钟（本地时间），没有则为 null。 */
    val alarmHour: Int? = null,
    val alarmMinute: Int? = null,
    /** 文件：是否存在、多大。 */
    val fileExists: Boolean? = null,
    val fileBytes: Long? = null,
    /** 屏幕上读到的文字。 */
    val screenTexts: List<String> = emptyList(),
    /** 文件内容指纹（sha256，十六进制小写）；读不到为 null。 */
    val fileSha256: String? = null,
    /** 读探针本身是否成功（权限不足、接口抛异常时为 false）。 */
    val readOk: Boolean = true,
    /** 读失败的原因，给用户看。 */
    val readError: String? = null,
)

/**
 * 判据裁决：拿 [Criteria] 与 [Observed] 对比。
 *
 * 只有三种结论，和任务状态一一对应：
 * - [Verdict.Done]     证据齐了
 * - [Verdict.NotDone]  证据明确不符（说明卡在哪）
 * - [Verdict.Unknown]  读不到证据——**不能算成功**
 */
object CriteriaJudge {

    enum class Verdict { Done, NotDone, Unknown }

    data class Report(
        val verdict: Verdict,
        val detail: String,
        /** 建议的"换条路子"提示，失败时才非空。 */
        val retryHint: String? = null,
    )

    fun judge(criteria: Criteria, observed: Observed): Report {
        if (!observed.readOk) {
            return Report(Verdict.Unknown, observed.readError ?: "探针读不到真实状态，无法判定")
        }
        return when (criteria) {
            is Criteria.Alarm -> judgeAlarm(criteria, observed)
            is Criteria.FileExists -> judgeFile(criteria, observed)
            is Criteria.ScreenNode -> judgeScreen(criteria, observed)
            is Criteria.Message -> judgeMessage(criteria, observed)
            is Criteria.FileHash -> judgeHash(criteria, observed)
        }
    }

    private fun judgeAlarm(c: Criteria.Alarm, o: Observed): Report {
        val h = o.alarmHour
        val m = o.alarmMinute
        val want = "%02d:%02d".format(c.hour, c.minute)
        if (h == null || m == null) {
            return Report(Verdict.NotDone, "系统里没有下一个闹钟（期望 $want）", "换条路子：确认闹钟 App 真收到了这个请求")
        }
        val got = "%02d:%02d".format(h, m)
        if (h == c.hour && m == c.minute) {
            return Report(Verdict.Done, "系统下一个闹钟就是 $got")
        }
        // 安卓只暴露"最近的那个闹钟"。如果系统里已经有一个更早的闹钟占了位置，
        // 我们**看不到**后来设的这个 —— 这是"读不到"，不是"没做到"。
        // 真机上就吃过这个亏：明天 08:22 已存在，再设 09:45 会被判成失败。
        val earlier = (h * 60 + m) < (c.hour * 60 + c.minute)
        return if (earlier) {
            Report(
                Verdict.Unknown,
                "系统里还有更早的闹钟 $got，安卓只暴露最近那个，无法确认 $want 是否已建好",
                "换条路子：换个更早的时间试，或让用户确认闹钟列表里有没有 $want",
            )
        } else {
            Report(
                Verdict.NotDone,
                "系统的下一个闹钟是 $got，期望 $want 没有出现",
                "换条路子：确认闹钟 App 真的收到了请求（EXTRA_SKIP_UI 可能被机型忽略）",
            )
        }
    }

    private fun judgeFile(c: Criteria.FileExists, o: Observed): Report {
        if (o.fileExists != true) {
            return Report(Verdict.NotDone, "文件不存在：${c.path}", "换条路子：确认路径可写、目录存在")
        }
        val bytes = o.fileBytes ?: 0L
        if (bytes < c.minBytes) {
            return Report(Verdict.NotDone, "文件只有 $bytes 字节（要求 ≥ ${c.minBytes}）：${c.path}", "换条路子：写入可能被截断，重写一次")
        }
        return Report(Verdict.Done, "文件存在且 $bytes 字节：${c.path}")
    }

    private fun judgeHash(c: Criteria.FileHash, o: Observed): Report {
        val want = c.sha256Prefix.trim().lowercase()
        if (want.isEmpty()) {
            return Report(Verdict.Unknown, "判据里没写指纹前缀，无法判断", "换条路子：补上 sha256 前缀")
        }
        if (o.fileExists == false) {
            return Report(Verdict.NotDone, "文件不存在：${c.path}", "换条路子：确认路径可写、目录存在")
        }
        val got = o.fileSha256?.lowercase()
        if (got.isNullOrEmpty()) {
            // 文件在但读不出指纹，不能猜
            return Report(Verdict.Unknown, "读不到文件指纹：${c.path}", "换条路子：确认这个路径可读")
        }
        if (got.startsWith(want)) {
            return Report(Verdict.Done, "文件内容指纹对得上：${got.take(12)}…")
        }
        return Report(
            Verdict.NotDone,
            "文件内容指纹对不上（现在是 ${got.take(12)}…，期望以 $want 开头）",
            "换条路子：内容可能没写进去，或写的是另一份",
        )
    }

    private fun judgeScreen(c: Criteria.ScreenNode, o: Observed): Report {
        val hit = o.screenTexts.any { MacroLabelMatcher.same(c.label, it) }
        if (hit) return Report(Verdict.Done, "屏幕上出现了「${c.label}」")
        val seen = o.screenTexts.take(6).joinToString("、")
        return Report(
            Verdict.NotDone,
            "屏幕上没有「${c.label}」（看到的是：$seen）",
            "换条路子：目标页可能换了文案，先看录制时的写法",
        )
    }

    private fun judgeMessage(c: Criteria.Message, o: Observed): Report {
        // 这里只做"文字在不在屏上"的弱判定；强判定走 SideEffectGate（否定信号/对象唯一）
        val hasText = o.screenTexts.any { it.contains(c.text) || MacroLabelMatcher.same(c.text, it) }
        if (!hasText) {
            return Report(Verdict.NotDone, "会话「${c.target}」里没看到这条内容", "换条路子：确认发送按钮真按到了")
        }
        return Report(Verdict.Done, "会话「${c.target}」里出现了这条内容")
    }
}
