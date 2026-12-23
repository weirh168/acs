package com.wangzan101.mika.macro

import android.view.accessibility.AccessibilityEvent
import android.view.accessibility.AccessibilityNodeInfo
import com.wangzan101.mika.core.macro.Macro
import com.wangzan101.mika.core.macro.MacroAction
import com.wangzan101.mika.i18n.tr
import com.wangzan101.mika.R
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.launch
import com.wangzan101.mika.task.ReminderLog
import com.wangzan101.mika.cap.phone.a11y.ScreenAccessibility
import android.os.Handler
import android.os.Looper

/**
 * 人手录制:把用户在目标 App 里的点击、长按、滑动、输入原样抄下来,含坐标和人手节奏。
 *
 * 为什么要坐标:被限流的 App 往往把整屏做成一个节点(微信就是这样,读屏只给 1 个节点 0 段文本),
 * 按控件认根本对不上;只有「人按在哪儿、隔多久按下一处」才能原样复制。
 *
 * 录制期间**不做任何干预**:不弹提示、不点任何东西,只旁听无障碍事件。
 * 密码输入只记「这里输入过」,不记内容。
 */
object MacroRecorder {

    data class Recording(
        val packageName: String,
        val startedAtMs: Long,
        /** 录制时的屏幕尺寸:坐标按它夹紧,滑动也按它取安全区间。 */
        val width: Int = 1080,
        val height: Int = 2400,
        val actions: MutableList<MacroAction> = mutableListOf(),
        var lastAtMs: Long = startedAtMs,
        var truncated: Boolean = false,
    /** 录制期间屏幕上出现过的短文字（滚动保留最近的），停止时拿来当终局指纹。 */
    val seenTexts: MutableList<String> = mutableListOf(),
    )

    private const val MAX_ACTIONS = 80
    /** 同一个控件 400ms 内的重复事件(系统常连发两次)只记一次。 */
    private const val DEDUP_MS = 400L
    /**
     * 一次人类滑动在无障碍里会连发好几个滚动事件(惯性越强事件越多)。
     * 这么久以内的连续滚动算同一次手势,只留一条——否则回放会变成「滑一下、抖三下」。
     */
    private const val SCROLL_MERGE_MS = 600L
    /** 紧跟着的反向滚动多半是同一次手势的抖动/回弹,不当成新的一滑。 */
    private const val SCROLL_BOUNCE_MS = 900L

    @Volatile private var current: Recording? = null

    private val _state = MutableStateFlow<MacroUi?>(null)
    val state: StateFlow<MacroUi?> = _state

    data class MacroUi(val packageName: String, val steps: Int, val startedAtMs: Long)

    fun isRecording(): Boolean = current != null

    private val main = Handler(Looper.getMainLooper())

    /** 录制中的浮条;停止时回调保存(名字用自动名,之后可改名)。 */
    private val chip: MacroChip by lazy {
        MacroChip(onStop = { stopFromChip() }, onDiscard = { discardFromChip() })
    }

    /** 浮条上点「作废」:丢掉这次录制,不写文件。 */
    fun discardFromChip(): String {
        if (current == null) return "not-recording"
        val steps = current?.actions?.size ?: 0
        cancel()
        toast(tr(R.string.sweep_ui_macro_discarded_toast, steps))
        return "discarded:$steps"
    }

    private fun toast(text: String) {
        main.post {
            runCatching {
                val ctx = ScreenAccessibility.instance.value?.applicationContext ?: lastContext
                if (ctx != null) android.widget.Toast.makeText(ctx, text, android.widget.Toast.LENGTH_LONG).show()
            }
        }
    }

