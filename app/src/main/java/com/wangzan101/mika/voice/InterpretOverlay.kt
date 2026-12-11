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
import com.wangzan101.mika.cap.phone.a11y.OverlayDrag
import com.wangzan101.mika.cap.phone.a11y.OverlayHold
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

    /** 字幕是不是挂着（设置页据此显示「锁定穿透」那一行）。 */
    private val _shown = kotlinx.coroutines.flow.MutableStateFlow(false)
    val shown: kotlinx.coroutines.flow.StateFlow<Boolean> = _shown

    /** 锁定后窗口不接触摸：按在字幕上等于按在下面的 App 上。 */
    private val _locked = kotlinx.coroutines.flow.MutableStateFlow(false)
    val locked: kotlinx.coroutines.flow.StateFlow<Boolean> = _locked

    /** 字幕窗口此刻的位置（屏幕像素，左上角）。拖到哪儿下次开还在哪儿。 */
    private var posX = 0
    private var posY = 0

    private fun prefs() = appCtx?.getSharedPreferences("live_translate_overlay", android.content.Context.MODE_PRIVATE)

    private fun savedX(): Int? = prefs()?.getInt("x", -1)?.takeIf { it >= 0 }
    private fun savedY(): Int? = prefs()?.getInt("y", -1)?.takeIf { it >= 0 }
    private fun hasSavedPos(): Boolean = savedX() != null && savedY() != null

    private fun isLocked(): Boolean = prefs()?.getBoolean("locked", false) ?: false

    private fun setLocked(v: Boolean) {
        prefs()?.edit()?.putBoolean("locked", v)?.apply()
        _locked.value = v
    }

    /**
     * 锁定 / 解锁拖拽。
     *
     * 锁定时窗口置 NOT_TOUCHABLE，按在字幕上会落到下面的 App——看视频时最需要这个，
     * 否则字幕挡住的按钮点不到。锁上之后只能从设置页再解开（窗口已经不接触摸了）。
     */
    fun toggleLock(): Boolean {
        val next = !isLocked()
        setLocked(next)
        val svc = ScreenAccessibility.instance.value
        if (svc != null) {
            main.post { runCatching { reopen(svc) } }
        }
        return next
    }

    private fun save(x: Int, y: Int) {
        prefs()?.edit()?.putInt("x", x)?.putInt("y", y)?.apply()
    }

    fun init(context: android.content.Context) {
        appCtx = context.applicationContext
    }

    private fun str(id: Int, vararg args: Any): String =
        runCatching { appCtx?.getString(id, *args).orEmpty() }.getOrDefault("")

    fun isShown(): Boolean = window?.isOpen == true

    /** 空态那行提示（拖动提示）。 */
    fun hintText(): String {
        val id = if (_locked.value) com.wangzan101.mika.R.string.lo_locked_hint
        else com.wangzan101.mika.R.string.lo_drag_hint
        return appCtx?.getString(id) ?: if (_locked.value) "Locked" else "Drag to move"
    }

    /** 开一条悬浮字幕；返回空串表示成功，否则是给用户看的原因。 */
    fun show(): String {
        val svc = ScreenAccessibility.instance.value ?: return str(R.string.lo_no_a11y)
        if (isShown()) return ""
        var error = ""
        main.post {
            runCatching {
                val host = svc.overlays()
                val area = host.area()
                val dm = svc.resources.displayMetrics
                val density = dm.density
                // 上次拖到哪儿，下次还放哪儿；没拖过就抬到底部手势条上方一点
                posX = savedX() ?: (dm.widthPixels / 2)
                posY = savedY() ?: (dm.heightPixels - area.insetBottom - (150 * density).toInt())
                setLocked(isLocked())
                val w = host.open(
                    OverlayPlacement(Gravity.TOP or Gravity.START, posX, posY),
                    // 解锁时接触摸（才能拖）；锁定时不接触摸（按在字幕上等于按在下面的 App 上）
                    touchable = !isLocked(),
                ) { SubtitleBar() }
                window = w
                if (w == null) {
                    error = str(R.string.lo_denied)
                } else {
                    _shown.value = true
                    Log.i(TAG, str(R.string.lo_shown))
                    if (!isLocked()) {
                    w.draggable(object : OverlayDrag {
                        private var baseX = 0
                        private var baseY = 0

                        override fun start() {
                            baseX = posX
                            baseY = posY
                            Log.i(TAG, "字幕拖动：开始 at $posX,$posY")
                        }

                        override fun move(dx: Float, dy: Float) {
                            // 夹在屏幕里，别拖出去找不回来
                            val maxX = (dm.widthPixels - w.width).coerceAtLeast(0)
                            val maxY = (dm.heightPixels - w.height).coerceAtLeast(0)
                            posX = (baseX + dx).toInt().coerceIn(0, maxX)
                            posY = (baseY + dy).toInt().coerceIn(0, maxY)
                            w.place(OverlayPlacement(Gravity.TOP or Gravity.START, posX, posY))
                        }

                        override fun end(dx: Float, dy: Float) {
                            save(posX, posY)
                            Log.i(TAG, "字幕拖动：结束 → $posX,$posY")
                        }
                    })
                    // 长按锁上：之后按在字幕上会落到下面的 App
                    w.holdable(object : OverlayHold {
                        override fun start(rawX: Float, rawY: Float) = Unit
                        override fun move(rawX: Float, rawY: Float) = Unit
                        override fun end(rawX: Float, rawY: Float) {
                            if (toggleLock()) Log.i(TAG, "字幕已锁定穿透")
                        }
                        override fun cancel() = Unit
                    }, holdMs = 500)
                    }
                    // 首次居中：窗口宽要等排版完才知道
                    if (!hasSavedPos()) {
                        main.postDelayed({
                            runCatching {
                                if (w.isOpen && w.width > 0) {
                                    posX = ((dm.widthPixels - w.width) / 2).coerceAtLeast(0)
                                    w.place(OverlayPlacement(Gravity.TOP or Gravity.START, posX, posY))
                                }
                            }
                        }, 120)
                    }
                }
            }.onFailure {
                Log.w(TAG, str(R.string.lo_failed, it.message.orEmpty()))
                error = str(R.string.lo_failed, it.message.orEmpty())
            }
        }
        return error
    }

    /** 关掉再按当前锁定状态重开，位置沿用。改 touchable 只能这么做。 */
    private fun reopen(svc: ScreenAccessibility) {
        runCatching { window?.close() }
        window = null
        val host = svc.overlays()
        val w = host.open(
            OverlayPlacement(Gravity.TOP or Gravity.START, posX, posY),
            touchable = !isLocked(),
        ) { SubtitleBar() }
        window = w
        _shown.value = w != null
        if (w != null && !isLocked()) {
            w.draggable(object : OverlayDrag {
                private var baseX = 0
                private var baseY = 0
                override fun start() { baseX = posX; baseY = posY }
                override fun move(dx: Float, dy: Float) {
                    val dm = svc.resources.displayMetrics
                    posX = (baseX + dx).toInt().coerceIn(0, (dm.widthPixels - w.width).coerceAtLeast(0))
                    posY = (baseY + dy).toInt().coerceIn(0, (dm.heightPixels - w.height).coerceAtLeast(0))
                    w.place(OverlayPlacement(Gravity.TOP or Gravity.START, posX, posY))
                }
                override fun end(dx: Float, dy: Float) { save(posX, posY) }
            })
        }
    }

    fun hide() {
        main.post {
            runCatching { window?.close() }
            window = null
            _shown.value = false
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
    // 没字的时候也要露一块：否则窗口是空的，用户既看不见也没法把它拖到合适的位置
    val idle = src.isBlank() && dst.isBlank()

    Column(
        Modifier
            .widthIn(max = 360.dp)
            .clip(RoundedCornerShape(14.dp))
            .background(Color(0xF2101012))
            .padding(horizontal = 14.dp, vertical = 10.dp),
    ) {
        if (idle) {
            // 空态给一块能抓的把手：能看见、能拖动，也提醒这是可移动的
            Text(
                InterpretOverlay.hintText(),
                color = Color(0xFF9C9CA3),
                fontSize = 12.sp,
                maxLines = 2,
                modifier = Modifier.fillMaxWidth(),
            )
        }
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
