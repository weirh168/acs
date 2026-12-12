package com.wangzan101.mika.wechat

import android.content.Context
import android.content.Intent
import android.os.Bundle
import android.view.accessibility.AccessibilityNodeInfo
import com.wangzan101.mika.cap.phone.a11y.ScreenAccessibility
import com.wangzan101.mika.core.macro.SideEffectGate
import com.wangzan101.mika.task.ReminderLog
import kotlinx.coroutines.delay

/**
 * 发消息演练：**只发到「文件传输助手」**（等于发给自己），不碰任何联系人和群。
 *
 * ## ⚠️ 实测结论（2026-12-12，微信 8.0.80 / FNE-AN00）
 *
 * 这台机器上的微信**不吐无障碍树**：列表页、搜索页、会话页 `uiautomator dump`
 * 都只有 381 字节（一个空节点），连试三次一样。也就是说按名字找控件这条路
 * 在微信里根本不成立——不是本文件的 bug，是微信自己把树藏了。
 *
 * 因此本演练在本机**跑不通**，代码先留着：换一版微信、或用能读树的应用时可用。
 * 别为了"能跑"退回按坐标盲点：盲点在没有判据的情况下发错人，比不发更糟。
 *
 * ## 为什么要有这个演练
 *
 * 发消息是典型的有副作用动作：发错人、发失败、还在发，三种都可能。
 * 但真拿联系人试又不合适，所以把目标写死成文件传输助手——副作用可控，
 * 判据（[SideEffectGate]）却是真的：会话名要对得上、要有落地信号、不能有失败信号。
 *
 * ## 三步，每步都要能说不
 *
 * 1. 进会话：找不到「文件传输助手」就**直接停**，绝不盲点（点错就是发错人）
 * 2. 填字：只有找到输入框才填，填完再确认文字真的进去了
 * 3. 发送 + 判定：点完等一会儿收屏文字，交给 [SideEffectGate]，
 *    判不出来就老老实实说"没确认"，而不是默认成功
 */
internal object WeChatSendDrill {

    private const val TAG = "MIKA-MACRO"
    private const val PKG = "com.tencent.mm"

    /** 演练目标写死：文件传输助手 = 发给自己。 */
    private const val TARGET = "文件传输助手"

    suspend fun run(context: Context, text: String): String {
        fun log(line: String) = ReminderLog.append(context, "wechatsend: $line")
        if (text.isBlank()) return "没内容可发"

        val svc = ScreenAccessibility.instance.value ?: return "无障碍没连上，没法演练"

        // 只在微信已经在前台时才动手。
        // 为什么不再调 startActivity：后台启动会被系统拦下，实际弹的是
        // com.hihonor.android.internal.app 的权限框，随后读屏读到的是那个框，
        // 于是一路对着对话框找「文件传输助手」——比停手更危险。
        val front = svc.rootInActiveWindow?.packageName?.toString()
        val g = com.wangzan101.mika.core.macro.ForegroundGuard.check(PKG, front)
        log("前台=${front.orEmpty()}")
        if (!g.canAct) return g.reason().ifEmpty { "微信不在前台：先把「$TARGET」打开，我再发" }

        // 1) 进会话：找不到就用搜索框"打字找"（adb 打不了中文，这里走 ACTION_SET_TEXT）
        var chat = findByLabel(svc, TARGET)
        if (chat == null) {
            val box0 = findEditable(svc)
            if (box0 != null) {
                log("用搜索找「$TARGET」")
                setText(box0, TARGET)
                delay(2000)
                chat = findByLabel(svc, TARGET)
            }
        }
        if (chat == null) {
            log("找不到「$TARGET」，停")
            return "找不到「$TARGET」：不敢盲点，已停"
        }
        click(svc, chat)
        delay(1800)

        // 点完之后必须确认"真的进了这个会话"——否则可能点开的是搜索结果里的别的东西
        if (findByLabel(svc, TARGET) == null) {
            log("点开之后没看到会话标题「$TARGET」，停")
            return "点开之后没到「$TARGET」这个会话，已停（没发）"
        }

        // 2) 填字：先确认输入框在，再填，再确认真的填进去了
        if (!com.wangzan101.mika.core.macro.ForegroundGuard.check(PKG, svc.rootInActiveWindow?.packageName?.toString()).canAct) {
            return "填字前前台变了，已停手"
        }
        val box = findEditable(svc)
        if (box == null) {
            log("找不到输入框，停")
            return "找不到输入框，已停"
        }
        val ok = setText(box, text)
        delay(600)
        val typed = findEditable(svc)?.text?.toString().orEmpty()
        if (!ok || typed != text) {
            log("字没进去：ok=$ok typed=${typed.take(20)}")
            return "字没填进去（读回是「${typed.take(20)}」），没发送"
        }

        // 3) 发送
        if (!com.wangzan101.mika.core.macro.ForegroundGuard.check(PKG, svc.rootInActiveWindow?.packageName?.toString()).canAct) {
            return "点发送前前台变了，已停手"
        }
        val send = findByLabel(svc, "发送")
        if (send == null) {
            log("找不到发送按钮，停")
            return "找不到「发送」按钮，已停（没发出去）"
        }
        click(svc, send)
        delay(2000)

        // 4) 判定：交给你 SideEffectGate，不自己拍脑袋
        val texts = screenTexts(svc)
        val verdict = SideEffectGate.judge(
            SideEffectGate.Signals(
                expectedTarget = TARGET,
                candidates = listOfNotNull(findByLabel(svc, TARGET)?.let { TARGET }),
                screenTexts = texts,
            ),
        )
        val line = "verdict=$verdict texts=" + texts.take(8).joinToString("、")
        log(line)
        android.util.Log.i(TAG, "wechatsend: $line")
        if (verdict != SideEffectGate.Verdict.DONE) {
            com.wangzan101.mika.macro.MacroFailureLog.record(
                context = context,
                macroId = "wechatsend",
                macroName = TARGET,
                packageName = PKG,
                step = null,
                kind = "sideeffect",
                expected = TARGET,
                seen = texts.take(8).joinToString("、"),
                note = SideEffectGate.describe(verdict),
            )
        }
        return "${SideEffectGate.describe(verdict)}（$verdict）"
    }

