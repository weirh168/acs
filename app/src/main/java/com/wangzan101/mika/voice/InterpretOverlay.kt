package com.wangzan101.mika.voice

import androidx.compose.foundation.layout.Arrangement
import kotlinx.coroutines.delay
import androidx.compose.runtime.setValue
import androidx.compose.runtime.remember
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.foundation.gestures.detectTapGestures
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
import androidx.compose.ui.input.pointer.pointerInput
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
    /** 锁定后仍可长按的小圆点：字幕本体已经不接触摸，靠它解开。 */
    private var handle: OverlayWindow? = null

    /** 这里不在 Activity 里，拿不到 ctx；由 startOverlayMode 传进来一份应用上下文。 */
    @Volatile
    private var appCtx: android.content.Context? = null

    /** 胶囊形态还是展开形态。点一下切换。 */
    private val _expanded = kotlinx.coroutines.flow.MutableStateFlow(false)
    val expanded: kotlinx.coroutines.flow.StateFlow<Boolean> = _expanded

    /**
     * 双击字幕退出：收起浮层并结束这次同传。
     *
     * 悬浮字幕是"自己起会话"的模式（看视频用），退出时把会话一起收掉，
     * 只关窗不动会话会留下一个还在收音的任务。
     */
    /**
     * 三击：把这次同传的记录交给主模型整理成文档。
     *
     * 做法是拉起主界面并把提示词填进输入框——整理和落文件交给带工具的主模型，
     * 比在这里悄悄调一次模型牢靠（能看到、能改、能再追问）。
     */
    fun openDoc() {
        val ctx = appCtx ?: return
        val prompt = InterpretRuntime.docPrompt()
        if (prompt.isBlank()) {
            toast(str(R.string.lo_doc_empty))
            Log.i(TAG, "整理文档：还没有记录")
            return
        }
        // 先落一份原始记录：模型那步可能超时/断网/写盘失败，先把记录保住
        val saved = InterpretRuntime.saveTranscriptFile()
        toast(
            if (saved != null) str(R.string.lo_doc_saved) else str(R.string.lo_doc_working),
        )
        Log.i(TAG, "整理文档：已存 ${saved?.name ?: "（落盘失败）"}，准备交给主界面")
        main.post {
            runCatching {
                InterpretRuntime.putPendingPrompt(prompt)
                val i = android.content.Intent(ctx, com.wangzan101.mika.ui.MainActivity::class.java)
                    .addFlags(android.content.Intent.FLAG_ACTIVITY_NEW_TASK)
                ctx.startActivity(i)
                Log.i(TAG, "整理文档：已把 ${InterpretRuntime.state.value.segments.size} 段记录交给主界面整理")
            }.onFailure {
                toast(str(R.string.lo_doc_failed))
                Log.w(TAG, "整理文档：拉不起主界面 ${it.message}")
            }
        }
    }

    fun exitOverlay() {
        main.post { runCatching { InterpretRuntime.stopOverlayMode() } }
    }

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
     * 锁定 / 解锁。长按字幕锁上，再长按那个小圆点解开。
     *
     * 锁定时字幕窗口置 NOT_TOUCHABLE（按在字幕上落到下面的 App），
     * 所以另开一个 [handle] 小圆点留在原地——它一直可触摸，长按它就解锁。
     */
    fun toggleLock(): Boolean {
        val next = !isLocked()
        setLocked(next)
        val svc = ScreenAccessibility.instance.value
        if (svc != null) {
            main.post { runCatching { openWindows(svc) } }
        }
        return next
    }

    private fun save(x: Int, y: Int) {
        prefs()?.edit()?.putInt("x", x)?.putInt("y", y)?.apply()
    }

    fun init(context: android.content.Context) {
        appCtx = context.applicationContext
    }

    /** 浮层这边没有任何界面能显示错误，只能靠 Toast 让人看见。 */
    private fun toast(text: String) {
        if (text.isBlank()) return
        main.post {
            runCatching {
                android.widget.Toast.makeText(appCtx, text, android.widget.Toast.LENGTH_SHORT).show()
            }
        }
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
                val area = svc.overlays().area()
                val dm = svc.resources.displayMetrics
                val density = dm.density
                // 上次拖到哪儿，下次还放哪儿；没拖过就抬到底部手势条上方一点
                posX = savedX() ?: (dm.widthPixels / 2)
                posY = savedY() ?: (dm.heightPixels - area.insetBottom - (150 * density).toInt())
                setLocked(isLocked())
                _expanded.value = false
                // 开窗只有一条路：锁定时会连带把「圆点」也开出来，否则锁上以后长按不到任何东西
                openWindows(svc)
                if (window == null) error = str(R.string.lo_denied) else Log.i(TAG, str(R.string.lo_shown))
            }.onFailure {
                Log.w(TAG, str(R.string.lo_failed, it.message.orEmpty()))
                error = str(R.string.lo_failed, it.message.orEmpty())
            }
        }
        return error
    }

    /**
     * 关掉两扇窗，按当前锁定状态重开，位置沿用。
     *
     * 改 `touchable` 只能关掉重开；锁定时额外开一个可触摸的小圆点，
     * 否则用户锁上以后就再也长按不到任何东西。
     */
    /**
     * 开窗：字幕本体 +（可以一直有的）小圆点。
     *
     * 为什么圆点一直留着而不是只在锁定时出现——**长按必须有个稳定的落点**。
     * 字幕本体里有可点的内容（点一下展开），Compose 的点击会把长按吃掉，
     * 实测长按字幕不触发；放在圆点这扇小窗上（里面没有任何可点内容）就稳定了。
     *
     * - 圆点：短拖 = 整体移动；长按 = 锁定 / 解锁（两种状态来回切）
     * - 字幕：点 = 展开/收起；解锁时可拖；锁定时整扇窗 NOT_TOUCHABLE，点击穿透
     */
    private fun openWindows(svc: ScreenAccessibility) {
        runCatching { window?.close() }
        runCatching { handle?.close() }
        window = null
        handle = null

        val locked = isLocked()
        val host = svc.overlays()
        val dm = svc.resources.displayMetrics
        val density = dm.density

        val w = host.open(
            OverlayPlacement(Gravity.TOP or Gravity.START, posX, posY),
            touchable = !locked,
        ) { ThemedSubtitleBar(svc) }
        window = w
        _shown.value = w != null
        if (w == null) return

        // 字幕：解锁时才接线（锁定时窗口不接触摸，接了也收不到）
        if (!locked) {
            w.draggable(object : OverlayDrag {
                private var bx = 0
                private var by = 0
                override fun start() { bx = posX; by = posY }
                override fun move(dx: Float, dy: Float) { moveBoth(w, null, bx, by, dx, dy, dm) }
                override fun end(dx: Float, dy: Float) { save(posX, posY) }
            })
        }

        // 圆点：常驻。位置压在字幕左侧状态点上（锁定时它就是唯一能摸到的地方）
        val dot = (28 * density).toInt()
        val h = host.open(
            OverlayPlacement(
                Gravity.TOP or Gravity.START,
                posX + (14 * density).toInt() - (10 * density).toInt(),
                posY + ((w.height - dot) / 2).coerceAtLeast(0),
            ),
            touchable = true,
        ) { LockHandle(locked) }
        handle = h
        Log.i(TAG, "圆点已就位 锁定=$locked")
        h?.draggable(object : OverlayDrag {
            private var bx = 0
            private var by = 0
            override fun start() { bx = posX; by = posY }
            override fun move(dx: Float, dy: Float) { moveBoth(w, h, bx, by, dx, dy, dm) }
            override fun end(dx: Float, dy: Float) { save(posX, posY) }
        })
        h?.holdable(object : OverlayHold {
            override fun start(rawX: Float, rawY: Float) = Unit
            override fun move(rawX: Float, rawY: Float) = Unit
            override fun end(rawX: Float, rawY: Float) {
                val nowLocked = toggleLock()
                Log.i(TAG, if (nowLocked) "长按：已锁定，点击穿透" else "长按：已解锁，可以拖动")
            }
            override fun cancel() = Unit
        }, holdMs = 500)
    }

    /** 字幕和圆点一起挪：两者保持相对位置。 */
    private fun moveBoth(
        w: OverlayWindow,
        h: OverlayWindow?,
        bx: Int,
        by: Int,
        dx: Float,
        dy: Float,
        dm: android.util.DisplayMetrics,
    ) {
        val maxX = (dm.widthPixels - w.width).coerceAtLeast(0)
        val maxY = (dm.heightPixels - w.height).coerceAtLeast(0)
        posX = (bx + dx).toInt().coerceIn(0, maxX)
        posY = (by + dy).toInt().coerceIn(0, maxY)
        w.place(OverlayPlacement(Gravity.TOP or Gravity.START, posX, posY))
        h?.place(
            OverlayPlacement(
                Gravity.TOP or Gravity.START,
                posX + (14 * dm.density).toInt() - (10 * dm.density).toInt(),
                posY + ((w.height - (28 * dm.density).toInt()) / 2).coerceAtLeast(0),
            ),
        )
    }

    fun hide() {
        main.post {
            runCatching { window?.close() }
            runCatching { handle?.close() }
            window = null
            handle = null
            _shown.value = false
            Log.i(TAG, str(R.string.lo_hidden))
        }
    }
}


