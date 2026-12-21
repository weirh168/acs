package com.wangzan101.mika.douyin

import android.content.Context
import android.content.Intent
import android.graphics.Rect
import android.view.accessibility.AccessibilityNodeInfo
import com.wangzan101.mika.cap.phone.a11y.ScreenAccessibility
import com.wangzan101.mika.cap.phone.a11y.ScreenGeo
import com.wangzan101.mika.task.ReminderLog
import kotlinx.coroutines.delay

/**
 * 发布后的核对:去抖音「我 → 作品」打开最新那条，读它的描述，和标题比对。
 *
 * 为什么不用接口核对:开放平台的作品列表只反映"通过 API 发的作品",App 里发的它看不到
 * (实测发完 /works 仍是 0)。只能回 App 里看。
 *
 * 跨机型要点:格子**优先按无障碍节点找**(以「作品」标签为锚点往下找一列宽的可点区域),
 * 节点一个都没有才退回比例;两种都按 ScreenGeo 的可用区算,换机型不会整体偏移。
 * 确认不了就返回 unknown,不硬说"看到了"。
 */
object DouyinPublishVerify {

    private const val DOUYIN_PKG = "com.ss.android.ugc.aweme"

    suspend fun verify(context: Context, title: String): String {
        val app = context.applicationContext
        fun log(line: String) = ReminderLog.append(app, "douyin verify: " + line)
        val a11y = ScreenAccessibility.instance.value ?: return "unknown"

        // 先确认抖音真的到前台;没到就别继续 —— 否则会在别的界面上截图、点击
        if (!DouyinNav.ensureForeground(a11y, app)) {
            return "抖音没能到前台,我停下没动(避免在别的界面上乱点)"
        }
        delay(1200)

        if (!DouyinNav.tapLabel(a11y, app, "我", 6_000)) {
            log("找不到「我」")
            return "unknown"
        }
        delay(2500)
        DouyinNav.tapLabel(a11y, app, "作品", 4_000)
        delay(2000)

        val geo = ScreenGeo.of(app)
        val nodeCells = DouyinGrid.cells(a11y, geo, limit = 9)
        val gridY = DouyinGrid.gridTopY(a11y, geo)
        val cells = if (nodeCells.isNotEmpty()) nodeCells
        else (0..2).map { DouyinGrid.ratioCell(geo, it, gridY) }
        log("grid via=" + (nodeCells.firstOrNull()?.via ?: com.wangzan101.mika.douyin.DouyinGrid.Via.Ratio) + " count=" + cells.size)

        var seen = ""
        for (cell in cells) {
            log("tap cell (" + cell.x + "," + cell.y + ") via=" + cell.via)
            runCatching { a11y.taps(0, cell.x.toFloat(), cell.y.toFloat(), 1, 60, 0) }
            delay(3200)
            val text = longestText(a11y)
            log("cell text=" + text.take(40))
            if (text.isNotBlank() && matchTitle(text, title)) {
                seen = text
                break
            }
            runCatching {
                a11y.performGlobalAction(android.accessibilityservice.AccessibilityService.GLOBAL_ACTION_BACK)
            }
            delay(1200)
        }
        // 别急着走：先把"这一屏到底有没有失败信号"读下来
        val texts = screenTexts(a11y)
        val candidates = if (seen.isBlank()) emptyList() else listOf(seen)
        val verdict = com.wangzan101.mika.core.macro.SideEffectGate.judge(
            com.wangzan101.mika.core.macro.SideEffectGate.Signals(
                expectedTarget = title,
                candidates = candidates,
                screenTexts = texts,
            ),
        )
        backHome(a11y)
        log("verdict=$verdict texts=" + texts.take(8).joinToString("、"))
        return when (verdict) {
            com.wangzan101.mika.core.macro.SideEffectGate.Verdict.DONE -> {
                log("matched=" + seen.take(40))
                "ok"
            }
            com.wangzan101.mika.core.macro.SideEffectGate.Verdict.PENDING ->
                "pending：还在审核/发布中，过一会儿再看"
            com.wangzan101.mika.core.macro.SideEffectGate.Verdict.FAILED ->
                "failed：看到失败信号（" + texts.filter { t ->
                    com.wangzan101.mika.core.macro.SideEffectGate.NEGATIVE.any { t.contains(it, true) }
                }.take(2).joinToString("、") + "）"
            com.wangzan101.mika.core.macro.SideEffectGate.Verdict.WRONG_TARGET ->
                "mismatch：作品列表里没有标题对得上的那条"
            com.wangzan101.mika.core.macro.SideEffectGate.Verdict.UNVERIFIED -> "unknown"
        }
    }

