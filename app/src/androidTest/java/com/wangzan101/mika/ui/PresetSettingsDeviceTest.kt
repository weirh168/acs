package com.wangzan101.mika.ui

import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithText
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.wangzan101.mika.ChineseUi
import com.wangzan101.mika.settings.CreatorPrefs
import com.wangzan101.mika.task.PresetFiles
import com.wangzan101.mika.ui.theme.MikaTheme
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class PresetSettingsDeviceTest {
    @get:Rule(order = Int.MIN_VALUE) val chinese = ChineseUi()
    @get:Rule val compose = createComposeRule()

    private val context = InstrumentationRegistry.getInstrumentation().targetContext
    private val id = "preset-device-test"
    private val oldCreator = CreatorPrefs.creatorMode(context)
    private val oldPreset = CreatorPrefs.presetId(context)

    @After
    fun restore() {
        PresetFiles.delete(context, id)
        CreatorPrefs.setCreatorMode(context, oldCreator)
        CreatorPrefs.setPresetId(context, oldPreset)
    }

    @Test
    fun presetCrudPersistsAndSettingsPageRenders() {
        PresetFiles.delete(context, id)
        assertTrue(
            PresetFiles.save(
                context, id, "测试预设", "测试提示词",
                allowedTools = listOf("memory_search"),
                linkedPlugins = listOf("demo"),
                linkedWorkflows = listOf("wf-demo"),
            ),
        )
        assertEquals("测试预设", PresetFiles.find(context, id)?.name)
        assertTrue(PresetFiles.save(context, id, "测试预设二", "更新提示词", linkedWorkflows = listOf("wf-two")))
        assertEquals("测试预设二", PresetFiles.find(context, id)?.name)
        assertEquals(listOf("wf-two"), PresetFiles.find(context, id)?.linkedWorkflows)

        CreatorPrefs.setCreatorMode(context, true)
        CreatorPrefs.setPresetId(context, id)
        assertTrue(CreatorPrefs.creatorMode(context))
        assertEquals(id, CreatorPrefs.presetId(context))

        compose.setContent {
            MikaTheme {
                PresetSettingsContent(
                    presets = PresetFiles.list(context),
                    selectedPreset = id,
                    creatorMode = true,
                    onRefreshPresets = {},
                    onSelectPreset = {},
                    onSetPresetEnabled = { _, _ -> },
                    onCreatorMode = {},
                    onStartCreator = {},
                    onBack = {},
                )
            }
        }
        compose.onNodeWithText("预设与创造模式").assertIsDisplayed()
        compose.onNodeWithText("创建 Workflow").assertIsDisplayed()
        compose.onNodeWithText("新建预设").assertIsDisplayed()
        compose.onNodeWithText("测试预设二").assertIsDisplayed()
        assertTrue(PresetFiles.delete(context, id))
        assertEquals(null, PresetFiles.find(context, id))
    }
}