    /**
     * 浮条上点「停止」时做的事:收尾 + **真的存下来**。
     *
     * 之前这里只做了 stop(),没有 put —— 用户以为存好了,其实掉的录制直接消失
     * (2026-12-04 用户录了 33 步就撞上这个)。
     */
    fun stopFromChip(): String {
        val rec = current ?: return "not-recording"
        val auto = tr(
            R.string.sweep_ui_macro_default_name,
            java.text.SimpleDateFormat("MM-dd HH:mm", java.util.Locale.US).format(java.util.Date()),
        )
        val saved = stop(auto, rec.width, rec.height)
        val ctx = ScreenAccessibility.instance.value?.applicationContext ?: lastContext
        return when {
            saved == null -> {
                log("macro rec: chip stop, 没有任何动作被记录,未保存")
                "empty"
            }
            ctx == null -> {
                log("macro rec: chip stop, 拿不到 context,未保存 " + saved.name)
                "no-context"
            }
            else -> {
                val ok = runCatching { MacroStore.of(ctx).put(saved) }.isSuccess
                log("macro rec: " + (if (ok) "saved" else "保存失败") + " '" + saved.name + "' actions=" + saved.actions.size + " (浮条停止)")
                if (ok) {
                    toast(tr(R.string.sweep_ui_macro_saved_toast, saved.name, saved.actions.size))
                    "saved:" + saved.name + ":" + saved.actions.size
                } else {
                    toast(tr(R.string.sweep_ui_macro_save_failed_toast))
                    "fail:" + saved.name
                }
            }
        }
    }

    /**
     * 录制期间盯着无障碍有没有掉线。
     *
     * 掉线时浮条会消失、事件也停了,但录制状态还在——用户以为还在录,实际什么都没记。
     * 这里负责:掉线时写日志 + 收浮条 + 提示一句;恢复后把浮条重新贴回去。
     */
    private val monitorScope = kotlinx.coroutines.CoroutineScope(
        kotlinx.coroutines.SupervisorJob() + kotlinx.coroutines.Dispatchers.Default,
    )
    private var monitor: kotlinx.coroutines.Job? = null

    private fun startMonitor() {
        monitor?.cancel()
        monitor = monitorScope.launch {
            var lastOk = true
            while (current != null) {
                val ok = ScreenAccessibility.instance.value != null
                if (ok != lastOk) {
                    lastOk = ok
                    if (ok) {
                        log("macro rec: 无障碍已恢复,继续录制")
                        main.post { runCatching { chip.show() } }
                    } else {
                        log("macro rec: 无障碍掉线,录制已暂停采集(恢复后自动继续)")
                        main.post {
                            runCatching { chip.hide() }
                            runCatching {
                                val ctx = lastContext
                                if (ctx != null) {
                                    android.widget.Toast.makeText(
                                        ctx,
                                        tr(R.string.sweep_ui_macro_a11y_lost_toast),
                                        android.widget.Toast.LENGTH_LONG,
                                    ).show()
                                }
                            }
                        }
                    }
                }
                kotlinx.coroutines.delay(1_500)
            }
        }
    }

    private var lastContext: android.app.Application? = null

    private fun log(line: String) {
        // 掉线时无障碍实例为空,不能因此把「掉线」这条日志本身也吞掉:
        // 用开始录制时存下的 context 兜底。
        val ctx = ScreenAccessibility.instance.value?.applicationContext ?: lastContext ?: return
        ReminderLog.append(ctx, line)
    }

    /** 开录;已经在录就先停掉旧的。 */
    fun start(packageName: String, width: Int = 0, height: Int = 0) {
        if (packageName.isBlank()) return
        val now = System.currentTimeMillis()
        current = Recording(
            packageName = packageName,
            startedAtMs = now,
            width = width.takeIf { it > 0 } ?: 1080,
            height = height.takeIf { it > 0 } ?: 2400,
        )
        _state.value = MacroUi(packageName, 0, now)
        lastContext = ScreenAccessibility.instance.value?.applicationContext as? android.app.Application
        log("macro rec: start pkg=$packageName size=${width}x$height")
        // 用户要去别的 App 操作,提示必须贴在屏幕上
        main.post { runCatching { chip.show() } }
        startMonitor()
    }

