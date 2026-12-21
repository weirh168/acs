package com.wangzan101.mika.core.remote

import com.wangzan101.mika.core.device.CredentialKind
import com.wangzan101.mika.core.device.DeviceAccess
import com.wangzan101.mika.core.device.DeviceAccessPort
import com.wangzan101.mika.core.device.DeviceAccessStore
import com.wangzan101.mika.core.device.DeviceCredential
import com.wangzan101.mika.core.device.DeviceState
import com.wangzan101.mika.core.mcp.FakeRemoteTasks
import kotlinx.coroutines.delay
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.net.InetAddress

/** 读主屏状态可能卡在平台适配里:超时按 device_unavailable 回,连接线程不留在那里。 */
class RemoteDeviceStateTimeoutTest {
    @Test fun aStuckStateReadTimesOutInsteadOfHoldingTheRequest() = runBlocking {
        val store = object : DeviceAccessStore {
            override val enabled = false
            override val credentialConfigured = false
            override val attemptBlocked = false
            override fun credential(): DeviceCredential? = null
            override fun beginAttempt(credential: DeviceCredential) = false
            override fun completeAttempt(credential: DeviceCredential) = Unit
        }
        val stuck = object : DeviceAccessPort {
            override suspend fun state(): DeviceState { delay(60_000); error("unreachable") }
            override suspend fun wake() = false
            override suspend fun dismiss() = false
            override suspend fun credentialReady(kind: CredentialKind) = false
            override suspend fun enter(credential: DeviceCredential) = false
        }
        val api = RemoteTaskApi(RemoteTaskService(FakeRemoteTasks()), "test",
            DeviceAccess(stuck, store), deviceTimeoutMs = 150)
        val started = System.nanoTime()
        val response = api.handle(HttpRequest("GET", "/api/v1/device", emptyMap(), byteArrayOf(),
            InetAddress.getLoopbackAddress()))
        val elapsedMs = (System.nanoTime() - started) / 1_000_000L
        assertEquals(503, response.status)
        val body = Json.parseToJsonElement(response.body.toString(Charsets.UTF_8)).jsonObject
        assertEquals("device_unavailable", body["error"]!!.jsonObject["code"]!!.jsonPrimitive.content)
        assertTrue("device state read must be bounded (${elapsedMs}ms)", elapsedMs < 2_000)
    }
}
