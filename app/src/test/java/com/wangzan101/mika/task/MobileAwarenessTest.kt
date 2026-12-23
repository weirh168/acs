package com.wangzan101.mika.task

import org.junit.Assert.assertEquals
import org.junit.Test

class MobileAwarenessTest {
    @Test
    fun stepLimitTracksBatteryChargingAndNetwork() {
        assertEquals(4, MobileAwareness.maxStepsFor(5, charging = false, online = false))
        assertEquals(6, MobileAwareness.maxStepsFor(5, charging = false, online = true))
        assertEquals(6, MobileAwareness.maxStepsFor(15, charging = false, online = false))
        assertEquals(10, MobileAwareness.maxStepsFor(15, charging = false, online = true))
        assertEquals(12, MobileAwareness.maxStepsFor(30, charging = false, online = false))
        assertEquals(20, MobileAwareness.maxStepsFor(30, charging = false, online = true))
        assertEquals(8, MobileAwareness.maxStepsFor(80, charging = false, online = false))
        assertEquals(Int.MAX_VALUE, MobileAwareness.maxStepsFor(80, charging = false, online = true))
        // Charging lifts battery-based limits, but offline still bounds the run.
        assertEquals(Int.MAX_VALUE, MobileAwareness.maxStepsFor(5, charging = true, online = true))
        assertEquals(8, MobileAwareness.maxStepsFor(5, charging = true, online = false))
    }
}
