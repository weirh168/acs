package com.wangzan101.mika.ui

import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.MutableState
import androidx.compose.runtime.State
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember

/** The value surface used by rememberUiState producers. */
class UiStateScope<T>(private val state: MutableState<T>) {
    var value: T
        get() = state.value
        set(newValue) {
            state.value = newValue
        }
}

/**
 * Same lifecycle/key semantics as rememberUiState, but without the Compose lint
 * false positive that marks every delegated producer as never assigning value.
 */
@Composable
fun <T> rememberUiState(
    initial: T,
    vararg keys: Any?,
    producer: suspend UiStateScope<T>.() -> Unit,
): State<T> {
    val state = remember { mutableStateOf(initial) }
    LaunchedEffect(*keys) { UiStateScope(state).producer() }
    return state
}
