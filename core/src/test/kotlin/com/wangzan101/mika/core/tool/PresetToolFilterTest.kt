package com.wangzan101.mika.core.tool

import com.wangzan101.mika.core.assembly.toolDispatcher
import com.wangzan101.mika.core.run.RunId
import com.wangzan101.mika.core.run.RunSpec
import org.junit.Assert.assertEquals
import org.junit.Test

/** 预设的 allowedTools 只能收窄模型实际能看到的工具。 */
class PresetToolFilterTest {
    @Test fun allowedToolsNarrowsVisibleTools() {
        val dispatcher = toolDispatcher(
            FakeScreen(),
            runSpec = RunSpec(
                RunId("preset-filter"),
                "goal",
                "thread",
                allowedTools = setOf("read_file"),
            ),
        )
        assertEquals(setOf("read_file"), dispatcher.enabledToolNames)
    }
}
