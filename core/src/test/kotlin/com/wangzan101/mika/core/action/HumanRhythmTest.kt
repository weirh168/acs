package com.wangzan101.mika.core.action

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class HumanRhythmTest {
    @Test fun pauseWithinBounds() {
        repeat(200) {
            val ms = HumanRhythm.pauseMs(2_000L)
            assertTrue(ms in 400L..180_000L)
        }
    }

    @Test fun chunksRebuildText() {
        val text = "你好，这是 ACS 的人类节奏测试 123"
        val chunks = HumanRhythm.typingChunks(text)
        assertEquals(text, chunks.joinToString(""))
        assertTrue(chunks.all { it.length in 1..3 })
    }

    @Test fun typingDelayWithinBounds() {
        repeat(200) {
            val d = HumanRhythm.typingDelayMs()
            assertTrue(d in 80L..900L)
        }
    }
}
