package com.wangzan101.mika.voice

import com.wangzan101.mika.R
import android.graphics.PixelFormat
import android.os.Handler
import android.os.Looper
import android.util.Log
import android.view.Gravity
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.wangzan101.mika.cap.phone.a11y.OverlayPlacement
import com.wangzan101.mika.cap.phone.a11y.OverlayWindow
import com.wangzan101.mika.cap.phone.a11y.ScreenAccessibility

/**
 * 悬浮字幕：把「原文 / 译文」贴在屏幕下方，叠在任何 App 上。
 *
 * ## 它服务哪个场景
 *
 * **看外语视频、听外语会议**。面对面用全屏对话板（[com.wangzan101.mika.ui.LiveTranslateBoardActivity]），
 * 但看视频时不能占屏，字幕只能压在画面上——所以这里走无障碍浮层。
 *
 * ## 为什么用无障碍浮层而不是「显示在其他应用上层」
 *
 * ACS 已经常驻无障碍服务（`ScreenAccessibility`），它的 `OverlayHost` 用
 * `TYPE_ACCESSIBILITY_OVERLAY` 开窗，**不用再申请悬浮窗权限**，也不受后台启动 Activity 的限制。
 * 这也是胶囊在用的同一套机制，行为已经被验证过。
 *
 * ## 窗口为什么不接触摸
 *
 * `touchable = false`：字幕只画不挡。用户在看视频时还得能点播放器、滑进度条，
 * 一块能点的横条会把点击吃掉。
 */
object InterpretOverlay {

    private const val TAG = "MIKA-INTERP"
    private val main = Handler(Looper.getMainLooper())
    private var window: OverlayWindow? = null

    /** 这里不在 Activity 里，拿不到 ctx；由 startOverlayMode 传进来一份应用上下文。 */
    @Volatile
    private var appCtx: android.content.Context? = null

    fun init(context: android.content.Context) {
        appCtx = context.applicationContext
    }

    private fun str(id: Int, vararg args: Any): String =
        runCatching { appCtx?.getString(id, *args).orEmpty() }.getOrDefault("")

    fun isShown(): Boolean = window?.isOpen == true

    /** 开一条悬浮字幕；返回空串表示成功，否则是给用户看的原因。 */
    fun show(): String {
        val svc = ScreenAccessibility.instance.value ?: return str(R.string.lo_no_a11y)
        if (isShown()) return ""
        var error = ""
        main.post {
            runCatching {
                val host = svc.overlays()
                val area = host.area()
                // 抬到底部手势条上方一点，避开常见播放器的控制栏
                val y = area.insetBottom + (150 * svc.resources.displayMetrics.density).toInt()
                window = host.open(
                    OverlayPlacement(Gravity.BOTTOM or Gravity.CENTER_HORIZONTAL, 0, y),
                    touchable = false,
                ) { SubtitleBar() }
                if (window == null) error = str(R.string.lo_denied)
                else Log.i(TAG, str(R.string.lo_shown))
            }.onFailure {
                Log.w(TAG, str(R.string.lo_failed, it.message.orEmpty()))
                error = str(R.string.lo_failed, it.message.orEmpty())
            }
        }
        return error
    }

    fun hide() {
        main.post {
            runCatching { window?.close() }
            window = null
            Log.i(TAG, str(R.string.lo_hidden))
        }
    }
}

/** 字幕本体：上面一行原文（小、灰），下面一行译文（大、白）。 */
@Composable
private fun SubtitleBar() {
    val st by InterpretRuntime.state.collectAsState()
    val src = st.partialSource.ifBlank { st.segments.lastOrNull()?.source.orEmpty() }
    val dst = st.partialTarget.ifBlank { st.segments.lastOrNull()?.target.orEmpty() }
    if (src.isBlank() && dst.isBlank()) return

    Column(
        Modifier
            .widthIn(max = 360.dp)
            .clip(RoundedCornerShape(14.dp))
            .background(Color(0xF2101012))
            .padding(horizontal = 14.dp, vertical = 10.dp),
    ) {
        if (src.isNotBlank()) {
            Text(
                src,
                color = Color(0xFF9C9CA3),
                fontSize = 12.sp,
                maxLines = 2,
                modifier = Modifier.fillMaxWidth(),
            )
        }
        if (dst.isNotBlank()) {
            Text(
                dst,
                color = Color.White,
                fontSize = 18.sp,
                fontWeight = FontWeight.SemiBold,
                maxLines = 3,
                textAlign = TextAlign.Start,
                modifier = Modifier.fillMaxWidth(),
            )
        }
    }
}
