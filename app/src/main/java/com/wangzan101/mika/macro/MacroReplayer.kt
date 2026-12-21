package com.wangzan101.mika.macro

import android.util.Log
import android.graphics.Path
import com.wangzan101.mika.cap.phone.a11y.ScreenAccessibility
import com.wangzan101.mika.core.macro.Macro
import com.wangzan101.mika.core.macro.MacroAction
import kotlinx.coroutines.delay

/**
 * 原样重放人手录制,但**每一步都先核对再动手**。
 *
 * 为什么:录制时记住的是「屏幕上某个位置」,回放时那片区域可能已经换了东西(信息流刷新、
 * 推荐位变了)。所以:
 * - 录制时带名字的点按(『关注』『首页』)回放时先在当前屏上找同名控件,
 *   找到就点它**现在的**位置(而不是录制时的像素);找不到就停下来问,不盲点。
 * - 没名字的点按(图片、卡片)本来就没有可核对的依据,只能按坐标点,这类步骤回放前
 *   会如实报给用户。
 * - 前台 App 变了(比如中途跳到了别的应用)立刻停,不继续点。
 *
 * 不做随机抖动:用户要的是「和上次一样」。
 */
object MacroReplayer {

    private const val TAG = "MIKA-MACRO"

    /** [stoppedAt] 是从 1 开始的步号;[expected] 是录制时的名字;[seen] 是当前屏上看到的样子。 */
    data class Result(
        val ok: Boolean,
        val done: Int,
        val total: Int,
        val failure: String? = null,
        val stoppedAt: Int? = null,
        val expected: String? = null,
        val seen: String? = null,
        /** 没有名字、只能按坐标点的步数:回放前值得让用户知道。 */
        val blindSteps: List<Int> = emptyList(),
        /** 终局校验的结论(人话)。ok=true 时也可能有内容(勉强命中)。 */
        val note: String? = null,
        /** 终局校验没通过时,屏幕上缺哪些录制时有的字。 */
        val missing: List<String> = emptyList(),
    )

