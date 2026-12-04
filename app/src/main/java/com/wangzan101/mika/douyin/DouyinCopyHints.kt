package com.wangzan101.mika.douyin

import android.content.Context
import android.view.accessibility.AccessibilityNodeInfo
import com.wangzan101.mika.cap.phone.a11y.ScreenAccessibility
import com.wangzan101.mika.task.ReminderLog
import kotlinx.coroutines.delay

/**
 * 发布前的文案素材:把"账号是谁"和"抖音自己给这条视频推荐的话题"凑齐,交给模型写文案。
 *
 * 为什么要从抖音发布页读话题:搜索接口也下线了(28001056),拿不到平台热搜;
 * 但抖音的发布页会按视频内容自动给出话题建议(截图里就是「#蓝色背景素材 #星球简笔画」这种)。
 * 那是平台原生数据,读出来比让模型瞎编话题靠谱。
 *
 * 做法:分享视频 → 等发布页 → 抓所有以 # 开头的文字 → 退出发布页(不发布)。
 */
object DouyinCopyHints {

    private const val DOUYIN_PKG = "com.ss.android.ugc.aweme"

    /** 返回抖音给这条视频推荐的话题(去重,最多 12 个);失败返回空列表。 */
    suspend fun topicsFor(context: Context, videoPath: String): List<String> {
        val app = context.applicationContext
        fun log(line: String) = ReminderLog.append(app, "douyin hints: " + line)
        val a11y = ScreenAccessibility.instance.value ?: return emptyList()

        // 清掉抖音残留页面
        repeat(3) {
            val pkg = runCatching { a11y.rootInActiveWindow?.packageName?.toString() }.getOrNull()
            if (pkg == DOUYIN_PKG) {
                runCatching { a11y.performGlobalAction(android.accessibilityservice.AccessibilityService.GLOBAL_ACTION_BACK) }
                delay(700)
            }
        }
        val shared = DouyinSharePublish.run(app, videoPath, "", autoPublish = false)
        if (!shared.contains("已经用")) {
            log("share failed: " + shared)
            return emptyList()
        }
        // 到编辑页就点下一步,到发布页才有话题建议
        tapText(a11y, "下一步", 8_000)
        val deadline = System.currentTimeMillis() + 15_000
        var topics: List<String> = emptyList()
        while (System.currentTimeMillis() < deadline) {
            delay(800)
            topics = collectTopics(a11y)
            if (topics.isNotEmpty()) break
        }
        // 退出发布页:不发布,也不留草稿(按两次返回)
        repeat(2) {
            runCatching { a11y.performGlobalAction(android.accessibilityservice.AccessibilityService.GLOBAL_ACTION_BACK) }
            delay(600)
        }
        log("topics=" + topics.joinToString(","))
        return topics
    }

    private fun collectTopics(a11y: ScreenAccessibility): List<String> {
        val root = runCatching { a11y.rootInActiveWindow }.getOrNull() ?: return emptyList()
        val out = LinkedHashSet<String>()
        walk(root, 0, out)
        return out.toList().take(12)
    }

    private fun walk(node: AccessibilityNodeInfo, depth: Int, out: MutableSet<String>) {
        if (depth > 40) return
        val t = node.text?.toString()?.trim().orEmpty()
        if (t.startsWith("#") && t.length in 3..30) out.add(t)
        for (i in 0 until node.childCount) {
            val c = runCatching { node.getChild(i) }.getOrNull() ?: continue
            walk(c, depth + 1, out)
        }
    }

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

    private fun findText(a11y: ScreenAccessibility, text: String): AccessibilityNodeInfo? {
        val root = runCatching { a11y.rootInActiveWindow }.getOrNull() ?: return null
        return search(root, text, 0)
    }

    private fun search(node: AccessibilityNodeInfo, text: String, depth: Int): AccessibilityNodeInfo? {
        if (depth > 40) return null
        if (node.text?.toString()?.trim() == text) return node
        for (i in 0 until node.childCount) {
            val c = runCatching { node.getChild(i) }.getOrNull() ?: continue
            search(c, text, depth + 1)?.let { return it }
        }
        return null
    }
}
