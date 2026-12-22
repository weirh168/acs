package com.wangzan101.mika.macro

import android.content.Context
import android.view.accessibility.AccessibilityNodeInfo
import com.wangzan101.mika.cap.phone.a11y.ScreenAccessibility
import com.wangzan101.mika.core.macro.SideEffectGate
import com.wangzan101.mika.task.ReminderLog
import kotlinx.coroutines.delay

/**
 * 发短信演练：验证「有副作用的动作」的判据真的能落地。
 *
 * 为什么用短信而不是微信：微信 8.0.80 不吐无障碍树（实测 dump 只有 381 字节），
 * 按名字找控件在它那行不通；短信 App 的树是完整的（60 KB 节点），
 * 所以拿它来验判据，验的是**同一条逻辑**，不是另一套。
 *
 * ## 三道保险，任一不满足就不发
 *
 * 1. 必须已经在写信页（前台是短信 App 且有收件人）
 * 2. 收件人必须等于调用方给的号码（防发错人）
 * 3. 正文必须等于调用方给的文字（防发错内容）
 *
 * 发完把屏上文字交给 [SideEffectGate] 判：会话名要对得上、要有落地信号、
 * 不能有失败信号。判不出来就说"没确认"，绝不默认成功。
 */
internal object SmsSendDrill {

    private const val TAG = "MIKA-MACRO"
    private val PKGS = listOf("com.hihonor.mms", "com.huawei.mms", "com.huawei.android.mms", "com.android.mms")

    private fun smsPackage(context: Context): String = PKGS.firstOrNull { pkg ->
        runCatching { context.packageManager.getPackageInfo(pkg, 0) }.isSuccess
    } ?: PKGS.first()

    suspend fun run(context: Context, to: String, expect: String): String {
        fun log(line: String) = ReminderLog.append(context, "smssend: $line")
        if (to.isBlank() || expect.isBlank()) return "缺少号码或正文，不动作"
        val pkg = smsPackage(context)

        val svc = ScreenAccessibility.instance.value ?: return "无障碍没连上"

        // 不自己拉 App：后台启动会被系统拦（实测拉起来的是权限框），
        // 所以要求调用方先把写信页打开。
        val entry = guard(svc, pkg, "进入写信页")
        if (!entry.canAct) {
            log("前台校验没过：${entry.reason()}")
            return entry.reason()
        }

        // 保险 1：收件人对不对。
        // 不依赖「收件人：」前缀（实测那个 desc 会随版本/语言变），
        // 直接扫全树找"含目标号码数字"的那一行，命中才算对。
        val wantDigits = to.filter { it.isDigit() }
        if (wantDigits.isEmpty()) return "号码里没有数字，不动作"
        val recipient = findContaining(svc, wantDigits)
        if (recipient == null) {
            log("屏幕上找不到号码 $wantDigits —— texts=" + screenTexts(svc).take(10).joinToString("、"))
            return "屏幕上找不到收件人号码，没发"
        }

        // 正文：不用 SENDTO 的 sms_body（那条路在这台 ROM 上会自己发一次，
        // 我们再点一次就变成两条）。这里留空进来，正文由我们自己填，填完读回确认。
        var body = findBody(svc).orEmpty()
        if (body.trim() != expect.trim()) {
            val box = findBodyNode(svc)
            if (box == null) {
                log("找不到正文输入框")
                return "找不到正文输入框，没发"
            }
            if (!guard(svc, pkg, "填正文").canAct) return guard(svc, pkg, "填正文").reason()
            val typed = runCatching {
                val args = android.os.Bundle().apply {
                    putCharSequence(AccessibilityNodeInfo.ACTION_ARGUMENT_SET_TEXT_CHARSEQUENCE, expect)
                }
                box.performAction(AccessibilityNodeInfo.ACTION_SET_TEXT, args)
            }.getOrDefault(false)
            kotlinx.coroutines.delay(500)
            body = findBody(svc).orEmpty()
            if (!typed || body.trim() != expect.trim()) {
                log("正文没填进去：typed=$typed got=${body.take(20)}")
                return "正文没填进去（读回「${body.take(20)}」），没发"
            }
        }

        // 保险 3：找到发送按钮才发（它没有 text，只有 contentDescription「使用卡 1 发送」）
        val send = findSend(svc)
        if (send == null) {
            log("找不到发送按钮，停")
            return "找不到发送按钮，已停（没发出去）"
        }
        // 只点一次、只用一个事件。
        // 教训：之前"ACTION_CLICK 失败→点父容器→再点坐标"这套重试链，
        // 在这颗 Button 上产生了重复发送（实测同一条消息出现两次）。
        // 发给别人时重复就是事故，所以这里退化成"一次坐标点击"，宁可不动手也不重复。
        if (!guard(svc, pkg, "点发送").canAct) return guard(svc, pkg, "点发送").reason()
        // 点"真正可点的那个"：这颗 Button 自己 clickable=false，
        // 实测直接点它会点空（消息留在输入框里），要点它的父容器。
        // 用节点自己的 bounds（父容器是整条输入栏，中心点会落到别处——实测点到 915,1577 点空了）
        val target = send
        val rect = android.graphics.Rect()
        target.getBoundsInScreen(rect)
        if (rect.width() <= 0 || rect.height() <= 0) return "发送按钮没有位置，已停"
        kotlinx.coroutines.runBlocking {
            svc.taps(0, rect.centerX().toFloat(), rect.centerY().toFloat(), 1, 80, 0)
        }
        log("已点发送（单次，坐标 ${rect.centerX()},${rect.centerY()}），等落地")
        delay(3500)

        // 判定：交给你 SideEffectGate。
        // 但先等一会儿——刚点完消息还在发，立刻读会读成"没有证据"（实测误判过一次）。
        var texts = screenTexts(svc)
        var verdict = SideEffectGate.judge(
            SideEffectGate.Signals(
                expectedTarget = recipient,
                candidates = listOf(recipient),
                screenTexts = texts,
            ),
        )
        repeat(5) {
            if (verdict == SideEffectGate.Verdict.DONE) return@repeat
            // 判定期间也要盯着前台：被切走了就别再读，直接判没确认
            val g = guard(svc, pkg, "等结果")
            if (!g.canAct) {
                log("判定时前台变了：${g.reason()}")
                return@repeat
            }
            delay(1000)
            texts = screenTexts(svc)
            verdict = SideEffectGate.judge(
                SideEffectGate.Signals(
                    expectedTarget = recipient,
                    candidates = listOf(recipient),
                    screenTexts = texts,
                ),
            )
        }
        val line = "verdict=$verdict texts=" + texts.take(10).joinToString("、")
        log(line)
        android.util.Log.i(TAG, "smssend: $line")
        if (verdict != SideEffectGate.Verdict.DONE) {
            MacroFailureLog.record(
                context = context,
                macroId = "smssend",
                macroName = recipient,
                packageName = pkg,
                step = null,
                kind = "sideeffect",
                expected = recipient,
                seen = texts.take(10).joinToString("、"),
                note = SideEffectGate.describe(verdict),
            )
        }
        return "${SideEffectGate.describe(verdict)}（$verdict）"
    }

