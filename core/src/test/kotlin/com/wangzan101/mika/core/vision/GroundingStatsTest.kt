package com.wangzan101.mika.core.vision

import org.junit.Assert.assertEquals
import org.junit.Test

/** 1.85 起统计要能重启后恢复:restore 之后计数照旧,hit/miss 继续累加。 */
class GroundingStatsTest {
    @Test fun restoreThenAccumulate() {
        GroundingStats.restore(GroundingStats.Counts(attempts = 7, hits = 6, misses = 1, bySight = 5))
        val c = GroundingStats.counts.value
        assertEquals(7L, c.attempts)
        assertEquals(6L, c.hits)
        assertEquals(1L, c.misses)
        assertEquals(5L, c.bySight)
        GroundingStats.attempt()
        GroundingStats.hit(sight = true)
        val after = GroundingStats.counts.value
        assertEquals(8L, after.attempts)
        assertEquals(7L, after.hits)
        assertEquals(6L, after.bySight)
        GroundingStats.restore(GroundingStats.Counts(0, 0, 0, 0))
    }
}
