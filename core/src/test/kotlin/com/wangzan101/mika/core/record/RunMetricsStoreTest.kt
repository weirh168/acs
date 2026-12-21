package com.wangzan101.mika.core.record

import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

class RunMetricsStoreTest {
    @get:Rule val tmp = TemporaryFolder()

    private val file get() = tmp.root.resolve("files/${RunMetricsStore.FILE_NAME}")
    private fun m(id: String, total: Long = 1_000, outcome: String = "succeeded") = RunMetrics(runId = id, totalMs = total, ended = true, outcome = outcome)

    @Test fun keepsOnlyTheLatestOnes() {
        val s = RunMetricsStore(file, keep = 3)
        (1..5).forEach { s.append(m("r$it")) }
        assertEquals(listOf("r3", "r4", "r5"), s.all().map { it.runId })
        assertEquals(3, file.readLines().count { it.isNotBlank() })
    }

    @Test fun survivesANewInstance() {
        RunMetricsStore(file).append(m("r1", total = 4_200))
        val back = RunMetricsStore(file).all().single()
        assertEquals("r1", back.runId)
        assertEquals(4_200L, back.totalMs)
    }

    @Test fun recentTakesTheNewestN() {
        val s = RunMetricsStore(file)
        (1..4).forEach { s.append(m("r$it")) }
        assertEquals(listOf("r3", "r4"), s.recent(2).map { it.runId })
        assertEquals(4, s.recent(null).size)
    }

    @Test fun sameRunIsReplacedNotDuplicated() {
        val s = RunMetricsStore(file)
        s.append(m("r1", total = 1))
        s.append(m("r1", total = 2))
        assertEquals(listOf(2L), s.all().map { it.totalMs })
    }

    @Test fun updateChangesOnlyThatRun() {
        val s = RunMetricsStore(file)
        s.append(m("r1")); s.append(m("r2"))
        s.update("r1") { it.copy(judged = "partial") }
        s.update("missing") { it.copy(judged = "done") }
        assertEquals(listOf("partial", null), s.all().map { it.judged })
    }

    @Test fun skipsCorruptLines() {
        file.parentFile.mkdirs()
        file.writeText("{not json\n" + RunMetricsStore.JSON.encodeToString(RunMetrics.serializer(), m("ok")) + "\n\n")
        assertEquals(listOf("ok"), RunMetricsStore(file).all().map { it.runId })
    }

    @Test fun wholeFileCorruptReadsEmptyAndRecovers() {
        file.parentFile.mkdirs()
        file.writeBytes(byteArrayOf(0, 1, 2, -1, -2))
        val s = RunMetricsStore(file)
        assertTrue(s.all().isEmpty())
        s.append(m("r1"))
        assertEquals(listOf("r1"), s.all().map { it.runId })
    }

    @Test fun badLinesAreCountedAndKeptBesideTheRewrittenFile() {
        file.parentFile.mkdirs()
        file.writeText("{not json\n" + RunMetricsStore.JSON.encodeToString(RunMetrics.serializer(), m("ok")) + "\n")
        val s = RunMetricsStore(file)
        assertEquals(listOf("ok"), s.all().map { it.runId })
        assertEquals("读不出的行要数出来,不是悄悄丢掉", 1, s.skippedLines)
        s.append(m("r2"))
        val backup = s.backup
        assertNotNull("下一次写会把坏行换掉,先留一份", backup)
        assertTrue("{not json" in backup!!.readText())
        assertEquals(listOf("ok", "r2"), s.all().map { it.runId })
    }

    @Test fun writeFailureIsReportedInsteadOfSwallowed() {
        // 父路径是个文件:mkdirs 不成,tmp 写不进去
        val blocked = tmp.root.resolve("blocked").apply { writeText("x") }
        val reported = mutableListOf<Throwable>()
        val s = RunMetricsStore(blocked.resolve(RunMetricsStore.FILE_NAME), onWriteError = { reported += it })
        s.append(m("r1"))
        assertEquals("写失败要让调用方知道(core 没有日志设施)", 1, reported.size)
        assertTrue(s.all().isEmpty())
    }

    @Test fun missingFileIsEmpty() {
        assertTrue(RunMetricsStore(file).all().isEmpty())
    }

    @Test fun exportsAJsonArrayWithEveryField() {
        val out = Json.parseToJsonElement(RunMetricsStore.export(listOf(m("r1"), m("r2", outcome = "failed")))) as JsonArray
        assertEquals(2, out.size)
        val first = out[0] as JsonObject
        assertEquals(JsonPrimitive("r1"), first["runId"])
        // 默认值也写出来,分析时字段齐全
        assertTrue(first.containsKey("firstFeedbackMs"))
        assertTrue(first.containsKey("observeMs"))
        assertTrue(first.containsKey("judged"))
    }

    @Test fun byIdsReadsOnlyTheAskedRuns() {
        val s = RunMetricsStore(file)
        (1..4).forEach { s.append(m("r$it", total = it * 1_000L)) }
        // "r1" 是 "r10" 的一部分:按行粗筛后再核对编号,不会多拿
        s.append(m("r10"))
        val got = s.byIds(setOf("r1", "r3", "gone"))
        assertEquals(setOf("r1", "r3"), got.keys)
        assertEquals(3_000L, got.getValue("r3").totalMs)
        assertEquals(emptyMap<String, RunMetrics>(), s.byIds(emptySet()))
        assertEquals(emptyMap<String, RunMetrics>(), RunMetricsStore(tmp.root.resolve("none.jsonl")).byIds(setOf("r1")))
    }
}
