package com.wangzan101.mika.core.knowledge

import kotlinx.serialization.json.Json
import kotlinx.serialization.json.double
import kotlinx.serialization.json.int
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeTrue
import org.junit.Test
import java.io.File
import java.nio.file.Files
import java.util.concurrent.TimeUnit

/** 起号助手脚本的确定性计算：有 Python 时实跑一遍，没有就跳过。 */
class QihaoAssistantScriptTest {
    private val script = File("src/main/resources/skills/qihao-assistant/scripts/qihao.py")

    private fun python(): List<String>? {
        for (cmd in listOf(listOf("python"), listOf("python3"), listOf("py", "-3"))) {
            val ok = runCatching {
                val p = ProcessBuilder(cmd + "--version").redirectErrorStream(true).start()
                p.waitFor(5, TimeUnit.SECONDS) && p.exitValue() == 0
            }.getOrDefault(false)
            if (ok) return cmd
        }
        return null
    }

    private fun run(py: List<String>, state: File, command: String, payload: String = "{}"): Pair<Int, String> {
        val payloadFile = File(state.parentFile, "payload.json")
        payloadFile.writeText(payload, Charsets.UTF_8)
        val cmd = py + listOf(script.path, "--state", state.path, command, "--json-file", payloadFile.path)
        val p = ProcessBuilder(cmd).redirectErrorStream(true).start()
        val out = p.inputStream.bufferedReader(Charsets.UTF_8).readText()
        return p.waitFor() to out
    }

    @Test fun scriptComputesScoreAdaptationAndReview() {
        val py = python()
        assumeTrue("no python available", py != null)
        val dir = Files.createTempDirectory("qihao-assistant-test").toFile()
        val state = File(dir, "state.json")
        try {
            val (c0, out0) = run(py!!, state, "rules")
            assertEquals(out0, 0, c0)
            assertTrue(out0.contains("\"ok\": true"))

            val (c1, out1) = run(py, state, "profile.create",
                """{"name":"测试号","platform":"douyin","creatorType":"career"}""")
            assertEquals(out1, 0, c1)
            val acct = Json.parseToJsonElement(out1).jsonObject["account"]!!.jsonObject["id"]!!.jsonPrimitive.content

            val (c2, out2) = run(py, state, "topic.add", """{"accountId":"$acct","title":"选题"}""")
            assertEquals(out2, 0, c2)
            val tid = Json.parseToJsonElement(out2).jsonObject["topic"]!!.jsonObject["id"]!!.jsonPrimitive.content

            val (c3, out3) = run(py, state, "topic.score",
                """{"id":"$tid","dims":{"flow":10,"fit":10,"diff":10,"monetize":10,"evergreen":10,"cost":10,"risk":10}}""")
            assertEquals(out3, 0, c3)
            val topic = Json.parseToJsonElement(out3).jsonObject["topic"]!!.jsonObject
            assertEquals(100, topic["score"]!!.jsonPrimitive.int)
            assertEquals("做", topic["verdict"]!!.jsonPrimitive.content)

            val (c4, out4) = run(py, state, "publish.add",
                """{"accountId":"$acct","title":"一个超过二十个字的小红书标题用来测试告警功能","mediaType":"video","platforms":["xiaohongshu"]}""")
            assertEquals(out4, 0, c4)
            val pid = Json.parseToJsonElement(out4).jsonObject["post"]!!.jsonObject["id"]!!.jsonPrimitive.content

            val (c5, out5) = run(py, state, "publish.adapt", """{"id":"$pid"}""")
            assertEquals(out5, 0, c5)
            val adaptation = Json.parseToJsonElement(out5).jsonObject["adaptation"]!!.jsonObject
            val dispatch = adaptation["dispatch"]!!.jsonArray[0].jsonObject
            assertTrue(out5, dispatch["warnings"]!!.jsonArray.isNotEmpty())
            assertEquals("xiaohongshu_publish", dispatch["publisher"]!!.jsonPrimitive.content)

            val (c6, out6) = run(py, state, "publish.ship",
                """{"id":"$pid","publishedAt":"2026-12-18T10:00:00Z","metrics":{"views":1000,"likes":80,"comments":10,"shares":5}}""")
            assertEquals(out6, 0, c6)

            val (c7, out7) = run(py, state, "review.monthly",
                """{"month":"2026-12","followers":1000,"followersChange":50,"plannedPosts":10}""")
            assertEquals(out7, 0, c7)
            val review = Json.parseToJsonElement(out7).jsonObject["review"]!!.jsonObject
            val snapshot = review["account_snapshot"]!!.jsonObject
            assertEquals(9.5, snapshot["avg_engagement_rate_pct"]!!.jsonPrimitive.double, 0.001)
            assertTrue(out7, review["warnings"]!!.jsonArray.isNotEmpty())
        } finally {
            dir.deleteRecursively()
        }
    }
}
