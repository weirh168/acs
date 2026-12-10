package com.wangzan101.mika.core.usage

import com.wangzan101.mika.core.model.Usage
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.addJsonArray
import kotlinx.serialization.json.addJsonObject
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.intOrNull
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.longOrNull
import kotlinx.serialization.json.put
import kotlinx.serialization.json.putJsonArray
import kotlinx.serialization.json.putJsonObject
import java.io.File
import java.time.Instant
import java.time.ZoneId
import java.util.concurrent.Executors
import java.util.concurrent.ScheduledExecutorService
import java.util.concurrent.TimeUnit

/** 一格的归属:哪个服务商、哪个模型、哪个用途。 */
data class UsageKey(val providerId: String, val model: String, val purpose: UsagePurpose)

/** 一格里累计的数:输入(含缓存命中)、输出、缓存命中的 token,实际 HTTP 请求次数,其中没有对应最终用量的次数。 */
data class UsageCounts(
    val input: Long = 0,
    val output: Long = 0,
    val cached: Long = 0,
    val calls: Long = 0,
    val callsWithoutUsage: Long = 0,
) {
    operator fun plus(o: UsageCounts) =
        UsageCounts(input + o.input, output + o.output, cached + o.cached, calls + o.calls, callsWithoutUsage + o.callsWithoutUsage)

    companion object {
        fun of(usage: Usage?, httpAttempts: Int = 1): UsageCounts {
            val calls = httpAttempts.coerceAtLeast(0).toLong()
            val withoutUsage = (calls - if (usage == null) 0 else 1).coerceAtLeast(0)
            return UsageCounts(
                usage?.inputTokens?.toLong() ?: 0,
                usage?.outputTokens?.toLong() ?: 0,
                usage?.cachedInputTokens?.toLong() ?: 0,
                calls = calls,
                callsWithoutUsage = withoutUsage,
            )
        }
    }
}

/** [hour] 是 UTC 整点桶:从 1970-01-01T00:00Z 起的第几个小时。 */
data class UsageRow(val hour: Long, val key: UsageKey, val counts: UsageCounts)

/** 账本此刻的全部内容;[providerNames] 是每个服务商最近一次记账时的名字(服务商删了也留着)。 */
data class UsageSnapshot(val rows: List<UsageRow>, val providerNames: Map<String, String>) {
    companion object {
        val EMPTY = UsageSnapshot(emptyList(), emptyMap())
    }
}

/**
 * 读账本时发现的问题:整份读不出(版本对不上)已改名留档,或者有个别行读不出被跳过。
 * [backup] 非空时是原文件留档到哪儿——历史没被删掉,但这次读到的比文件里的少,调用方可以据此提示用户。
 */
data class UsageLoadIssue(val skippedRows: Int = 0, val backup: File? = null) {
    val isClean: Boolean get() = skippedRows == 0 && backup == null

    companion object {
        val NONE = UsageLoadIssue()
    }
}

/**
 * 本机的 token 用量账本按 UTC 小时累计。若本地午夜落在小时内，午夜后的用量另存一格供每日预算使用。
 * 本地时区每次用时现取([zone]):进程没退出时手机改了时区,之后的拆格和「今天」就按新时区算。
 *
 * 记账([record])只在内存里加一笔,多个线程同时记也安全;改动后等 [flushDelayMs] 由一个后台线程整份写出
 * (先写临时文件再改名,写到一半断电不会坏掉原文件),进程被杀时最多丢掉最后这几秒。
 * 只留最近 [keepDays] 天,更早的在读入和写出时丢掉。文件读不出(不是这份格式、或版本对不上)时把原件改名留档
 * 再从空账本开始([loadIssue] 告诉调用方留档到哪儿);个别行读不出只跳过那一行,其余照读。
 */
