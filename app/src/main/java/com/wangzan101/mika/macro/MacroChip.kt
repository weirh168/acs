package com.wangzan101.mika.macro

import android.os.Handler
import android.os.Looper
import android.view.Gravity
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Text
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.unit.dp
import com.wangzan101.mika.R
import com.wangzan101.mika.cap.phone.a11y.OverlayPlacement
import com.wangzan101.mika.cap.phone.a11y.OverlayWindow
import com.wangzan101.mika.cap.phone.a11y.ScreenAccessibility
import com.wangzan101.mika.ui.theme.MikaTheme
import com.wangzan101.mika.ui.theme.MikaType

/**
 * 录制时贴在屏幕上方的一条:一眼看到「正在录制」和已经记了几步,并**随时能停**。
 *
 * 用户必须离开 ACS 去操作目标 App,所以提示不能只放在设置页里。这里用的是无障碍浮层
 * (和教学浮条、悬浮胶囊同一类窗口),不申请通知权限,也不申请「显示在其他应用上层」。
 */
class MacroChip(private val onStop: () -> Unit, private val onDiscard: () -> Unit) {

    private val main = Handler(Looper.getMainLooper())
    private var window: OverlayWindow? = null

    fun visible(): Boolean = window?.isOpen == true

    /** 必须在主线程调用;加不上就返回 false(没有无障碍时)。 */
    fun show(): Boolean {
        if (Looper.myLooper() != Looper.getMainLooper()) return false
        if (window?.isOpen == true) return true
        val service = ScreenAccessibility.instance.value ?: return false
        val top = service.overlays().area().insetTop + (8 * service.resources.displayMetrics.density).toInt()
        val opened = runCatching {
            service.overlays().open(OverlayPlacement(Gravity.TOP or Gravity.CENTER_HORIZONTAL, y = top)) {
                MacroChipBar(onStop, onDiscard)
            }
        }.getOrNull() ?: return false
        window = opened
        return opened.isOpen
    }

    fun hide() {
        if (Looper.myLooper() == Looper.getMainLooper()) hideOnMain() else main.post { hideOnMain() }
    }

    private fun hideOnMain() {
        runCatching { window?.close() }
        window = null
    }
}

@androidx.compose.runtime.Composable
private fun MacroChipBar(onStop: () -> Unit, onDiscard: () -> Unit) {
    val st by MacroRecorder.state.collectAsState()
    val steps = st?.steps ?: 0
    MikaTheme {
        val c = MikaTheme.colors
        Row(
            Modifier.testTag("macro-chip").clip(RoundedCornerShape(20.dp)).background(c.ink).padding(horizontal = 12.dp, vertical = 8.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            Text(stringResource(R.string.sweep_ui_macro_recording_steps, steps), style = MikaType.Body, color = c.bg)
            Text(
                stringResource(R.string.sweep_ui_macro_save),
                Modifier.clickable(role = Role.Button, onClick = onStop).padding(vertical = 4.dp),
                style = MikaType.Body,
                color = c.bg,
            )
            Text(
                stringResource(R.string.sweep_ui_macro_discard),
                Modifier.clickable(role = Role.Button, onClick = onDiscard).padding(vertical = 4.dp),
                style = MikaType.Body,
                color = c.bg,
            )
        }
    }
}
