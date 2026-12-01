package com.wangzan101.mika.core.vision

import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class GroundingCacheTest {
    @Test fun normalizesTargets() {
        assertEquals("蓝色的水域", GroundingCache.normalize("『蓝色的水域』。"))
        assertEquals(GroundingCache.normalize("蓝色的水域"), GroundingCache.normalize("  蓝色 的水域 "))
    }

    @Test fun hitAfterPutOnlyForSameScreenAndTarget() {
        GroundingCache.clear()
        val box = intArrayOf(10, 20, 30, 40)
        GroundingCache.put(0xABCDL, "蓝色的水域", box)
        assertArrayEquals(box, GroundingCache.get(0xABCDL, "蓝色的水域"))
        assertArrayEquals(box, GroundingCache.get(0xABCDL, "「蓝色的水域」"))
        assertNull(GroundingCache.get(0x1234L, "蓝色的水域"))
        assertNull(GroundingCache.get(0xABCDL, "绿色的公园"))
    }

    @Test fun evictsWhenFull() {
        GroundingCache.clear()
        repeat(120) { i -> GroundingCache.put(i.toLong(), "t" + i, intArrayOf(i, i, i + 1, i + 1)) }
        assertNull("最老的应被淘汰", GroundingCache.get(0L, "t0"))
        assertArrayEquals(intArrayOf(119, 119, 120, 120), GroundingCache.get(119L, "t119"))
    }
}