class UsageLedger(
    private val file: File,
    private val now: () -> Long = System::currentTimeMillis,
    private val flushDelayMs: Long = 2_000,
    private val keepDays: Int = KEEP_DAYS,
    private val zone: () -> ZoneId = ZoneId::systemDefault,
) : UsageSink {
    private data class Cell(val hour: Long, val key: UsageKey, val offsetMs: Long = 0) {
        val startMs: Long get() = hour * HOUR_MS + offsetMs
    }

    private val lock = Any()
    private val writeLock = Any()
    private val cells = HashMap<Cell, UsageCounts>()
    private val names = HashMap<String, String>()
    private var dirty = false
    private var flushQueued = false

    private val writer: ScheduledExecutorService by lazy {
        Executors.newSingleThreadScheduledExecutor { r -> Thread(r, "usage-ledger").apply { isDaemon = true } }
    }

    private val _version = MutableStateFlow(0L)
    /** 每记一笔加一;界面跟着它重新统计。 */
    val version: StateFlow<Long> = _version.asStateFlow()

    /** 读账本时发现的问题;读得干净为 [UsageLoadIssue.NONE]。声明在 [init] 之前,读文件时才有地方写。 */
    var loadIssue: UsageLoadIssue = UsageLoadIssue.NONE
        private set

    init {
        load()
    }

    override fun record(source: UsageSource, usage: Usage?) = record(source, usage, httpAttempts = 1)

    override fun record(source: UsageSource, usage: Usage?, httpAttempts: Int) {
        // 本地组包就失败、从未发请求时,运行记录仍算逻辑调用,但用量账本没有可计的次数或 token。
        if (httpAttempts <= 0 && usage == null) return
        val at = now()
        val hour = Math.floorDiv(at, HOUR_MS)
        val z = zone()
        val midnight = Instant.ofEpochMilli(at).atZone(z).toLocalDate().atStartOfDay(z).toInstant().toEpochMilli()
        val offset = (midnight - hour * HOUR_MS).coerceAtLeast(0)
        val cell = Cell(hour, UsageKey(source.providerId, source.model, source.purpose), offset)
        val counts = UsageCounts.of(usage, httpAttempts)
        val queue = synchronized(lock) {
            cells[cell] = (cells[cell] ?: UsageCounts()) + counts
            if (source.providerName.isNotEmpty()) names[source.providerId] = source.providerName
            dirty = true
            !flushQueued.also { flushQueued = true }
        }
        _version.update { it + 1 }
        if (queue) writer.schedule({ runCatching { flush() } }, flushDelayMs, TimeUnit.MILLISECONDS)
    }

    fun snapshot(): UsageSnapshot = synchronized(lock) {
        val hours = cells.entries.groupingBy { it.key.copy(offsetMs = 0) }
            .fold(UsageCounts()) { total, entry -> total + entry.value }
        UsageSnapshot(hours.map { (c, n) -> UsageRow(c.hour, c.key, n) }, HashMap(names))
    }

    /** 这家服务商在当前本地日历日的已报告输入加输出;主动能力的用量有自己的预算,不算在内。 */
    fun providerTokensToday(providerId: String): Long =
        tokensToday { it.providerId == providerId && it.purpose != UsagePurpose.Proactive }

    /** 主动能力在当前本地日历日的已报告输入加输出,各服务商合计。 */
    fun proactiveTokensToday(): Long = tokensToday { it.purpose == UsagePurpose.Proactive }

    /** 主动能力在当前本地日历日实际发出的请求数,各服务商合计;服务商不报用量时 Token 数是 0,靠它兜底。 */
    fun proactiveCallsToday(): Long = today({ it.purpose == UsagePurpose.Proactive }) { it.calls }

    /** 当前本地日历日里、[key] 选中的格子的输入加输出。 */
    private fun tokensToday(key: (UsageKey) -> Boolean): Long = today(key) { it.input + it.output }

    /** 当前本地日历日里、[key] 选中的格子各取 [amount] 再合计。 */
    private fun today(key: (UsageKey) -> Boolean, amount: (UsageCounts) -> Long): Long {
        val z = zone()
        val today = Instant.ofEpochMilli(now()).atZone(z).toLocalDate()
        val start = today.atStartOfDay(z).toInstant().toEpochMilli()
        val end = today.plusDays(1).atStartOfDay(z).toInstant().toEpochMilli()
        return synchronized(lock) {
            cells.entries.sumOf { (cell, counts) ->
                if (key(cell.key) && cell.startMs in start until end) amount(counts) else 0L
            }
        }
    }

    /** 有没写出的改动就当场写出(后台线程定时调;测试和退出前也可直接调)。写失败时留着改动,下次再写。 */
    fun flush() {
        synchronized(writeLock) {
            val text = synchronized(lock) {
                flushQueued = false
                if (!dirty) return
                dirty = false
                prune()
                serialize()
            }
            try {
                writeAtomically(text)
            } catch (e: Exception) {
                synchronized(lock) { dirty = true }
                throw e
            }
        }
    }

    private fun cutoffHour(): Long = Math.floorDiv(now(), HOUR_MS) - keepDays * 24L

    private fun prune() {
        val cutoff = cutoffHour()
        cells.keys.removeAll { it.hour < cutoff }
    }

    private fun serialize(): String {
        val keys = cells.keys.map { it.key }.distinct()
        val index = keys.withIndex().associate { (i, k) -> k to i }
        return buildJsonObject {
            put("version", FORMAT)
            putJsonObject("names") { names.forEach { (id, n) -> put(id, n) } }
            putJsonArray("keys") {
                keys.forEach { k -> addJsonObject { put("provider", k.providerId); put("model", k.model); put("purpose", k.purpose.key) } }
            }
            putJsonArray("rows") {
                cells.entries.sortedBy { it.key.hour }.forEach { (c, n) ->
                    addJsonArray {
                        add(JsonPrimitive(c.hour)); add(JsonPrimitive(index.getValue(c.key)))
                        add(JsonPrimitive(n.input)); add(JsonPrimitive(n.output)); add(JsonPrimitive(n.cached))
                        add(JsonPrimitive(n.calls)); add(JsonPrimitive(n.callsWithoutUsage))
                        if (c.offsetMs != 0L) add(JsonPrimitive(c.offsetMs))
                    }
                }
            }
        }.toString()
    }

    private fun load() {
        if (!file.isFile) return
        val root = runCatching { Json.parseToJsonElement(file.readText()).jsonObject }.getOrNull()
        // 根本不是这份格式,或者版本对不上(别的程序写的、写坏了、更新过的格式):不能当成空账本接着记,
        // 否则下一次写出就把整份历史抹了。先把原件改名留档,再空账本开始,留到哪儿交给调用方。
        if (root == null || (root["version"] as? JsonPrimitive)?.intOrNull != FORMAT) {
            loadIssue = UsageLoadIssue(backup = quarantine())
            return
        }
        // 名字只是显示用:一条读不出不该影响用量
        (root["names"] as? JsonObject)?.forEach { (id, n) -> (n as? JsonPrimitive)?.let { names[id] = it.content } }
        val keys = root["keys"]?.jsonArray.orEmpty().map { e ->
            runCatching {
                val o = e.jsonObject
                UsageKey(
                    o.getValue("provider").jsonPrimitive.content, o.getValue("model").jsonPrimitive.content,
                    UsagePurpose.of(o.getValue("purpose").jsonPrimitive.content),
                )
            }.getOrNull()
        }
        val cutoff = cutoffHour()
        var skipped = 0
        for (e in root["rows"]?.jsonArray.orEmpty()) {
            // 一行 8 个字段,前 7 个缺一个、或者指到不存在的 key:只跳过这一行,不把整份账本清空
            val r = (e as? JsonArray)?.map { it as? JsonPrimitive }
            val hour = r?.getOrNull(0)?.longOrNull
            val key = r?.getOrNull(1)?.intOrNull?.let(keys::getOrNull)
            val counts = r?.let { c ->
                listOfNotNull(
                    c.getOrNull(2)?.longOrNull, c.getOrNull(3)?.longOrNull, c.getOrNull(4)?.longOrNull,
                    c.getOrNull(5)?.longOrNull, c.getOrNull(6)?.longOrNull,
                )
            }
            if (hour == null || key == null || counts == null || counts.size != 5) {
                skipped++
                continue
            }
            if (hour < cutoff) continue
            // Older rows have no midnight split; keep their original hour-start timestamp.
            val offset = r?.getOrNull(7)?.longOrNull?.takeIf { it in 0 until HOUR_MS } ?: 0L
            val cell = Cell(hour, key, offset)
            val n = UsageCounts(counts[0], counts[1], counts[2], counts[3], counts[4])
            cells[cell] = (cells[cell] ?: UsageCounts()) + n
        }
        if (skipped > 0) loadIssue = UsageLoadIssue(skippedRows = skipped)
    }

    /**
     * 把读不懂的账本改名留档(不删),返回留到哪儿;返回 null 表示连复制都没成功,原文件仍原样留着。
     * 挪不动(被别的进程占着)时退一步复制一份:原件会在下次写出时被替换,但内容留在留档里。
     */
    private fun quarantine(): File? {
        val base = file.name + ".corrupt-" + now()
        var target = File(file.parentFile, base)
        var n = 0
        while (target.exists()) target = File(file.parentFile, "$base-${++n}")
        val saved = try {
            java.nio.file.Files.move(
                file.toPath(), target.toPath(),
                java.nio.file.StandardCopyOption.ATOMIC_MOVE,
            )
            true
        } catch (e: Exception) {
            runCatching {
                java.nio.file.Files.copy(
                    file.toPath(), target.toPath(),
                    java.nio.file.StandardCopyOption.REPLACE_EXISTING,
                )
                file.delete()
            }.isSuccess
        }
        return target.takeIf { saved }
    }

    private fun writeAtomically(text: String) {
        file.parentFile?.mkdirs()
        val tmp = File(file.parentFile, file.name + ".tmp")
        tmp.writeText(text)
            // 先 delete 再 rename 有断电窗口(Windows 上 renameTo 覆盖必然失败,所以每次都走这条):
            // 中途掉电/被杀 = 账本消失,下次被当成全新账本。用 ATOMIC_MOVE 原子替换,与 TraceDisk/RunMetricsStore 一致
            java.nio.file.Files.move(
                tmp.toPath(), file.toPath(),
                java.nio.file.StandardCopyOption.REPLACE_EXISTING,
                java.nio.file.StandardCopyOption.ATOMIC_MOVE,
            )
    }

    companion object {
        const val KEEP_DAYS = 400
        const val HOUR_MS = 3_600_000L
        private const val FORMAT = 1
    }
}