    /** 动手前问一句：前台还是短信 App 吗？（系统弹窗也算不是） */
    private fun guard(
        svc: ScreenAccessibility,
        pkg: String,
        step: String,
    ): com.wangzan101.mika.core.macro.ForegroundGuard.Check {
        val front = svc.rootInActiveWindow?.packageName?.toString()
        val c = com.wangzan101.mika.core.macro.ForegroundGuard.check(pkg, front)
        if (com.wangzan101.mika.core.macro.ForegroundGuard.isSystemOverlay(front) && c.canAct) {
            // 理论上不会同时成立；真出现就按"不是目标"处理
            return com.wangzan101.mika.core.macro.ForegroundGuard.Check(
                com.wangzan101.mika.core.macro.ForegroundGuard.Verdict.WrongApp, front, pkg,
            )
        }
        return c
    }

    // ------------------------------------------------------------------ 找

    /** 全树扫"含指定数字串"的文本或描述，返回那一行原文。 */
    private fun findContaining(svc: ScreenAccessibility, digits: String): String? {
        val root = runCatching { svc.rootInActiveWindow }.getOrNull() ?: return null
        var found: String? = null
        fun walk(n: AccessibilityNodeInfo, depth: Int) {
            if (found != null || depth > 25) return
            val t = n.text?.toString()
            val d = n.contentDescription?.toString()
            for (cand in listOfNotNull(t, d)) {
                val ds = cand.filter { it.isDigit() }
                if (ds.contains(digits)) {
                    found = cand.trim()
                    return
                }
            }
            for (i in 0 until n.childCount) {
                runCatching { n.getChild(i) }.getOrNull()?.let { walk(it, depth + 1) }
            }
        }
        walk(root, 0)
        return found
    }

    /** 收件人：contentDescription 形如 收件人："185 7745 8585"（旧版解析，保留备用）。 */
    private fun findRecipient(svc: ScreenAccessibility): String? {
        val root = runCatching { svc.rootInActiveWindow }.getOrNull() ?: return null
        var found: String? = null
        fun walk(n: AccessibilityNodeInfo, depth: Int) {
            if (found != null || depth > 25) return
            val d = n.contentDescription?.toString().orEmpty()
            if (d.contains("收件人")) {
                found = d.substringAfter("收件人").trim().trim('：', ':', '"', '“', '”', '\u200f')
                return
            }
            for (i in 0 until n.childCount) {
                runCatching { n.getChild(i) }.getOrNull()?.let { walk(it, depth + 1) }
            }
        }
        walk(root, 0)
        return found
    }