    // ------------------------------------------------------------------ 找与点

    private fun findByLabel(svc: ScreenAccessibility, label: String): AccessibilityNodeInfo? {
        val root = runCatching { svc.rootInActiveWindow }.getOrNull() ?: return null
        var hit: AccessibilityNodeInfo? = null
        fun walk(n: AccessibilityNodeInfo, depth: Int) {
            if (hit != null || depth > 25) return
            val t = n.text?.toString()?.trim()
            val d = n.contentDescription?.toString()?.trim()
            if ((t == label || d == label) && n.isVisibleToUser) {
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

    private fun findEditable(svc: ScreenAccessibility): AccessibilityNodeInfo? {
        val root = runCatching { svc.rootInActiveWindow }.getOrNull() ?: return null
        var hit: AccessibilityNodeInfo? = null
        fun walk(n: AccessibilityNodeInfo, depth: Int) {
            if (hit != null || depth > 25) return
            if (n.isEditable && n.isVisibleToUser) {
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

    private fun click(svc: ScreenAccessibility, node: AccessibilityNodeInfo): Boolean {
        val direct = runCatching {
            node.performAction(AccessibilityNodeInfo.ACTION_CLICK)
        }.getOrDefault(false)
        if (direct) return true
        // 有的控件不认 ACTION_CLICK，退回到按坐标点
        val rect = android.graphics.Rect()
        node.getBoundsInScreen(rect)
        if (rect.width() <= 0 || rect.height() <= 0) return false
        return runCatching {
            kotlinx.coroutines.runBlocking {
                svc.taps(0, rect.centerX().toFloat(), rect.centerY().toFloat(), 1, 60, 0)
            }
        }.getOrDefault(false)
    }

    private fun setText(node: AccessibilityNodeInfo, text: String): Boolean = runCatching {
        val args = Bundle().apply {
            putCharSequence(AccessibilityNodeInfo.ACTION_ARGUMENT_SET_TEXT_CHARSEQUENCE, text)
        }
        node.performAction(AccessibilityNodeInfo.ACTION_SET_TEXT, args)
    }.getOrDefault(false)

    private fun screenTexts(svc: ScreenAccessibility, limit: Int = 30): List<String> {
        val root = runCatching { svc.rootInActiveWindow }.getOrNull() ?: return emptyList()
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
}
