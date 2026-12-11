package com.wangzan101.mika.voice

import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.Box
import com.wangzan101.mika.ui.theme.MikaTheme
import com.wangzan101.mika.ui.theme.MikaShapes
import androidx.compose.ui.Alignment
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.semantics.Role
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.clickable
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

    /** 胶囊形态还是展开形态。点一下切换。 */
    private val _expanded = kotlinx.coroutines.flow.MutableStateFlow(false)
    val expanded: kotlinx.coroutines.flow.StateFlow<Boolean> = _expanded

    fun toggleExpanded() {
        _expanded.value = !_expanded.value
    }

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

    /** Composable 里取资源（用 init 存下的应用上下文）。 */
    fun appCtxString(id: Int): String = appCtx?.getString(id).orEmpty()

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
                ) { ThemedSubtitleBar(svc) }
                window = w
                if (w == null) {
                    error = str(R.string.lo_denied)
                } else {
                    _shown.value = true
                    _expanded.value = false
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
                    main.postDelayed({
                        Log.i(TAG, "胶囊尺寸 ${w.width}x${w.height} @ $posX,$posY 锁定=${isLocked()}")
                    }, 500)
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
        ) { ThemedSubtitleBar(svc) }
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


/**
 * 浮层的 ComposeView 建在无障碍服务里，外面没有任何主题；
 * [SubtitleBar] 读 `MikaTheme.colors`，不套一层就会直接报错、什么都不画。
 */
@Composable
private fun ThemedSubtitleBar(svc: ScreenAccessibility) {
    val night = (svc.resources.configuration.uiMode and
        android.content.res.Configuration.UI_MODE_NIGHT_MASK) ==
        android.content.res.Configuration.UI_MODE_NIGHT_YES
    MikaTheme(dark = night, reduceMotion = true) { SubtitleBar() }
}

/**
 * 字幕本体。形制跟着他们的胶囊走：40dp 高、`MikaShapes.Pill`、13.5sp Medium、左侧一个状态点。
 *
 * 两种形态：
 * - 胶囊（默认）：一行，只显示最新译文，够看不挡画面；
 * - 展开（点一下）：原文一行灰 + 译文最多三行。
 *
 * 长按由 [OverlayFrame] 的 hold 接管（锁上拖动），所以这里只处理点按。
 */
@Composable
private fun SubtitleBar() {
    val st by InterpretRuntime.state.collectAsState()
    val expanded by InterpretOverlay.expanded.collectAsState()
    val c = MikaTheme.colors

    val src = st.partialSource.ifBlank { st.segments.lastOrNull()?.source.orEmpty() }
    val dst = st.partialTarget.ifBlank { st.segments.lastOrNull()?.target.orEmpty() }
    // 没字的时候也要露一块：否则窗口是空的，用户既看不见也没法把它拖到合适的位置
    val idle = src.isBlank() && dst.isBlank()

    val shape = if (expanded) RoundedCornerShape(20.dp) else MikaShapes.Pill
    val dot = when {
        st.speaking -> c.warnSolid
        st.phase == "listening" -> c.ok
        st.phase == "reconnecting" || st.phase == "failed" -> c.warnSolid
        idle -> c.ink3
        else -> c.ok
    }

    Row(
        Modifier
            .widthIn(max = if (expanded) 340.dp else 300.dp)
            .clip(shape)
            // 压在视频上要保证可读：底色取卡片色，接近不透明
            .background(c.surface.copy(alpha = 0.95f))
            .clickable(role = Role.Button) { InterpretOverlay.toggleExpanded() }
            .padding(horizontal = 14.dp, vertical = 10.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        // 状态点：在听绿、播报黄、断开灰
        Box(Modifier.size(8.dp).background(dot, MikaShapes.Pill))
        Spacer(Modifier.width(8.dp))
        Column(Modifier.weight(1f, fill = false)) {
            when {
                idle -> Column {
                    Text(
                        InterpretOverlay.hintText(),
                        color = c.ink3,
                        fontSize = 13.5.sp,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                    // 展开态多给一句用法：不然点一下没字可看，用户会以为点坏了
                    if (expanded) {
                        Spacer(Modifier.height(2.dp))
                        Text(
                            InterpretOverlay.appCtxString(R.string.lo_tap_hint),
                            color = c.ink3.copy(alpha = 0.7f),
                            fontSize = 11.5.sp,
                            lineHeight = 15.sp,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                        )
                    }
                }
                else -> {
                    if (expanded && src.isNotBlank()) {
                        Text(
                            src,
                            color = c.ink3,
                            fontSize = 11.5.sp,
                            lineHeight = 15.sp,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                        )
                        Spacer(Modifier.height(2.dp))
                    }
                    Text(
                        dst.ifBlank { src },
                        color = c.ink,
                        fontSize = if (expanded) 17.sp else 13.5.sp,
                        lineHeight = if (expanded) 22.sp else 18.sp,
                        fontWeight = FontWeight.Medium,
                        maxLines = if (expanded) 3 else 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                }
            }
        }
    }
}
