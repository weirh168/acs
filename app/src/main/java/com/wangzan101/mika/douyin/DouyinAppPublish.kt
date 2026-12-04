package com.wangzan101.mika.douyin

import android.content.Context
import android.os.Bundle
import android.view.accessibility.AccessibilityNodeInfo
import com.wangzan101.mika.cap.phone.a11y.ScreenAccessibility
import com.wangzan101.mika.task.ReminderLog
import kotlinx.coroutines.delay

/**
 * 在抖音 App 里把一条视频发布出去:分享 → 下一步 → 填标题 → 发作品。
 *
 * 入口与合规:抖音开放平台的投稿接口已下线(28001056),但"分享视频给抖音"是抖音自己支持的
 * 入口,所以用 ACTION_SEND 把视频交给抖音,后面在抖音自己的发布页上按**文字锚点**操作。
 *
 * 稳定性设计(每步先确认再动手,失败能回退):
 * 1. 每个动作前确认前台是抖音,否则不点;
 * 2. 只按文字找控件,不靠盲坐标;
 * 3. 锚点用"轮询等出现",不用固定 sleep;
 * 4. 分享后没进编辑页 → 退回再分享一次(只重试一次);
 * 5. 点「发作品」前三重确认:前台是抖音、按钮在、标题在;
 * 6. 任何失败都把抖音退回去,不留半截页面。
 */
object DouyinAppPublish {

    private const val DOUYIN_PKG = "com.ss.android.ugc.aweme"
    private const val STEP_TIMEOUT_MS = 20_000L

    suspend fun run(context: Context, videoPath: String, title: String, publish: Boolean): String {
        val app = context.applicationContext
        fun log(line: String) = ReminderLog.append(app, "douyin publish: " + line)
        val a11y = ScreenAccessibility.instance.value
        if (a11y == null) return "无障碍没连上,自动发布需要它来点按钮和填标题"

        val gate = DouyinPublishGuard.check(app)
        log("gate allowed=" + gate.allowed + " reason=" + gate.reason)
        if (!gate.allowed) return gate.reason

        DouyinPace.beforeStart()

        log("step0 clean state")
        leaveDouyin(a11y)

        log("step1 share path=" + videoPath)
        val shared = DouyinSharePublish.run(app, videoPath, title, autoPublish = false)
        if (!shared.startsWith("已经用")) {
            log("share failed: " + shared)
            return shared
        }

        var ok = awaitEditOrPublish(a11y)
        log("step2 first=" + ok.let { it.first } + " " + ok.second)
        if (!ok.first) {
            log("step2 retry share once")
            leaveDouyin(a11y)
            DouyinSharePublish.run(app, videoPath, title, autoPublish = false)
            ok = awaitEditOrPublish(a11y)
            log("step2 second=" + ok.first + " " + ok.second)
            if (!ok.first) {
                leaveDouyin(a11y)
                return "抖音没能进入发布流程(可能停在拍摄页或被弹窗挡住);视频已分享过去,你手动点一下继续即可"
            }
        }

        log("step3 wait publish page")
        val anchor = waitForAny(a11y, listOf("添加作品描述", "添加标题", "添加作品标题", "发作品"), STEP_TIMEOUT_MS)
        if (anchor == null) {
            leaveDouyin(a11y)
            return "没等到抖音的发布页(视频可能还在处理);稍等再试一次"
        }
        log("step3 anchor=" + anchor)

        if (title.isNotBlank()) {
            DouyinPace.beforeTap()
            val filled = setText(a11y, title)
            log("step4 setText=" + filled)
            DouyinPace.afterTyping()
            if (!filled) return "到了发布页但标题没填进去;视频已在页面上,标题需要你手动补"
            log("step4 titleVisible=" + (findText(a11y, title) != null))
        }

        if (!publish) {
            log("stop before publish (dry)")
            return "已经到抖音发布页,视频和标题(「" + title + "」)都填好了,**没有点发作品**。你确认后点红色「发作品」即可。"
        }

        DouyinPace.beforePublish()
        val pkgOk = currentPkg(a11y) == DOUYIN_PKG
        val btnOk = findText(a11y, "发作品") != null
        val titleOk = title.isBlank() || findText(a11y, title) != null
        log("step5 precheck pkg=" + pkgOk + " btn=" + btnOk + " title=" + titleOk)
        if (!pkgOk || !btnOk || !titleOk) {
            return "发布页状态不对(前台=" + pkgOk + " 按钮=" + btnOk + " 标题=" + titleOk + "),我没有点发布"
        }
        if (!tapText(a11y, "发作品", STEP_TIMEOUT_MS)) {
            return "到了发布页但没找到「发作品」按钮;标题已填好,需要你手动点发布"
        }

        var left = false
        var waited = 0
        while (!left && waited < 12_000) {
            delay(500)
            waited += 500
            if (currentPkg(a11y) == DOUYIN_PKG && findText(a11y, "发作品") == null) left = true
        }
        log("step6 left=" + left + " afterMs=" + waited)
        if (!left) {
            DouyinPublishLog.append(app, title, "", videoPath, "未确认", "点了发作品但页面没变化")
            return "点了「发作品」但页面没变化,可能还在处理或弹了提示;请看一眼抖音,别重复点。"
        }
        DouyinPublishLog.append(app, title, "", videoPath, "已提交")
        return "已点「发作品」并离开了发布页,按抖音流程这次投稿已提交(还要过审)。台账已记;" +
            "要确认作品真出现在主页,让我「核对一下发布」即可。"
    }

