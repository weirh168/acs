package com.wangzan101.mika.task

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], application = android.app.Application::class)
class PluginUiFilesTest {
    @Test
    fun parsesPromptAndHostActionsAndDropsInvalidOnes() {
        val actions = PluginUiFiles.parse(
            "echo",
            """{"schema":"acs-ui/1","items":[
              {"id":"ping","slot":"composer.chips","title":"Host Ping","action":"host:echo_service:ping","args":{"text":"hi"}},
              {"id":"ask","slot":"home.actions","title":"Ask","action":"prompt:hello"},
              {"id":"bad-slot","slot":"no.such.slot","title":"Bad","action":"prompt:x"},
              {"id":"bad-host","slot":"settings.sections","title":"Bad","action":"host:Bad Service:ping"}
            ]}""",
        )
        assertEquals(2, actions.size)
        val host = actions.first { it.id == "ping" }
        assertTrue(host.isHost)
        assertEquals("echo", host.pluginId)
        assertEquals("echo_service", host.service)
        assertEquals("ping", host.method)
        assertEquals("""{"text":"hi"}""", host.argsJson)
        assertEquals("hello", actions.first { it.id == "ask" }.prompt)
        assertFalse(actions.any { it.id == "bad-slot" || it.id == "bad-host" })
    }

    @Test
    fun rejectsUnsupportedSchemaAndMalformedJson() {
        assertTrue(PluginUiFiles.parse("echo", """{"schema":"v2","id":"x","slot":"home.actions","action":"prompt:hi"}""").isEmpty())
        assertTrue(PluginUiFiles.parse("echo", "not json").isEmpty())
    }
}
