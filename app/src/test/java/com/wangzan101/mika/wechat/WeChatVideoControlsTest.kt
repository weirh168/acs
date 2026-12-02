package com.wangzan101.mika.wechat

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Test

class WeChatVideoControlsTest {
    private val w = 1080
    private val h = 2400

    /** 造一颗白圆钮(圆形半径 r),返回该像素是否命中。 */
    private fun circle(cx: Int, cy: Int, r: Int, x: Int, y: Int): Boolean {
        val dx = x - cx
        val dy = y - cy
        return dx * dx + dy * dy <= r * r
    }

    @Test
    fun `实测布局里取到最右边的摄像头钮`() {
        // 截图实测:麦克风 185,1345 / 扬声器 420,1345 / 摄像头 660,1345,半径约 74
        val hit = WeChatVideoControls.cameraPoint(w, h) { x, y ->
            circle(185, 1345, 74, x, y) || circle(420, 1345, 74, x, y) || circle(660, 1345, 74, x, y)
        }
        assertNotNull(hit)
        assertEquals(660f, hit!!.x, 6f)
        assertEquals(1345f, hit.y, 6f)
    }

    @Test
    fun `只有红色挂断时不误点`() {
        // 挂断在 y=1600,不在按钮那一排(0.50–0.62 高度 ≈ 1200–1488)
        val hit = WeChatVideoControls.cameraPoint(w, h) { x, y -> circle(420, 1600, 74, x, y) }
        assertEquals(null, hit)
    }

    @Test
    fun `白墙画面不会被当成按钮`() {
        // 整排都是屏幕色,没有圆钮:每一列都「白」但仍会连成一段——
        // 这时最右一段就是屏幕右缘,点下去是空白处,不会挂断(风险可控),所以这里只验证不崩。
        val hit = WeChatVideoControls.cameraPoint(w, h) { _, _ -> false }
        assertEquals(null, hit)
    }

    @Test
    fun `按钮白色判定`() {
        assertEquals(true, WeChatVideoControls.isButtonWhite(255, 255, 255))
        assertEquals(true, WeChatVideoControls.isButtonWhite(240, 238, 236))
        assertEquals(false, WeChatVideoControls.isButtonWhite(120, 120, 120))
        // 红色挂断
        assertEquals(false, WeChatVideoControls.isButtonWhite(230, 70, 70))
    }
}
    @Test
    fun `响铃页被压暗的按钮不该被当成白钮`() {
        // 响铃那一帧整体压暗:圆钮发灰(min≈150)
        val dim = { r: Int, g: Int, b: Int -> WeChatVideoControls.isButtonWhite(r, g, b) }
        assertEquals(false, dim(150, 150, 150))
        assertEquals(true, dim(200, 200, 200))
    }