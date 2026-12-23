package com.wangzan101.mika.task

import android.content.Context
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], application = android.app.Application::class)
class RecoveryAuditTest {
    private val context: Context = RuntimeEnvironment.getApplication()

    @Test
    fun rotatesCompactsExportsAndClears() {
        RecoveryAudit.clear(context)
        repeat(1005) { RecoveryAudit.append(context, "line-$it") }
        val all = RecoveryAudit.all(context)
        assertTrue(all.size in 800..1000)
        assertTrue(all.last().endsWith("line-1004"))

        val exported = RecoveryAudit.exportToFile(context)
        assertTrue(exported != null && exported.exists())
        assertTrue(exported!!.readText().contains("line-1004"))

        assertTrue(RecoveryAudit.clear(context))
        assertFalse(RecoveryAudit.all(context).isNotEmpty())
    }
}
