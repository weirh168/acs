package com.wangzan101.mika.net

import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test

class NetworkProbeTest {
    // summary() 现在走 probe_secs 资源:断言中文就得先把中文资源装上(否则 tr 拿不到文字)
    @get:Rule val texts = com.wangzan101.mika.i18n.ChineseTexts()


    @Test fun successShowsSeconds() {
        assertEquals("0.4 秒", ProbeResult.summary(ProbeResult(true, 400, "")))
    }

    @Test fun failureShowsTheReason() {
        assertEquals("超时", ProbeResult.summary(ProbeResult(false, 5_000, "超时")))
        assertEquals("HTTP 404", ProbeResult.summary(ProbeResult(false, 120, "HTTP 404")))
    }
}