/**
 * 浮层的 ComposeView 建在无障碍服务里，外面没有任何主题；
 * [SubtitleBar] 读 `MikaTheme.colors`，不套一层就会直接报错、什么都不画。
 */
/** 锁定后留在原地的小圆点：字幕本体不接触摸了，它是唯一还能长按到的地方。 */
@Composable
private fun LockHandle(locked: Boolean) {
    val c = MikaTheme.colors
    Box(
        Modifier
            .size(32.dp)
            .clip(MikaShapes.Pill)
            .background(c.surface.copy(alpha = 0.92f)),
        contentAlignment = Alignment.Center,
    ) {
        // 锁定=黄点（点按穿透），解锁=绿点（可拖可长按）
        Box(Modifier.size(10.dp).background(if (locked) c.warnSolid else c.ok, MikaShapes.Pill))
    }
}


/** 胶囊展开态里的小按钮：13.5sp、浅底、pill。 */
@Composable
private fun CapsuleAction(text: String, onClick: () -> Unit) {
    val c = MikaTheme.colors
    Text(
        text,
        color = c.accent,
        fontSize = 13.sp,
        fontWeight = FontWeight.Medium,
        modifier = Modifier
            .clip(MikaShapes.Pill)
            .background(c.accentSoft)
            .clickable(role = Role.Button, onClick = onClick)
            .padding(horizontal = 12.dp, vertical = 6.dp),
    )
}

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

    // 上一次点击的时刻：只有"已经展开又立刻再点一下"才算退出，折叠态永远只切形态。
    // 这样单击永远零延迟（原来等 380ms 才敢动，那是拿最高频的动作去换三击）。
    var lastTapAt by remember { androidx.compose.runtime.mutableStateOf(0L) }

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
            .padding(horizontal = 14.dp, vertical = 10.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Column(
            Modifier
                .weight(1f, fill = false)
                .pointerInput(expanded) {
                    detectTapGestures(
                        onTap = {
                            val now = System.currentTimeMillis()
                            val quick = now - lastTapAt <= 350
                            lastTapAt = now
                            if (expanded && quick) InterpretOverlay.exitOverlay()
                            else InterpretOverlay.toggleExpanded()
                        },
                    )
                },
        ) {
            when {
                idle -> Column {
                    Text(
                        InterpretOverlay.hintText(),
                        color = c.ink3,
                        fontSize = 13.5.sp,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                    if (expanded) {
                        Spacer(Modifier.height(8.dp))
                        Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                            CapsuleAction(InterpretOverlay.appCtxString(R.string.lt_record_make)) {
                                InterpretOverlay.openDoc()
                            }
                            CapsuleAction(InterpretOverlay.appCtxString(R.string.lo_exit)) {
                                InterpretOverlay.exitOverlay()
                            }
                        }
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
                    if (expanded) {
                        Spacer(Modifier.height(8.dp))
                        // 整理文档、退出都做成看得见的按钮：不用记手势，也不会误触
                        Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                            CapsuleAction(InterpretOverlay.appCtxString(R.string.lt_record_make)) {
                                InterpretOverlay.openDoc()
                            }
                            CapsuleAction(InterpretOverlay.appCtxString(R.string.lo_exit)) {
                                InterpretOverlay.exitOverlay()
                            }
                        }
                    }
                }
            }
        }
    }
}