    suspend fun run(
        a11y: ScreenAccessibility,
        macro: Macro,
        screenW: Int,
        screenH: Int,
        displayId: Int = 0,
        /** 每一步动手前问一句(返回 true 继续)。为空时遇到对不上就停。 */
        beforeStep: (suspend (index: Int, action: MacroAction, note: String) -> Boolean)? = null,
    ): Result {
        val scaled = macro.scaledTo(screenW, screenH)
        val blind = scaled.actions.filter { it.kind == "tap" && it.label.isNullOrBlank() }
            .map { scaled.actions.indexOf(it) + 1 }
        var done = 0
        for ((index, action) in scaled.actions.withIndex()) {
            if (action.delayMs > 0) delay(action.delayMs)
            // 前台变了就别再点:坐标是给那个 App 的
            currentPackage(a11y)?.let { pkg ->
                val asleep = pkg.contains("aod") || pkg == "com.android.systemui"
                if (macro.packageName.isNotBlank() && pkg != macro.packageName && !asleep) {
                    return Result(
                        false, done, scaled.actions.size,
                        "第 ${index + 1} 步前发现前台变成了「$pkg」,不在录制时的 App 里,已停",
                        index + 1, macro.packageName, pkg, blind,
                    )
                }
                if (asleep) {
                    return Result(
                        false, done, scaled.actions.size,
                        "第 ${index + 1} 步前屏幕息了或锁屏了,回放需要屏幕亮着,已停",
                        index + 1, macro.packageName, pkg, blind,
                    )
                }
            }
            val ok = when (action.kind) {
                "tap", "longTap" -> {
                    val tapped = tapStep(a11y, action, index, displayId) { reason ->
                        beforeStep?.invoke(index + 1, action, reason) ?: false
                    }
                    when {
                        tapped == null -> return Result(
                            false, done, scaled.actions.size,
                            "第 ${index + 1} 步对不上,已停下:找不到『${action.label}』",
                            index + 1, action.label, visibleLabels(a11y), blind,
                        )
                        else -> tapped
                    }
                }
                "swipe" -> runCatching {
                    val (from, to) = swipeGeometry(action, screenH)
                    MacroReplayProbe.begin(macro.packageName)
                    val path = Path().apply {
                        moveTo(from.first.toFloat(), from.second.toFloat())
                        lineTo(to.first.toFloat(), to.second.toFloat())
                    }
                    val sent = a11y.gesture(displayId, path, action.holdMs.coerceAtLeast(120))
                    kotlinx.coroutines.delay(400)
                    val scrolled = MacroReplayProbe.end()
                    // 录的时候滚了这么多,这次几乎没动 → 页面变了(到底了、或已被误点带偏)。
                    // 后面还有依赖坐标的步骤,再跑下去会点到别的东西,所以这里就停。
                    if (action.scrollPx >= 200 && scrolled < action.scrollPx / 4) {
                        return Result(
                            false, done, scaled.actions.size,
                            "第 " + (index + 1) + " 步没滚到位(录制时 " + action.scrollPx + "px,这次 " + scrolled + "px),页面可能变了",
                            index + 1, "滚 " + action.scrollPx + "px", "滚 " + scrolled + "px", blind,
                        )
                    }
                    sent
                }.getOrDefault(false)
                "type" -> typeStep(a11y, action, displayId)
                "back" -> runCatching { a11y.performGlobalAction(android.accessibilityservice.AccessibilityService.GLOBAL_ACTION_BACK) }.getOrDefault(false)
                "wait" -> true
                else -> true
            }
            if (!ok) {
                return Result(
                    false, done, scaled.actions.size,
                    "第 ${index + 1} 步没做成（${scaled.describe(action)}）",
                    index + 1, action.label, null, blind,
                )
            }
            done++
        }
        // 步骤全过了不等于做成了：拿录制时的终局文字比对一次（见 MacroOutcome）。
        // 但要等页面渲染完再判——实测点完立刻读，页面还在加载，会把成功误判成失败。
        var report = com.wangzan101.mika.core.macro.MacroOutcome.compare(
            macro.endLabels,
            readScreenLabels(a11y),
        )
        if (report.verdict != com.wangzan101.mika.core.macro.MacroOutcome.Verdict.PASS) {
            repeat(5) {
                if (report.verdict == com.wangzan101.mika.core.macro.MacroOutcome.Verdict.PASS) return@repeat
                kotlinx.coroutines.delay(500)
                val again = com.wangzan101.mika.core.macro.MacroOutcome.compare(
                    macro.endLabels,
                    readScreenLabels(a11y),
                )
                if (again.matched.size >= report.matched.size) report = again
            }
        }
        Log.i(TAG, "回放终局校验：${report.summary()}")
        if (report.verdict == com.wangzan101.mika.core.macro.MacroOutcome.Verdict.FAIL) {
            return Result(
                false, done, scaled.actions.size,
                "步骤都过了，但没到预期界面（缺：${report.missing.joinToString("、")}）",
                null,
                report.expected.joinToString("、"),
                report.seen.joinToString("、"),
                blind,
                report.summary(),
                report.missing,
            )
        }
        return Result(
            true, done, scaled.actions.size, null, null, null, null, blind,
            report.summary().takeIf { report.verdict != com.wangzan101.mika.core.macro.MacroOutcome.Verdict.PASS },
            report.missing,
        )
    }

    /**
     * 点一步:有名字就先找同名控件,找不到就问一句「要不要按录制坐标硬点」。
     * 返回 null 表示用户选择停下。
     */
    private suspend fun tapStep(
        a11y: ScreenAccessibility,
        action: MacroAction,
        index: Int,
        displayId: Int,
        onMismatch: suspend (reason: String) -> Boolean,
    ): Boolean? {
        val label = action.label?.takeIf { it.isNotBlank() }
        val hold = action.holdMs.coerceAtLeast(40)
        if (label == null) {
            return a11y.taps(displayId, action.x.toFloat(), action.y.toFloat(), 1, hold, 0)
        }
        val hit = findNear(a11y, label, action.x, action.y)
        if (hit != null) {
            // 点在**现在**的位置上,不是录制时的像素
            return a11y.taps(displayId, hit.first.toFloat(), hit.second.toFloat(), 1, hold, 0)
        }
        val seen = visibleLabels(a11y)
        val go = onMismatch("第 ${index + 1} 步找不到『$label』;当前屏上是:$seen")
        if (!go) return null
        return a11y.taps(displayId, action.x.toFloat(), action.y.toFloat(), 1, hold, 0)
    }

