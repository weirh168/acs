package com.wangzan101.mika.core.remote

import com.wangzan101.mika.core.agent.TaskState
import com.wangzan101.mika.core.mcp.FakeRemoteTasks
import kotlinx.coroutines.delay
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.boolean
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import okhttp3.Dispatcher
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit

/**
 * P1-7 的回归用例:对外 API 是"一连接一线程 + 16 条连接",过去 16 个 wait 能把它们全占满 50 秒,
 * 状态、回答、取消就再也回不来(第 17 条连接只会收到 503,或者排在 50 秒的等待后面)。
 * 这里同时打满 16 个 wait:配额被占满时,另一条连接上的状态请求照样立刻返回。
 */
class RemoteWaitStarvationTest {
    private val tasks = FakeRemoteTasks()
    private val waits = WaitGate()
    private val endpoints = RemoteEndpoints(tasks, "test", waits = waits)
    private val host = RemoteHost(tasks, { TOKEN }, 0, false, "test", endpoints = endpoints)
    private val client = OkHttpClient.Builder()
        .dispatcher(Dispatcher().apply { maxRequests = 32; maxRequestsPerHost = 32 })
        .build()

    @Before fun start() = host.start()

    @After fun stop() {
        host.stop()
        client.connectionPool.evictAll()
        client.dispatcher.executorService.shutdown()
    }

    private fun builder(path: String) = Request.Builder()
        .url("http://127.0.0.1:${host.boundPort}$path")
        .header("Authorization", "Bearer $TOKEN")

    private fun json(text: String) = Json.parseToJsonElement(text).jsonObject

    @Test fun sixteenLongWaitsLeaveTheRestOfTheApiAnswering() = runBlocking {
        val id = client.newCall(builder("/api/v1/tasks")
            .post("""{"goal":"long wait"}""".toRequestBody("application/json".toMediaType()))
            .build()).execute().use { assertEquals(201, it.code); json(it.body!!.string())["task_id"]!!.jsonPrimitive.content }
        tasks.set(id, TaskState.Running(1, "working"))

        val pool = Executors.newFixedThreadPool(16)
        try {
            val calls = (1..16).map {
                pool.submit {
                    client.newCall(builder("/api/v1/tasks/$id/wait")
                        .post("""{"timeout_s":3}""".toRequestBody("application/json".toMediaType()))
                        .build()).execute().use { response ->
                        assertEquals(200, response.code)
                        val body = json(response.body!!.string())
                        assertEquals("running", body["status"]!!.jsonPrimitive.content)
                        assertFalse(body["changed"]!!.jsonPrimitive.boolean)
                    }
                }
            }
            // 等到配额真的被占满:此刻 4 条连接正在等,其余已经拿当前状态回去了。
            val deadline = System.nanoTime() + 10_000_000_000L
            while (waits.available != 0 && System.nanoTime() < deadline) delay(10)
            assertEquals("the waits must actually be holding the quota", 0, waits.available)

            // 配额占满时,第 17 条连接仍然能立刻拿到状态(旧实现:要么 503,要么排到 wait 后面)。
            client.newCall(builder("/api/v1/tasks/$id").build()).execute().use { response ->
                assertEquals(200, response.code)
                assertEquals("running", json(response.body!!.string())["status"]!!.jsonPrimitive.content)
            }
            calls.forEach { it.get(30, TimeUnit.SECONDS) }
            assertEquals("every permit must come back", WaitGate.DEFAULT_PERMITS, waits.available)
        } finally {
            pool.shutdownNow()
        }
    }

    private companion object { const val TOKEN = "wait-starvation-token" }
}
