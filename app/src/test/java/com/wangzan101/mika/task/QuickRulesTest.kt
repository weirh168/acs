package com.wangzan101.mika.task

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

/** 快路径规则的单测:每条说法对应哪个动作,以及哪些必须交回主循环。 */
class QuickRulesTest {
    private fun kind(text: String) = QuickRules.match(text)?.kind
    private fun arg(text: String) = QuickRules.match(text)?.arg

    @Test fun openApp() {
        assertEquals("open", kind("打开微信"))
        assertEquals("微信", arg("打开微信"))
        assertEquals("open", kind("帮我打开设置"))
    }

    @Test fun settingsPages() {
        assertEquals("settings", kind("打开蓝牙"))
        assertEquals("蓝牙", arg("打开蓝牙"))
        assertEquals("settings", kind("把蓝牙打开"))
        assertEquals("settings", kind("打开wlan"))
        assertEquals("settings", kind("去显示设置"))
        assertEquals("settings", kind("打开勿扰"))
        assertEquals("settings", kind("打开飞行模式"))
    }

    @Test fun alarm() {
        assertEquals("alarm", kind("7点30叫我起床"))
        assertEquals("7:30", arg("7点30叫我起床"))
        assertEquals("alarm", kind("设 8 点闹钟"))
    }

    @Test fun timer() {
        assertEquals("timer", kind("计时5分钟"))
        assertEquals("300", arg("计时5分钟"))
        assertEquals("timer", kind("倒计时 30 秒"))
    }

    @Test fun dialAndContact() {
        assertEquals("dial", kind("打给10086"))
        assertEquals("10086", arg("打给10086"))
        assertEquals("dial", kind("10086"))
        assertEquals("contact", kind("打电话给妈妈"))
        assertEquals("妈妈", arg("打电话给妈妈"))
    }

    @Test fun nav() {
        assertEquals("nav", kind("导航去天安门"))
        assertEquals("nav", kind("去天安门怎么走"))
        assertEquals("天安门", arg("导航去天安门"))
    }

    @Test fun mediaAndTorch() {
        assertEquals("media", kind("播放音乐"))
        assertEquals("play", arg("播放音乐"))
        assertEquals("play", arg("继续播放"))
        assertEquals("media", kind("下一首"))
        // 「继续」是失败后让任务接着做，不能走媒体快路径把音乐放起来
        assertNull(QuickRules.match("继续"))
        assertNull(QuickRules.match("暂停"))
        assertNull(QuickRules.match("播放"))
        assertEquals("torch", kind("打开手电筒"))
        assertEquals("on", arg("打开手电筒"))
        assertEquals("off", arg("关闭手电筒"))
    }

    @Test fun volumeAndCamera() {
        assertEquals("volume", kind("音量调到 50%"))
        assertEquals("50", arg("音量调到 50%"))
        assertEquals("volume", kind("音量调大"))
        assertEquals("camera", kind("拍照"))
    }

    @Test fun link() {
        assertEquals("link", kind("打开 https://example.com"))
    }

    @Test fun complexRequestsFallBack() {
        assertNull(QuickRules.match("打开微信看看谁给我发消息"))
        assertNull(QuickRules.match("帮我比较一下高德和百度地图的定位精度"))
        assertNull(QuickRules.match("打开设置把蓝牙打开再连上耳机"))
        assertNull(QuickRules.match("给我总结一下今天的短信"))
    }

    @Test fun emptyAndTooLongFallBack() {
        assertNull(QuickRules.match(""))
        assertNull(QuickRules.match("这是一个非常长的句子".repeat(10)))
    }
}