    /**
     * 滑动的起止点:方向照录制时的,长度按**录制时页面实际滚动了多少**取,并夹在安全区里。
     *
     * 老录制没有 [MacroAction.scrollPx](那时是估的),就退回按屏高 42% 取。
     */
    private fun swipeGeometry(action: MacroAction, screenH: Int): Pair<Pair<Int, Int>, Pair<Int, Int>> {
        val up = action.y2 < action.y
        val raw = if (action.scrollPx > 0) action.scrollPx.toLong() else (screenH * 42 / 100).toLong()
        // 滚动量当手指行程用:留 20% 余量,并限制在屏高 12%~55%
        val span = (raw * 120 / 100).coerceAtLeast(screenH * 12L / 100).coerceAtMost(screenH * 55L / 100).toInt()
        val mid = ((action.y + action.y2) / 2).coerceIn(screenH * 22 / 100, screenH * 78 / 100)
        val top = (mid - span / 2).coerceAtLeast(screenH / 10)
        val bottom = (mid + span / 2).coerceAtMost(screenH * 9 / 10)
        val x = action.x.coerceIn(1, 10_000)
        return if (up) (x to bottom) to (x to top) else (x to top) to (x to bottom)
    }

    /** 在窗口里找名字等于 [label] 的节点,优先离录制点最近的。 */
    private fun findNear(a11y: ScreenAccessibility, label: String, x: Int, y: Int): Pair<Int, Int>? {
        val root = runCatching { a11y.rootInActiveWindow }.getOrNull() ?: return null
        val matches = ArrayList<Triple<Int, Int, Int>>()
        collect(root, label, matches, depth = 0)
        if (matches.isEmpty()) return null
        val best = matches.minByOrNull { (mx, my, _) ->
            (mx - x) * (mx - x) + (my - y) * (my - y)
        } ?: return null
        return best.first to best.second
    }

    private fun collect(
        node: android.view.accessibility.AccessibilityNodeInfo,
        label: String,
        out: MutableList<Triple<Int, Int, Int>>,
        depth: Int,
    ) {
        if (depth > 30) return
        val text = node.text?.toString()?.trim()
        val desc = node.contentDescription?.toString()?.trim()
        // 先按原策略比；不中再用宽松匹配（忽略空白/全角/大小写）——
        // App 把「发送」写成「发 送」不该让整条录像判死
        val matches = text == label || desc == label ||
            (text != null && text.contains(label) && text.length <= label.length + 6) ||
            com.wangzan101.mika.core.macro.MacroLabelMatcher.same(label, text) ||
            com.wangzan101.mika.core.macro.MacroLabelMatcher.same(label, desc)
        if (matches && node.isVisibleToUser) {
            val rect = android.graphics.Rect()
            node.getBoundsInScreen(rect)
            if (rect.width() > 0 && rect.height() > 0) out += Triple(rect.centerX(), rect.centerY(), 0)
        }
        for (i in 0 until node.childCount) {
            val child = runCatching { node.getChild(i) }.getOrNull() ?: continue
            collect(child, label, out, depth + 1)
        }
    }

    /** 当前屏上能看到的短文字,用来在「对不上」时告诉用户现场是什么样。 */
    /** 当前屏的短文字列表（终局校验用）。读不到就是空表，交给上层判"无从校验"。 */
    fun screenLabels(a11y: ScreenAccessibility): List<String> = readScreenLabels(a11y)

    private fun readScreenLabels(a11y: ScreenAccessibility, limit: Int = 24): List<String> {
        val root = runCatching { a11y.rootInActiveWindow }.getOrNull() ?: return emptyList()
        val out = LinkedHashSet<String>()
        fun walk(node: android.view.accessibility.AccessibilityNodeInfo, depth: Int) {
            if (depth > 20 || out.size >= limit) return
            node.text?.toString()?.trim()?.takeIf { it.isNotEmpty() && it.length <= 12 }?.let { out += it }
            node.contentDescription?.toString()?.trim()?.takeIf { it.isNotEmpty() && it.length <= 12 }?.let { out += it }
            for (i in 0 until node.childCount) {
                runCatching { node.getChild(i) }.getOrNull()?.let { walk(it, depth + 1) }
            }
        }
        walk(root, 0)
        return out.toList()
    }