    /**
     * 标题匹配：归一化后要求**完整包含**。
     *
     * 以前是"两边各取前 6 个字互相包含"——两个不同作品的标题常常前 6 字一样
     * （都是「今天给大家分享」开头），等于没核验。副作用动作宁可判没匹配上，
     * 也不能把 A 作品当成 B 已发布。
     */
    private fun matchTitle(seen: String, title: String): Boolean {
        val a = normalize(seen)
        val b = normalize(title)
        if (a.isEmpty() || b.isEmpty()) return false
        return a.contains(b)
    }

    /** 收当前屏的短文字，交给 SideEffectGate 找否定/进行中/正面信号。 */
    private fun screenTexts(a11y: ScreenAccessibility, limit: Int = 40): List<String> {
        val root = runCatching { a11y.rootInActiveWindow }.getOrNull() ?: return emptyList()
        val out = LinkedHashSet<String>()
        fun walk(n: AccessibilityNodeInfo, depth: Int) {
            if (depth > 20 || out.size >= limit) return
            n.text?.toString()?.trim()?.takeIf { it.isNotEmpty() && it.length <= 20 }?.let { out += it }
            n.contentDescription?.toString()?.trim()?.takeIf { it.isNotEmpty() && it.length <= 20 }?.let { out += it }
            for (i in 0 until n.childCount) {
                runCatching { n.getChild(i) }.getOrNull()?.let { walk(it, depth + 1) }
            }
        }
        walk(root, 0)
        return out.toList()
    }

    private fun normalize(s: String) = s.replace(Regex("[\\s#，。,.!！?？:：;；\"'“”‘’…—]"), "")

    private fun longestText(a11y: ScreenAccessibility): String {
        val root = runCatching { a11y.rootInActiveWindow }.getOrNull() ?: return ""
        val texts = mutableListOf<String>()
        collectText(root, 0, texts)
        return texts.filter { it.length >= 4 && !it.startsWith("@") }.maxByOrNull { it.length }.orEmpty()
    }

    private fun collectText(node: AccessibilityNodeInfo, depth: Int, out: MutableList<String>) {
        if (depth > 40) return
        node.text?.toString()?.trim()?.takeIf { it.isNotEmpty() }?.let { out.add(it) }
        for (i in 0 until node.childCount) {
            val c = runCatching { node.getChild(i) }.getOrNull() ?: continue
            collectText(c, depth + 1, out)
        }
    }

    private suspend fun backHome(a11y: ScreenAccessibility) {
        repeat(2) {
            runCatching { a11y.performGlobalAction(android.accessibilityservice.AccessibilityService.GLOBAL_ACTION_BACK) }
            delay(600)
        }
    }

    private suspend fun tapText(a11y: ScreenAccessibility, text: String, timeoutMs: Long): Boolean {
        val deadline = System.currentTimeMillis() + timeoutMs
        while (System.currentTimeMillis() < deadline) {
            val node = ScreenGeo.findText(a11y, text)
            if (node != null) {
                val r = Rect()
                node.getBoundsInScreen(r)
                runCatching { a11y.taps(0, r.centerX().toFloat(), r.centerY().toFloat(), 1, 60, 0) }
                return true
            }
            delay(500)
        }
        return false
    }
}
