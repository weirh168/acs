package com.wangzan101.mika.ui

import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performScrollTo
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.wangzan101.mika.ChineseUi
import com.wangzan101.mika.task.RecoveryAudit
import com.wangzan101.mika.ui.theme.MikaTheme
import org.junit.After
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import java.io.File

/** 设置 › 恢复与修复里的运行审计卡片必须在有记录时展示。 */
@RunWith(AndroidJUnit4::class)
class RecoveryAuditScreenTest {
    @get:Rule(order = Int.MIN_VALUE) val chinese = ChineseUi()
    @get:Rule val compose = createComposeRule()

    private val context = InstrumentationRegistry.getInstrumentation().targetContext
    private val auditFile = File(context.filesDir, "recovery-audit.log")
    private var saved: String? = null

    @Test
    fun showsAuditCardAndEntries() {
        saved = if (auditFile.exists()) auditFile.readText() else null
        RecoveryAudit.append(context, "backup: {\"ok\":true}")
        compose.setContent {
            MikaTheme {
                RecoveryScreen(onBack = {}, onOpenSelfCheck = {})
            }
        }
        compose.onNodeWithText("运行审计").performScrollTo().assertIsDisplayed()
        compose.onNodeWithText("刷新").assertExists()
        compose.onNodeWithText("导出").assertExists()
        compose.onNodeWithText("筛选审计").assertExists()
        compose.onNodeWithText("backup: {\"ok\":true}", substring = true).assertExists()
    }

    @After
    fun restoreAudit() {
        if (auditFile.exists()) auditFile.delete()
        saved?.let { auditFile.writeText(it) }
    }
}
