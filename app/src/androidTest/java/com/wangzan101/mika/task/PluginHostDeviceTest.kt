package com.wangzan101.mika.task

import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.wangzan101.mika.cap.sandbox.SandboxDirs
import com.wangzan101.mika.cap.sandbox.SandboxState
import com.wangzan101.mika.core.cap.sandbox.SandboxStatus
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeTrue
import org.junit.Test
import org.junit.runner.RunWith
import java.io.File

@RunWith(AndroidJUnit4::class)
class PluginHostDeviceTest {
    private val context = InstrumentationRegistry.getInstrumentation().targetContext
    private val id = "echo-host-test"
    private val packageDir get() = File(SandboxDirs(context).rootfs, "opt/mika/plugins/$id")

    @After fun tearDown() {
        PluginPermissions.setGranted(context, id, PluginPermissions.PLUGIN_USE, false)
        packageDir.deleteRecursively()
    }

    @Test fun hostActionRunsAndPermissionRevokeHidesAndBlocksUi() = runBlocking {
        assumeTrue("sandbox not installed", SandboxState.get(context).status.value is SandboxStatus.Ready)
        packageDir.deleteRecursively()
        packageDir.mkdirs()
        File(packageDir, "plugin.json").writeText(
            """{"id":"$id","name":"Echo Host","version":"0.1.0","runtime":"python3",
               "entry":"main.py","permissions":[],"timeout_ms":5000}""",
        )
        File(packageDir, "main.py").writeText(
            """
            import os
            print("host:%s:%s:%s" % (
                os.environ.get("ACS_HOST_SERVICE", ""),
                os.environ.get("ACS_HOST_METHOD", ""),
                os.environ.get("ACS_HOST_ARGS", ""),
            ))
            """.trimIndent(),
        )
        File(packageDir, "ui.json").writeText(
            """{"schema":"acs-ui/1","items":[
                {"id":"ping","slot":"composer.chips","title":"Host Ping",
                 "action":"host:echo_service:ping","args":{"text":"uiclick"}}
            ]}""",
        )
        PluginPermissions.setGranted(context, id, PluginPermissions.PLUGIN_USE, true)

        val action = PluginUiFiles.list(context).single { it.id == "ping" }
        assertTrue(action.isHost)
        val output = PluginHostActions.run(context, action)
        assertTrue("host call failed: $output", output.contains("host:echo_service:ping"))
        assertTrue("host args lost: $output", output.contains("uiclick"))

        PluginPermissions.setGranted(context, id, PluginPermissions.PLUGIN_USE, false)
        assertFalse(PluginUiFiles.list(context).any { it.id == "ping" })
        val denied = PluginHostActions.run(context, action)
        assertTrue("revoked host action was not blocked: $denied", denied.contains("插件权限未授权"))
    }
}