    /** 等编辑页或发布页;看到「下一步」就点掉。返回(是否成功, 过程说明)。 */
    private suspend fun awaitEditOrPublish(a11y: ScreenAccessibility): Pair<Boolean, String> {
        DouyinPace.betweenSteps()
        val deadline = System.currentTimeMillis() + STEP_TIMEOUT_MS
        var note = "等待编辑页"
        while (System.currentTimeMillis() < deadline) {
            if (currentPkg(a11y) != DOUYIN_PKG) {
                delay(600)
                continue
            }
            if (findText(a11y, "发作品") != null) return Pair(true, "已在发布页")
            val next = findText(a11y, "下一步")
            if (next != null) {
                DouyinPace.beforeTap()
                val r = android.graphics.Rect()
                next.getBoundsInScreen(r)
                runCatching { a11y.taps(0, r.centerX().toFloat(), r.centerY().toFloat(), 1, 60, 0) }
                note = "点了下一步(" + r.centerX() + "," + r.centerY() + ")"
                var w = 0
                while (w < 8_000) {
                    delay(500)
                    w += 500
                    if (findText(a11y, "发作品") != null ||
                        findText(a11y, "添加作品描述") != null ||
                        findText(a11y, "添加标题") != null
                    ) {
                        return Pair(true, note + " → 发布页")
                    }
                }
                return Pair(false, note + " 但没等到发布页")
            }
            delay(600)
        }
        return Pair(false, note + " 超时")
    }

    /** 把抖音退回干净状态:最多按 3 次返回,离开就停。 */
    private suspend fun leaveDouyin(a11y: ScreenAccessibility) {
        repeat(3) {
            if (currentPkg(a11y) != DOUYIN_PKG) return
            runCatching { a11y.performGlobalAction(android.accessibilityservice.AccessibilityService.GLOBAL_ACTION_BACK) }
            delay(900)
        }
    }

    private fun currentPkg(a11y: ScreenAccessibility): String? =
        runCatching { a11y.rootInActiveWindow?.packageName?.toString() }.getOrNull()

    private suspend fun tapText(a11y: ScreenAccessibility, text: String, timeoutMs: Long): Boolean {
        val deadline = System.currentTimeMillis() + timeoutMs
        while (System.currentTimeMillis() < deadline) {
            val node = findText(a11y, text)
            if (node != null) {
                val r = android.graphics.Rect()
                node.getBoundsInScreen(r)
                runCatching { a11y.taps(0, r.centerX().toFloat(), r.centerY().toFloat(), 1, 60, 0) }
                return true
            }
            delay(500)
        }
        return false
    }

    private suspend fun waitForAny(a11y: ScreenAccessibility, texts: List<String>, timeoutMs: Long): String? {
        val deadline = System.currentTimeMillis() + timeoutMs
        while (System.currentTimeMillis() < deadline) {
            if (currentPkg(a11y) == DOUYIN_PKG) {
                for (t in texts) if (findText(a11y, t) != null) return t
            }
            delay(500)
        }
        return null
    }

    private fun findText(a11y: ScreenAccessibility, text: String): AccessibilityNodeInfo? {
        val root = runCatching { a11y.rootInActiveWindow }.getOrNull() ?: return null
        return search(root, text, 0)
    }

    private fun search(node: AccessibilityNodeInfo, text: String, depth: Int): AccessibilityNodeInfo? {
        if (depth > 40) return null
        val t = node.text?.toString()?.trim().orEmpty()
        val d = node.contentDescription?.toString()?.trim().orEmpty()
        if (t == text || d == text) return node
        for (i in 0 until node.childCount) {
            val c = runCatching { node.getChild(i) }.getOrNull() ?: continue
            search(c, text, depth + 1)?.let { return it }
        }
        return null
    }

    /** 填标题:先找可编辑节点直接 SET_TEXT(能输中文),失败再点一下输入区重试。 */
    private suspend fun setText(a11y: ScreenAccessibility, text: String): Boolean {
        repeat(3) {
            val root = runCatching { a11y.rootInActiveWindow }.getOrNull() ?: return@repeat
            val edit = findEditable(root, 0)
            if (edit != null) {
                val args = Bundle().apply {
                    putCharSequence(AccessibilityNodeInfo.ACTION_ARGUMENT_SET_TEXT_CHARSEQUENCE, text)
                }
                val done = runCatching {
                    edit.performAction(AccessibilityNodeInfo.ACTION_SET_TEXT, args)
                }.getOrDefault(false)
                if (done) return true
                val r = android.graphics.Rect()
                edit.getBoundsInScreen(r)
                runCatching { a11y.taps(0, r.centerX().toFloat(), r.centerY().toFloat(), 1, 60, 0) }
                delay(600)
                val again = runCatching { a11y.rootInActiveWindow }.getOrNull()?.let { findEditable(it, 0) }
                if (again != null) {
                    val done2 = runCatching {
                        again.performAction(AccessibilityNodeInfo.ACTION_SET_TEXT, args)
                    }.getOrDefault(false)
                    if (done2) return true
                }
            }
            delay(800)
        }
        return false
    }

    private fun findEditable(node: AccessibilityNodeInfo, depth: Int): AccessibilityNodeInfo? {
        if (depth > 40) return null
        val cls = node.className?.toString().orEmpty()
        if (node.isEditable && node.isVisibleToUser) return node
        if (cls.contains("EditText") && node.isVisibleToUser) return node
        for (i in 0 until node.childCount) {
            val c = runCatching { node.getChild(i) }.getOrNull() ?: continue
            findEditable(c, depth + 1)?.let { return it }
        }
        return null
    }
}
