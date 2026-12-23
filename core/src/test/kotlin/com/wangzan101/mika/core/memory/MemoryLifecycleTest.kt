package com.wangzan101.mika.core.memory

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class MemoryLifecycleTest {
    @Test
    fun alwaysSnapshotSurvivesIrrelevantQueryWhileLifecycleEntriesAreFiltered() {
        val items = listOf(
            mem("用户希望回答简短").copy(always = true),
            mem("过期事实").copy(validUntil = 1L),
            mem("被取代的旧事实").copy(supersededBy = "m-new"),
        ) + distractors(12)
        val block = MemoryContext.build(items, "今天天气怎么样", null, mode = MemoryContext.Mode.Relevant)
        val text = block.message.orEmpty()
        assertTrue(text.contains("用户希望回答简短"))
        assertFalse(text.contains("过期事实"))
        assertFalse(text.contains("被取代的旧事实"))
    }
}