    /** 收尾并返回宏;没录到东西返回 null。 */
    fun stop(name: String, screenW: Int, screenH: Int): Macro? {
        val rec = current ?: return null
        current = null
        _state.value = null
        main.post { runCatching { chip.hide() } }
        log("macro rec: stop name=$name actions=${rec.actions.size} truncated=${rec.truncated}")
        rec.actions.forEachIndexed { i, a ->
            log(
                "macro rec:   #" + (i + 1) + " " + a.kind +
                    " at=(" + a.x + "," + a.y + ")-(" + a.x2 + "," + a.y2 + ")" +
                    " delay=" + a.delayMs + "ms hold=" + a.holdMs +
                    (a.label?.let { " label=" + it } ?: "") +
                    (a.text?.let { " text=" + it } ?: "") +
                    (if (a.scrollPx > 0) " scrollPx=" + a.scrollPx else ""),
            )
        }
        if (rec.actions.isEmpty()) return null
        // 终局指纹要"录完那一刻整屏长什么样"。
        // 光靠事件流只有零星几个节点（实测只抓到「蓝牙」一个字），太薄；
        // 所以停录时再从无障碍读一遍真实整屏，两边合并。
        val live = runCatching {
            ScreenAccessibility.instance.value
                ?.let { MacroReplayer.screenLabels(it) }
                .orEmpty()
        }.getOrDefault(emptyList())
        val merged = live + rec.seenTexts.takeLast(40)
        val endLabels = com.wangzan101.mika.core.macro.MacroOutcome.normalize(merged)
        log("macro rec: endLabels=${endLabels.joinToString("、")}")
        return Macro(
            id = MacroStore.newId(),
            name = name.ifBlank { "手动录制" },
            packageName = rec.packageName,
            width = screenW,
            height = screenH,
            actions = rec.actions.toList(),
            createdAt = rec.startedAtMs,
            endLabels = endLabels,
        )
    }

    fun cancel() {
        current = null
        _state.value = null
        main.post { runCatching { chip.hide() } }
        log("macro rec: cancel")
    }

    /** 无障碍服务每来一个事件都过一下;不在录制、不是目标 App 就直接返回。 */
    fun offer(event: AccessibilityEvent) {
        val rec = current ?: return
        val pkg = event.packageName?.toString() ?: return
        if (pkg != rec.packageName) return
        // 终局指纹：只收集"这一屏上稳定的短文字"，滑动/切页都会带来 CONTENT_CHANGED
        if (event.eventType == AccessibilityEvent.TYPE_WINDOW_CONTENT_CHANGED ||
            event.eventType == AccessibilityEvent.TYPE_WINDOW_STATE_CHANGED
        ) {
            for (i in 0 until event.text.size) {
                val t = event.text[i]?.toString()?.trim().orEmpty()
                if (t.isNotEmpty() && t.length <= 40) {
                    rec.seenTexts += t
                    if (rec.seenTexts.size > 400) rec.seenTexts.removeAt(0)
                }
            }
        }
        val source = runCatching { event.source }.getOrNull() ?: return
        try {
            val bounds = android.graphics.Rect()
            source.getBoundsInScreen(bounds)
            val label = labelOf(source)
            val at = event.eventTime
            when (event.eventType) {
                AccessibilityEvent.TYPE_VIEW_CLICKED ->
                    add(rec, MacroAction("tap", rec.clampX(cx(bounds)), rec.clampY(cy(bounds)), holdMs = 60, pkg = pkg, label = label), at)
                AccessibilityEvent.TYPE_VIEW_LONG_CLICKED ->
                    add(rec, MacroAction("longTap", rec.clampX(cx(bounds)), rec.clampY(cy(bounds)), holdMs = 650, pkg = pkg, label = label), at)
                AccessibilityEvent.TYPE_VIEW_SCROLLED ->
                    scrollOf(rec, event)?.let { add(rec, it, at) }
                AccessibilityEvent.TYPE_VIEW_TEXT_CHANGED -> {
                    val text = if (source.isPassword) null else source.text?.toString()?.take(120)
                    add(rec, MacroAction("type", rec.clampX(cx(bounds)), rec.clampY(cy(bounds)), text = text, pkg = pkg, label = label), at)
                }
            }
        } finally {
            runCatching { source.recycle() }
        }
    }

