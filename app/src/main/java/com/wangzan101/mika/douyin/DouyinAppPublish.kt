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
 * 为什么是这条路:抖音开放平台的投稿接口已下线(error_code 28001056,2026-12-04 实测,
 * CLI 1.0.10 直接把 video publish/upload 删了)。而"把视频分享给抖音"是抖音自己支持的入口,
 * 所以入口合规;后面几步是在抖音自己的发布页上按文字锚点操作,不用坐标猜,也不依赖已下线接口。
 *
 * 稳定性做法:
 * - 每一步都用**文字**找控件(下一步 / 添加标题 / 发作品),找不到就等,超时才报失败;
 * - 填标题优先用无障碍的 SET_TEXT(能输入中文),失败再退回"点一下输入框"再填;
 * - 只在确认到了发布页之后才会去点「发作品」,不会在别的界面乱点。
 */
object DouyinAppPublish {

    private const val DOUYIN_PKG = "com.ss.android.ugc.aweme"
    private const val STEP_TIMEOUT_MS = 20_000L

    /**
     * @param publish true = 最后真的点「发作品」;false = 只填好标题停在发布页(人自己点)。
     */
    suspend fun run(context: Context, videoPath: String, title: String, publish: Boolean): String {
        val app = context.applicationContext
        fun log(line: String) = ReminderLog.append(app, "douyin publish: " + line)
        val a11y = ScreenAccessibility.instance.value
        if (a11y == null) return "无障碍没连上,自动发布需要它来点按钮和填标题"

        // 0) 频率闸:一天不超过几条、两条之间要隔多久,先按台账判断
        val gate = DouyinPublishGuard.check(app)
        log("gate allowed=" + gate.allowed + " reason=" + gate.reason)
        if (!gate.allowed) return gate.reason

        // 0.1) 像人一样先"想一下"再动手
        DouyinPace.beforeStart()

        // 0.2) 先把抖音退回干净状态:上一轮可能停在发布页/编辑页,会让这次分享落错地方
        log("step0 leave douyin if open")
        repeat(3) {
            val pkg = runCatching { a11y.rootInActiveWindow?.packageName?.toString() }.getOrNull()
            if (pkg == DOUYIN_PKG) {
                runCatching { a11y.performGlobalAction(android.accessibilityservice.AccessibilityService.GLOBAL_ACTION_BACK) }
                delay(900)
            }
        }

        // 1) 用系统分享把视频交给抖音(入口合规)
        log("step1 share path=" + videoPath)
        val shared = DouyinSharePublish.run(app, videoPath, title, autoPublish = false)
        if (shared.contains("失败") || shared.contains("读不到") || shared.contains("拿不到") || shared.contains("没装")) {
            log("share failed: " + shared)
            return shared
        }

        // 2) 编辑页:点「下一步」;有的版本分享后直接进发布页
        DouyinPace.betweenSteps()
        log("step2 wait 下一步")
        var advanced = tapText(a11y, "下一步", 12_000)
        if (!advanced) advanced = findText(a11y, "发作品", 0) != null
        if (!advanced) {
            // 分享可能落在"拍摄"页(上一次停在发布页时常见):退回去再分享一次
            log("step2 not advanced, retry share")
            repeat(2) {
                runCatching { a11y.performGlobalAction(android.accessibilityservice.AccessibilityService.GLOBAL_ACTION_BACK) }
                delay(700)
            }
            DouyinSharePublish.run(app, videoPath, title, autoPublish = false)
            advanced = tapText(a11y, "下一步", 12_000) || findText(a11y, "发作品", 0) != null
        }
        if (!advanced) {
            log("没找到 下一步,也没在发布页")
            return "抖音开了但没进到发布流程(可能停在拍摄页);视频已分享过去,你手动点一下继续即可"
        }

        // 3) 发布页:等「添加作品描述/添加标题」出现
        DouyinPace.betweenSteps()
        log("step3 wait 发布页")
        val inputAnchor = waitForAny(a11y, listOf("添加作品描述", "添加标题", "添加作品标题"), STEP_TIMEOUT_MS)
        if (inputAnchor == null) {
            log("没等到发布页")
            return "没等到抖音的发布页(可能还在处理视频);稍等再试一次"
        }

        // 4) 填标题(填完像人一样停一下再看)
        DouyinPace.beforeTap()
        if (title.isNotBlank()) {
            val ok = setText(a11y, title)
            log("step4 setText ok=" + ok + " text=" + title.take(40))
            if (!ok) return "到了发布页但标题没填进去;视频已在页面上,标题需要你手动补"
            DouyinPace.afterTyping()
        }

        if (!publish) {
            log("stop before publish (dry)")
            return "已经到抖音发布页,视频和标题(「" + title + "」)都填好了,**没有点发作品**。你确认后点红色「发作品」即可。"
        }

        // 5) 点「发作品」,点之前再停一下(最后一次确认)
        DouyinPace.beforePublish()
        log("step5 tap 发作品")
        if (!tapText(a11y, "发作品", STEP_TIMEOUT_MS)) {
            return "到了发布页但没找到「发作品」按钮;标题已填好,需要你手动点发布"
        }

        // 6) 等界面离开发布页,给个结论
        var left = false
        repeat(20) {
            delay(500)
            val pkg = runCatching { a11y.rootInActiveWindow?.packageName?.toString() }.getOrNull()
            val hasPublish = findText(a11y, "发作品", 1) != null
            if (pkg == DOUYIN_PKG && !hasPublish) left = true
        }
        log("step6 left=" + left)
        if (!left) {
            DouyinPublishLog.append(app, title, "", videoPath, "未确认", "点了发作品但页面没变化")
            return "点了「发作品」但页面没变化,可能还在处理或弹了提示;请看一眼抖音,别重复点。"
        }
        // 记台账。注意:不在这里谎称"已上架" —— App 里的回看核对靠坐标,不同版本会点歪,
        // 只确认到"点了发作品且离开发布页"这一层;要确认作品真出现,另行调 douyin_verify_publish。
        DouyinPublishLog.append(app, title, "", videoPath, "已提交")
        return "已点「发作品」并离开了发布页,按抖音的流程这次投稿已经提交(还要过审)。台账已记;" +
            "要确认作品真的出现在你的主页,让我「核对一下发布」即可。"
    }