    private fun visibleLabels(a11y: ScreenAccessibility, limit: Int = 8): String {
        val root = runCatching { a11y.rootInActiveWindow }.getOrNull() ?: return "(读不到屏幕)"
        val out = LinkedHashSet<String>()
        fun walk(node: android.view.accessibility.AccessibilityNodeInfo, depth: Int) {
            if (depth > 20 || out.size >= limit) return
            node.text?.toString()?.trim()?.takeIf { it.isNotEmpty() && it.length <= 12 }?.let { out += it }
            for (i in 0 until node.childCount) {
                runCatching { node.getChild(i) }.getOrNull()?.let { walk(it, depth + 1) }
            }
        }
        walk(root, 0)
        return if (out.isEmpty()) "(屏上没有文字)" else out.joinToString("、")
    }

    private fun currentPackage(a11y: ScreenAccessibility): String? =
        runCatching { a11y.rootInActiveWindow?.packageName?.toString() }.getOrNull()

    /**
     * 输入:先点一下录制时的位置把焦点放回那个输入框,再 SET_TEXT。
     *
     * 只找当前焦点是不够的——回放到这里时焦点可能已经丢了(前一步滑动、页面刚切),
     * 那样 findFocus 为空、SET_TEXT 打到根节点上必然失败(实测就是这么失败的)。
     */
    private suspend fun typeStep(a11y: ScreenAccessibility, action: MacroAction, displayId: Int): Boolean {
        val text = action.text
        if (text.isNullOrEmpty()) return true
        runCatching { a11y.taps(displayId, action.x.toFloat(), action.y.toFloat(), 1, 60, 0) }
        kotlinx.coroutines.delay(250)
        val root = runCatching { a11y.rootInActiveWindow }.getOrNull() ?: return false
        val target = runCatching { root.findFocus(android.view.accessibility.AccessibilityNodeInfo.FOCUS_INPUT) }.getOrNull()
            ?: editableNear(root, action.x, action.y)
            ?: firstEditable(root, 0)
            ?: return false
        return runCatching {
            val args = android.os.Bundle().apply {
                putCharSequence(android.view.accessibility.AccessibilityNodeInfo.ACTION_ARGUMENT_SET_TEXT_CHARSEQUENCE, text)
            }
            target.performAction(android.view.accessibility.AccessibilityNodeInfo.ACTION_SET_TEXT, args)
        }.getOrDefault(false)
    }

    /** 离录制点最近的输入框。 */
    private fun editableNear(node: android.view.accessibility.AccessibilityNodeInfo, x: Int, y: Int): android.view.accessibility.AccessibilityNodeInfo? {
        var best: android.view.accessibility.AccessibilityNodeInfo? = null
        var bestDistance = Int.MAX_VALUE
        fun walk(n: android.view.accessibility.AccessibilityNodeInfo, depth: Int) {
            if (depth > 25) return
            if (n.isEditable && n.isVisibleToUser) {
                val r = android.graphics.Rect()
                n.getBoundsInScreen(r)
                val d = (r.centerX() - x) * (r.centerX() - x) + (r.centerY() - y) * (r.centerY() - y)
                if (d < bestDistance) {
                    bestDistance = d
                    best = n
                }
            }
            for (i in 0 until n.childCount) {
                runCatching { n.getChild(i) }.getOrNull()?.let { walk(it, depth + 1) }
            }
        }
        walk(node, 0)
        return best
    }

    /** 兜底:随便找一个可输入的框。 */
    private fun firstEditable(node: android.view.accessibility.AccessibilityNodeInfo, depth: Int): android.view.accessibility.AccessibilityNodeInfo? {
        if (depth > 25) return null
        if (node.isEditable && node.isVisibleToUser) return node
        for (i in 0 until node.childCount) {
            val child = runCatching { node.getChild(i) }.getOrNull() ?: continue
            firstEditable(child, depth + 1)?.let { return it }
        }
        return null
    }
}
