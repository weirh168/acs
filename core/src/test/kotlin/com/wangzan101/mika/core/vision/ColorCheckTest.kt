package com.wangzan101.mika.core.vision

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class ColorCheckTest {
    private fun solid(color: Int, w: Int = 20, h: Int = 20) = IntArray(w * h) { color }

    @Test fun parsesColorWords() {
        assertEquals("blue", ColorCheck.expected("地图上那片蓝色的水域"))
        assertEquals("orange", ColorCheck.expected("橙红色的圆标"))
        assertEquals("yellow", ColorCheck.expected("最粗的黄色道路"))
        assertEquals("red", ColorCheck.expected("红色的小圆点"))
        assertNull(ColorCheck.expected("城市主干道"))
    }

    @Test fun blueBoxAcceptedOnBluePixels() {
        val pixels = solid(0xFF4FA8E8.toInt())
        assertTrue(ColorCheck.matches(pixels, 20, 20, intArrayOf(0, 0, 999, 999), "blue"))
        assertFalse(ColorCheck.matches(pixels, 20, 20, intArrayOf(0, 0, 999, 999), "yellow"))
    }

    @Test fun yellowRejectedOnGreen() {
        val green = solid(0xFF7FCB6A.toInt())
        assertFalse(ColorCheck.matches(green, 20, 20, intArrayOf(0, 0, 999, 999), "yellow"))
        assertTrue(ColorCheck.matches(green, 20, 20, intArrayOf(0, 0, 999, 999), "green"))
    }

    @Test fun whiteAndGraySplit() {
        assertTrue(ColorCheck.matches(solid(0xFFF8F8F8.toInt()), 20, 20, intArrayOf(0, 0, 999, 999), "white"))
        assertFalse(ColorCheck.matches(solid(0xFFF8F8F8.toInt()), 20, 20, intArrayOf(0, 0, 999, 999), "gray"))
        assertTrue(ColorCheck.matches(solid(0xFF9E9E9E.toInt()), 20, 20, intArrayOf(0, 0, 999, 999), "gray"))
    }

    @Test fun emptyBoxRejected() {
        assertFalse(ColorCheck.matches(solid(0xFF4FA8E8.toInt()), 20, 20, intArrayOf(500, 500, 500, 500), "blue"))
    }
}
