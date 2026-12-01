package com.wangzan101.mika.wechat

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class WeChatAnswerPlanTest {
    private val honor = ScreenSize(1080, 2400)

    @Test
    fun `候选顺序是 截屏识别 学到的 默认`() {
        // 三点相距都超过去重阈值,顺序应完整保留
        val vision = TapPoint(700, 2150)
        val learned = 0.70f to 0.80f
        val plan = WeChatAnswerPlan.candidates(honor, learned, vision)
        assertEquals(listOf(TapSource.VISION, TapSource.LEARNED, TapSource.DEFAULT), plan.map { it.source })
        assertEquals(TapPoint(700, 2150), plan[0].point)
        assertEquals(TapPoint(756, 1920), plan[1].point)
        assertEquals(TapPoint(853, 1992), plan[2].point)
    }

    @Test
    fun `截屏点与默认点几乎重合时只保留截屏点`() {
        val plan = WeChatAnswerPlan.candidates(honor, null, TapPoint(853, 1992))
        assertEquals(1, plan.size)
        assertEquals(TapSource.VISION, plan.single().source)
    }

    @Test
    fun `没有截屏结果时用学到的点`() {
        val plan = WeChatAnswerPlan.candidates(honor, 0.70f to 0.80f, null)
        assertEquals(TapSource.LEARNED, plan.first().source)
    }

    @Test
    fun `什么都没学过时回落到默认点`() {
        val plan = WeChatAnswerPlan.candidates(honor, null, null)
        assertEquals(1, plan.size)
        assertEquals(TapSource.DEFAULT, plan.single().source)
    }

    @Test
    fun `学到的点和默认点重合时只点一次`() {
        val plan = WeChatAnswerPlan.candidates(honor, WeChatAnswerPlan.DEFAULT_X to WeChatAnswerPlan.DEFAULT_Y, null)
        assertEquals(1, plan.size)
        assertEquals(TapSource.LEARNED, plan.single().source)
    }

    @Test
    fun `上半屏的点直接丢弃`() {
        val plan = WeChatAnswerPlan.candidates(honor, 0.5f to 0.2f, TapPoint(540, 300))
        assertTrue(plan.none { it.point.y < honor.height * 0.55f })
    }

    @Test
    fun `横屏分辨率同样按比例换算`() {
        val landscape = ScreenSize(2400, 1080)
        val plan = WeChatAnswerPlan.candidates(landscape, null, null)
        assertEquals(TapPoint((2400 * 0.79f).toInt(), (1080 * 0.83f).toInt()), plan.single().point)
    }

    @Test
    fun `相对坐标往返一致`() {
        val p = TapPoint(860, 2000)
        val rel = WeChatAnswerPlan.relativeOf(honor, p)
        assertEquals(0.7963f, rel!!.first, 0.001f)
        assertEquals(0.8333f, rel.second, 0.001f)
        assertEquals(p, WeChatAnswerPlan.relativePoint(honor, rel.first, rel.second).let { TapPoint(it.x, it.y) })
    }

    @Test
    fun `越界的点不写进偏好`() {
        assertNull(WeChatAnswerPlan.relativeOf(honor, TapPoint(-5, 2000)))
        assertNull(WeChatAnswerPlan.relativeOf(honor, TapPoint(540, 100)))
        assertNull(WeChatAnswerPlan.relativeOf(ScreenSize(0, 0), TapPoint(1, 1)))
    }
}