    private fun add(rec: Recording, action: MacroAction, atMs: Long) {
        if (rec.actions.size >= MAX_ACTIONS) {
            rec.truncated = true
            return
        }
        val prev = rec.actions.lastOrNull()
        val gap = atMs - rec.lastAtMs
        // 同一次滑动的手势碎片:并进上一步,不新增
        if (prev != null && prev.kind == "swipe" && action.kind == "swipe") {
            val sameDirection = (prev.y2 - prev.y) * (action.y2 - action.y) > 0
            if (gap <= SCROLL_MERGE_MS && (sameDirection || gap <= SCROLL_BOUNCE_MS)) {
                // 同一次手势:不新增,但把这次滚动的距离累进去,回放时按真实距离取长度
                rec.actions[rec.actions.lastIndex] = prev.copy(scrollPx = prev.scrollPx + action.scrollPx)
                rec.lastAtMs = atMs
                return
            }
        }
        // 滑动刚结束时的「假点击」:手指抬起、惯性停下,系统常补一个点击事件。
        // 位置若落在刚才那条滑动路径附近,就不是人真要点的东西,丢掉。
        if (prev != null && prev.kind == "swipe" && (action.kind == "tap" || action.kind == "longTap") &&
            gap < 260 && kotlin.math.abs(action.x - prev.x) <= 120
        ) {
            return
        }
        // 同一位置、几乎同一时刻的重复事件并掉
        if (prev != null && prev.kind == action.kind && prev.x == action.x && prev.y == action.y &&
            gap < DEDUP_MS
        ) {
            return
        }
        val delay = gap.coerceIn(0L, 30_000L)
        rec.actions += action.copy(delayMs = delay)
        rec.lastAtMs = atMs
        _state.value = MacroUi(rec.packageName, rec.actions.size, rec.startedAtMs)
    }

    /**
     * 滑动:不用滚动节点自己的位置,改成**屏幕中间的安全带**。
     *
     * 原因:列表的滚动节点常常占满整屏,按它的 bounds 算,滑动的起点会落在 y=0 或 y=2286,
     * 回放时正好是「下拉通知栏」「贴近手势条」——那会触发系统手势,把整个流程打断。
     * 我们能确定的是**方向**和**节奏**;距离按屏高取一段像人的长度,落点在内容区里。
     */
    private fun scrollOf(rec: Recording, event: AccessibilityEvent): MacroAction? {
        val delta = event.scrollDeltaY
        if (delta == 0) return null
        val x = rec.width / 2
        val span = (rec.height * 42 / 100).coerceAtLeast(240)
        val mid = rec.height / 2
        val top = (mid - span / 2).coerceAtLeast(rec.height / 10)
        val bottom = (mid + span / 2).coerceAtMost(rec.height * 9 / 10)
        // scrollDeltaY>0:内容往回滚(手指往上);<0:手指往下
        return if (delta > 0) {
            MacroAction("swipe", x, bottom, x2 = x, y2 = top, holdMs = 220, scrollPx = kotlin.math.abs(delta))
        } else {
            MacroAction("swipe", x, top, x2 = x, y2 = bottom, holdMs = 220, scrollPx = kotlin.math.abs(delta))
        }
    }

    /** 坐标必须落在屏内:横向列表的节点常有一半在屏外,算出来的中心会跑到 1620 这种位置。 */
    private fun Recording.clampX(x: Int): Int = x.coerceIn(0, width - 1)
    private fun Recording.clampY(y: Int): Int = y.coerceIn(0, height - 1)

    /**
     * 只给**按钮类**短文字留名字,长文字(文章标题、消息内容)一律不留。
     *
     * 有名字的步骤回放时会去屏幕上找这个名字,找不到就停下问你——这对「确定」「发送」
     * 这种按钮是对的,但对信息流里的文章标题是灾难:内容每天都不一样,拿它当锚点
     * 必然对不上(实测「头条长浏览」跑到第 9 步就停在一篇文章标题上)。
     * 所以这里只保留短标签,内容类文字退回纯坐标点按(和录的时候人按的位置一致)。
     */
    private fun labelOf(node: AccessibilityNodeInfo): String? {
        val raw = (node.text?.toString() ?: node.contentDescription?.toString())?.trim().orEmpty()
        if (raw.isEmpty()) return null
        val looksLikeContent = raw.length > 10 || raw.any { it in "，。！？；：、…—-\n" }
        return if (looksLikeContent) null else raw.take(10)
    }

    private fun cx(r: android.graphics.Rect) = r.centerX()
    private fun cy(r: android.graphics.Rect) = r.centerY()
}
