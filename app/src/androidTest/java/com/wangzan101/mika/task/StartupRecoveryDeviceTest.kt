package com.wangzan101.mika.task

import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.wangzan101.mika.cap.sandbox.SandboxDirs
import com.wangzan101.mika.cap.sandbox.SandboxState
import com.wangzan101.mika.core.cap.sandbox.SandboxStatus
import org.junit.After
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import java.io.File

@RunWith(AndroidJUnit4::class)
class StartupRecoveryDeviceTest {
    private val context = InstrumentationRegistry.getInstrumentation().targetContext
    private val workspace = "c-startup-recovery-ci"
    private val dir get() = File(SandboxDirs(context).work, workspace)

    @Before fun setUp() {
        assumeTrue("sandbox not installed", SandboxState.get(context).status.value is SandboxStatus.Ready)
        dir.deleteRecursively()
    }

    @After fun tearDown() {
        dir.deleteRecursively()
    }

    @Test fun startupRecoveryResumesWaitingWorkflow() {
        File(dir, ".acs/workflows/pending").mkdirs()
        File(dir, "wf.json").writeText(
            """{"id":"pending","steps":[{"id":"one","type":"confirm","message":"ci-restart"}]}""",
        )
        File(dir, ".acs/workflows/pending/state.json").writeText(
            """{"id":"pending","status":"waiting_confirmation","steps":[],"startedAt":0,"file":"/workspace/wf.json"}""",
        )
        StartupRecovery.start(context)
        val audit = File(context.filesDir, "recovery-audit.log")
        val deadline = System.currentTimeMillis() + 90_000
        var text = ""
        while (System.currentTimeMillis() < deadline) {
            text = runCatching { audit.readText() }.getOrDefault("")
            if ("workflow $workspace:" in text && "waiting_confirmation" in text) break
            Thread.sleep(500)
        }
        assertTrue("startup recovery did not resume $workspace:\n$text", "workflow $workspace:" in text)
        assertTrue("workflow did not remain waiting for confirmation:\n$text", "waiting_confirmation" in text)
    }
}
