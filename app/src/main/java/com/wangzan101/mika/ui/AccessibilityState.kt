package com.wangzan101.mika.ui

import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import com.wangzan101.mika.cap.phone.a11y.ScreenAccessibility

/** Observe accessibility availability without reading StateFlow.value during composition. */
@Composable
internal fun accessibilityReady(): Boolean =
    ScreenAccessibility.instance.collectAsState().value != null
