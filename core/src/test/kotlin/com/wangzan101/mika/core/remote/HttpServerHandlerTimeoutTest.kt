package com.wangzan101.mika.core.remote

import kotlinx.coroutines.delay
import org.junit.Assert.assertTrue
import org.junit.Test
import java.net.InetAddress
import java.net.InetSocketAddress
import java.net.Socket

/**
 * 处理函数本身有上限:线程模型是"一连接一线程",handler 不结束线程就回不来。
 * 这里确认超时后回 503 并断开,而不是把连接线程永久留在那里。
 */
class HttpServerHandlerTimeoutTest {
    private val loopback = InetAddress.getByName("127.0.0.1")

    @Test fun aHandlerThatNeverFinishesReleasesTheConnectionWith503() {
        val server = MiniHttpServer(InetSocketAddress(loopback, 0),
            handler = { delay(60_000); HttpResponse.empty(200) },
            handlerTimeoutMs = 200)
        server.start()
        try {
            Socket().use { socket ->
                socket.connect(InetSocketAddress(loopback, server.port), 2_000)
                socket.soTimeout = 5_000
                socket.getOutputStream().write(
                    "GET /slow HTTP/1.1\r\nHost: localhost\r\nConnection: close\r\n\r\n".toByteArray(Charsets.ISO_8859_1))
                val reply = socket.getInputStream().bufferedReader().readText()
                assertTrue(reply, reply.startsWith("HTTP/1.1 503 "))
            }
        } finally {
            server.stop()
        }
    }
}