    /** 正文输入框节点本身（用来 SET_TEXT）。 */
    private fun findBodyNode(svc: ScreenAccessibility): AccessibilityNodeInfo? {
        val root = runCatching { svc.rootInActiveWindow }.getOrNull() ?: return null
        var hit: AccessibilityNodeInfo? = null
        fun walk(n: AccessibilityNodeInfo, depth: Int) {
            if (hit != null || depth > 25) return
            if (n.className?.toString()?.contains("EditText") == true &&
                n.contentDescription?.toString()?.contains("收件人") != true &&
                n.isVisibleToUser
            ) {
                hit = n
                return
            }
            for (i in 0 until n.childCount) {
                runCatching { n.getChild(i) }.getOrNull()?.let { walk(it, depth + 1) }
            }
        }
        walk(root, 0)
        return hit
    }

    /** 正文：唯一那个非空的 EditText（收件人框是空的）。 */
    private fun findBody(svc: ScreenAccessibility): String? {
        val root = runCatching { svc.rootInActiveWindow }.getOrNull() ?: return null
        var found: String? = null
        fun walk(n: AccessibilityNodeInfo, depth: Int) {
            if (found != null || depth > 25) return
            if (n.className?.toString()?.contains("EditText") == true) {
                val t = n.text?.toString().orEmpty()
                if (t.isNotBlank() && n.contentDescription?.toString()?.contains("收件人") != true) {
                    found = t
                    return
                }
            }
            for (i in 0 until n.childCount) {
                runCatching { n.getChild(i) }.getOrNull()?.let { walk(it, depth + 1) }
            }
        }
        walk(root, 0)
        return found
    }

    /**
     * 发送按钮：class=Button 且 contentDescription 里带「发送」。
     *
     * **坑**：输入法键盘上也有一个「发送」键（实测 desc 也叫发送，位置在 y≈1580）。
     * 之前取第一个命中的就是这个键——点下去等于按了软键盘的发送，什么也不会发生。
     * 所以这里把所有候选都收上来，取**最靠下、且在底部输入栏里的那个**。
     */
    private fun findSend(svc: ScreenAccessibility): AccessibilityNodeInfo? {
        val root = runCatching { svc.rootInActiveWindow }.getOrNull() ?: return null
        val hits = ArrayList<Pair<AccessibilityNodeInfo, Int>>()
        fun walk(n: AccessibilityNodeInfo, depth: Int) {
            if (depth > 25) return
            val d = n.contentDescription?.toString().orEmpty()
            if (d.contains("发送") && n.isVisibleToUser) {
                val r = android.graphics.Rect()
                n.getBoundsInScreen(r)
                if (r.height() > 0) hits += n to r.bottom
            }
            for (i in 0 until n.childCount) {
                runCatching { n.getChild(i) }.getOrNull()?.let { walk(it, depth + 1) }
            }
        }
        walk(root, 0)
        if (hits.isEmpty()) return null
        // 优先"使用卡 N 发送"（应用自己的按钮），否则取最靠下的
        val byDesc = hits.filter { (node, _) ->
            node.contentDescription?.toString()?.contains("卡") == true
        }
        val pool = byDesc.ifEmpty { hits }
        return pool.maxByOrNull { it.second }?.first
    }

    private fun click(svc: ScreenAccessibility, node: AccessibilityNodeInfo): Boolean {
        if (runCatching { node.performAction(AccessibilityNodeInfo.ACTION_CLICK) }.getOrDefault(false)) return true
        // 有的按钮自己不接 ACTION_CLICK，点父容器或坐标
        var p: AccessibilityNodeInfo? = node.parent
        repeat(3) {
            val cur = p ?: return@repeat
            if (runCatching { cur.performAction(AccessibilityNodeInfo.ACTION_CLICK) }.getOrDefault(false)) return true
            p = cur.parent
        }
        val rect = android.graphics.Rect()
        node.getBoundsInScreen(rect)
        if (rect.width() <= 0 || rect.height() <= 0) return false
        return runCatching {
            kotlinx.coroutines.runBlocking {
                svc.taps(0, rect.centerX().toFloat(), rect.centerY().toFloat(), 1, 80, 0)
            }
        }.getOrDefault(false)
    }

    private fun screenTexts(svc: ScreenAccessibility, limit: Int = 30): List<String> {
        val root = runCatching { svc.rootInActiveWindow }.getOrNull() ?: return emptyList()
        val out = LinkedHashSet<String>()
        fun walk(n: AccessibilityNodeInfo, depth: Int) {
            if (depth > 20 || out.size >= limit) return
            n.text?.toString()?.trim()?.takeIf { it.isNotEmpty() && it.length <= 24 }?.let { out += it }
            n.contentDescription?.toString()?.trim()?.takeIf { it.isNotEmpty() && it.length <= 24 }?.let { out += it }
            for (i in 0 until n.childCount) {
                runCatching { n.getChild(i) }.getOrNull()?.let { walk(it, depth + 1) }
            }
        }
        walk(root, 0)
        return out.toList()
    }
}
