package com.wangzan101.mika.voice

import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import org.junit.Assert.assertFalse
import org.junit.Test
import org.junit.runner.RunWith
import java.io.FileInputStream

@RunWith(AndroidJUnit4::class)
class PcmRecorderPermissionTest {
    private val instrumentation = InstrumentationRegistry.getInstrumentation()
    private val packageName = instrumentation.targetContext.packageName

    private fun shell(command: String) {
        val fd = instrumentation.uiAutomation.executeShellCommand(command)
        runCatching { FileInputStream(fd.fileDescriptor).use { it.readBytes() } }
        fd.close()
    }

    @Test
    fun startFailsClosedWithoutRecordAudioPermission() {
        shell("pm revoke $packageName android.permission.RECORD_AUDIO")
        try {
            assertFalse(PcmRecorder().start())
        } finally {
            shell("pm grant $packageName android.permission.RECORD_AUDIO")
        }
    }
}
