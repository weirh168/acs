package com.wangzan101.mika.wechat

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Test

class WeChatGreenFinderTest {
    /** 100x200 的网格,默认全灰。 */
    private class Canvas(val w: Int = 100, val h: Int = 200) {
        private val green = HashSet<Int>()
        fun disc(cx: Int, cy: Int, r: Int): Canvas {
            for (y in cy - r..cy + r) {
                for (x in cx - r..cx + r) {
                    if ((x - cx) * (x - cx) + (y - cy) * (y - cy) <= r * r) green.add(y * w + x)
                }
            }
            return this
        }
        fun rect(l: Int, t: Int, r: Int, b: Int): Canvas {
            for (y in t..b) for (x in l..r) green.add(y * w + x)
            return this
        }
        fun find(options: WeChatGreenFinder.Options = WeChatGreenFinder.Options(minCount = 30)): GreenBlob? =
            WeChatGreenFinder.find(WeChatGrid(w, h), options) { x, y -> green.contains(y * w + x) }
    }

    @Test
    fun `下方绿色圆钮能被找到`() {
        val blob = Canvas().disc(70, 160, 12).find()
        assertNotNull(blob)
        assertEquals(70, blob!!.centerX)
        assertEquals(160, blob.centerY)
    }

    @Test
    fun `上方绿色不算接听`() {
        // 头像/背景在上方
        assertNull(Canvas().disc(50, 40, 12).find())
    }

    @Test
    fun `多个绿块时取最大的那块`() {
        val blob = Canvas().disc(20, 170, 5).disc(70, 165, 14).find()
        assertNotNull(blob)
        assertEquals(70, blob!!.centerX)
    }

    @Test
    fun `细长条不算圆钮`() {
        // 一整行绿色(背景/边框)
        assertNull(Canvas().rect(20, 170, 45, 173).find())
    }

    @Test
    fun `星星点点的绿色不算`() {
        var c = Canvas()
        for (i in 0 until 12) c = c.disc(10 + i * 7, 170 + (i % 3) * 6, 1)
        assertNull(c.find(WeChatGreenFinder.Options(minCount = 30)))
    }

    @Test
    fun `空屏返回空`() {
        assertNull(Canvas().find())
    }
}