    // ---- 无障碍小工具 ----

    /** 找文字完全一致的可见节点并点它;找不到返回 false。 */
    private suspend fun tapText(a11y: ScreenAccessibility, text: String, timeoutMs: Long): Boolean {
        val deadline = System.currentTimeMillis() + timeoutMs
        while (System.currentTimeMillis() < deadline) {
            val node = findText(a11y, text, 0)
            if (node != null) {
                val r = android.graphics.Rect()
                node.getBoundsInScreen(r)
                runCatching {
                    a11y.taps(0, r.centerX().toFloat(), r.centerY().toFloat(), 1, 60, 0)
                }
                return true
            }
            delay(500)
        }
        return false
    }

    /** 等到任意一个锚点文字出现。 */
    private suspend fun waitForAny(a11y: ScreenAccessibility, texts: List<String>, timeoutMs: Long): String? {
        val deadline = System.currentTimeMillis() + timeoutMs
        while (System.currentTimeMillis() < deadline) {
            for (t in texts) if (findText(a11y, t, 0) != null) return t
            delay(500)
        }
        return null
    }

    /** 在当前窗口里按文字找节点(深度不限),返回首个可见匹配。 */
    private fun findText(a11y: ScreenAccessibility, text: String, unused: Int): AccessibilityNodeInfo? {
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

    /** 填标题:先找可编辑节点直接 SET_TEXT,失败再点一下输入区再试。 */
    private suspend fun setText(a11y: ScreenAccessibility, text: String): Boolean {
        repeat(3) { attempt ->
            val root = runCatching { a11y.rootInActiveWindow }.getOrNull() ?: return@repeat
            val edit = findEditable(root, 0)
            if (edit != null) {
                val args = Bundle().apply {
                    putCharSequence(AccessibilityNodeInfo.ACTION_ARGUMENT_SET_TEXT_CHARSEQUENCE, text)
                }
                val ok = runCatching { edit.performAction(AccessibilityNodeInfo.ACTION_SET_TEXT, args) }.getOrDefault(false)
                if (ok) return true
                // 退回:点一下再填
                val r = android.graphics.Rect()
                edit.getBoundsInScreen(r)
                runCatching { a11y.taps(0, r.centerX().toFloat(), r.centerY().toFloat(), 1, 60, 0) }
                delay(600)
                val edit2 = runCatching { a11y.rootInActiveWindow }.getOrNull()?.let { findEditable(it, 0) }
                if (edit2 != null) {
                    val ok2 = runCatching { edit2.performAction(AccessibilityNodeInfo.ACTION_SET_TEXT, args) }.getOrDefault(false)
                    if (ok2) return true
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
