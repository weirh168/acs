package com.wangzan101.mika.core.record

import kotlinx.serialization.builtins.ListSerializer
import kotlinx.serialization.json.Json
import java.io.File
import java.nio.file.Files
import java.nio.file.StandardCopyOption

/**
 * 每次运行一份小结([RunMetrics]),一行一份存在 [file](JSON Lines),只留最近 [keep] 份;运行记录只留最近 30 次,
 * 小结不跟着清,统计看得到更多次。运行收尾时记一份,交出回答后判了结局再补上([update])。
 * 读不出的行跳过并计数([skippedLines]),整份重写前先把原文件留一份([backup]),坏行不会因为下一次写就没人看得见;
 * 写是整份写到临时文件再换上,写不成只丢这一次,失败交给 [onWriteError] 而不是吞掉。
 * 同一个文件可能有几个实例(每个页面、每次运行各开一个),读写用进程内同一把锁。
 */
class RunMetricsStore(
    private val file: File,
    private val keep: Int = DEFAULT_KEEP,
    /** 写失败时通知一次(默认什么都不做):core 没有日志设施,静默吞掉会让「小结一直在丢」没人发现。 */
    private val onWriteError: (Throwable) -> Unit = {},
) {
    init { require(keep > 0) { "keep must be positive" } }

    /** 上次读文件时跳过、已经留档的坏行数;读得干净为 0。 */
    var skippedLines: Int = 0
        private set

    /** 坏行留档到哪儿;没留过为 null。 */
    var backup: File? = null
        private set

    /** 旧的在前。 */
    fun all(): List<RunMetrics> = synchronized(LOCK) { read() }

    /**
     * 这几次运行的小结,按运行编号;没有的不在里面。只解析含这些编号的行(解析后再核对编号),
     * 不把整个文件(最多 [keep] 份)都解析一遍。
     */
    fun byIds(runIds: Set<String>): Map<String, RunMetrics> = synchronized(LOCK) {
        val ids = runIds.filter { it.isNotEmpty() }
        if (ids.isEmpty() || !file.isFile) return@synchronized emptyMap()
        val lines = runCatching { file.readLines() }.getOrDefault(emptyList())
        lines.asSequence()
            .filter { line -> ids.any { line.contains(it) } }
            .mapNotNull { runCatching { JSON.decodeFromString(RunMetrics.serializer(), it) }.getOrNull() }
            .filter { it.runId in runIds }
            .associateBy { it.runId }
    }

    /** 最近 [n] 份(旧的在前);[n] 为 null 时全部。 */
    fun recent(n: Int?): List<RunMetrics> = all().let { if (n == null) it else it.takeLast(n) }

    /** 记一份;同一次运行已有的换掉。 */
    fun append(m: RunMetrics) = synchronized(LOCK) {
        write(read().filter { m.runId.isEmpty() || it.runId != m.runId } + m)
    }

    /** 改一次运行的那一份;没有就不动。 */
    fun update(runId: String, change: (RunMetrics) -> RunMetrics) = synchronized(LOCK) {
        val list = read()
        if (list.none { it.runId == runId }) return@synchronized
        write(list.map { if (it.runId == runId) change(it) else it })
    }

    private fun read(): List<RunMetrics> {
        if (!file.isFile) return emptyList()
        val lines = runCatching { file.readLines() }.getOrDefault(emptyList())
        var bad = 0
        val kept = lines.filter { it.isNotBlank() }
            .mapNotNull { line -> runCatching { JSON.decodeFromString(RunMetrics.serializer(), line) }.getOrElse { bad++; null } }
        skippedLines = bad
        return kept
    }

    private fun write(list: List<RunMetrics>) {
        runCatching {
            // 读不懂的行还留在原文件里:这一份重写会把它们抹掉,先留一份(见 [backup])
            preserveBadLines()
            file.parentFile?.mkdirs()
            val tmp = File(file.path + ".tmp")
            tmp.writeText(list.takeLast(keep).joinToString("") { JSON.encodeToString(RunMetrics.serializer(), it) + "\n" })
            Files.move(tmp.toPath(), file.toPath(), StandardCopyOption.REPLACE_EXISTING, StandardCopyOption.ATOMIC_MOVE)
        }.onFailure(onWriteError)
    }

    /** 原文件里有读不懂的行时先复制一份留档,再让这次重写把它们换掉;复制不成就放弃这次写,原文件不动。 */
    private fun preserveBadLines() {
        if (skippedLines == 0 || !file.isFile) return
        val target = File(file.path + ".corrupt-" + System.currentTimeMillis())
        Files.copy(file.toPath(), target.toPath(), StandardCopyOption.REPLACE_EXISTING)
        backup = target
        skippedLines = 0
    }

    companion object {
        const val DEFAULT_KEEP = 500
        const val FILE_NAME = "run-metrics.jsonl"
        private val LOCK = Any()
        val JSON = Json { ignoreUnknownKeys = true }

        /** 导出给人分析用:一个 JSON 数组,旧的在前。 */
        fun export(list: List<RunMetrics>): String = EXPORT.encodeToString(ListSerializer(RunMetrics.serializer()), list)

        private val EXPORT = Json { encodeDefaults = true }
    }
}
