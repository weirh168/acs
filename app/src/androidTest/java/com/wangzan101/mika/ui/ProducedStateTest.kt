package com.wangzan101.mika.ui

import androidx.compose.material3.Text
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.test.assertTextEquals
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.test.ext.junit.runners.AndroidJUnit4
import kotlinx.coroutines.awaitCancellation
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class ProducedStateTest {
    @get:Rule val compose = createComposeRule()

    @Test
    fun keepsStateAndRestartsProducerWhenKeyChanges() {
        var key by mutableStateOf(1)
        var starts = 0
        var cancelled = 0
        compose.setContent {
            val state by rememberUiState(0, key) {
                starts++
                value = key
                try {
                    awaitCancellation()
                } finally {
                    cancelled++
                }
            }
            Text("$state|$starts|$cancelled", Modifier.testTag("produced-state"))
        }
        compose.waitForIdle()
        compose.onNodeWithTag("produced-state").assertTextEquals("1|1|0")

        compose.runOnIdle { key = 2 }
        compose.waitForIdle()
        compose.onNodeWithTag("produced-state").assertTextEquals("2|2|1")
    }
}
