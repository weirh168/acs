package com.wangzan101.mika.compat

import android.app.Application
import android.os.Build
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config

/** 能力探测:只验证纯读逻辑与摘要格式在多个 SDK 上不抛、取值合理。 */
@RunWith(RobolectricTestRunner::class)
@Config(application = Application::class, sdk = [29, 33, 34, 35, 36])
class CapabilityProbeTest {
    private val context: Application get() = RuntimeEnvironment.getApplication()

    @Test
    fun probeReportsSaneValuesOnEverySdk() {
        val caps = CapabilityProbe.probe(context)
        assertEquals(Build.VERSION.SDK_INT, caps.sdk)
        assertTrue("page size should be positive", caps.pageSizeBytes > 0L)
        assertTrue(caps.summary().startsWith("cap: sdk=" + Build.VERSION.SDK_INT + " page="))
        assertTrue(caps.summary().contains(" exactAlarm="))
        assertTrue(caps.summary().contains(" overlay="))
        assertTrue(caps.summary().contains(" a11y="))
    }

    @Test
    fun summaryShows16KbMarkerOnlyFor16KbPageSize() {
        val fourK = DeviceCapabilities(34, 4096, false, true, true, true, true, true)
        val sixteenK = DeviceCapabilities(35, 16384, true, true, true, true, true, true)
        assertFalse(fourK.summary().contains("(16K)"))
        assertTrue(sixteenK.summary().contains("page=16384(16K)"))
    }
}
