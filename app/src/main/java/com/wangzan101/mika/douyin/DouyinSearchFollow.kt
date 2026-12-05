package com.wangzan101.mika.douyin

import android.content.Context
import com.wangzan101.mika.cap.phone.a11y.ScreenAccessibility
import com.wangzan101.mika.cap.phone.a11y.ScreenGeo
import com.wangzan101.mika.task.ReminderLog
import kotlinx.coroutines.delay
import kotlinx.coroutines.withTimeoutOrNull

/**
 * 「搜名字 → 进主页 → 关注」。
 *
 * 为什么需要:从评论区点头像进主页走不通(点击被评论行吃掉),
 * 但我们挖出来的候选账号只有名字 —— 名字能丢进抖音搜索框,App 里的搜索是能用的
 * (开放平台的搜索接口下线了,App 内不受影响)。
 *
 * 规矩:
 * - 关注前**必须确认主页上的名字对得上**(OCR 认昵称),认不出就不动;
 * - 已经是「已关注」就不点(点第二次会变取关);
 * - 频控:每次调用最多关注 1 个,调用方自己控制节奏。
 */
object DouyinSearchFollow {

    private const val DOUYIN_PKG = "com.ss.android.ugc.aweme"

    data class Result(val ok: Boolean, val followed: Boolean, val summary: String)

    /** 搜名字并关注。 */
    suspend fun run(context: Context, name: String): Result {
        val app = context.applicationContext
        fun log(s: String) = ReminderLog.append(app, "douyin search-follow: " + s)
        val a11y = ScreenAccessibility.instance.value ?: return Result(false, false, "无障碍没连上")
        val target = name.trim()
        if (target.length < 2) return Result(false, false, "名字太短,不敢搜")

        if (!DouyinNav.ensureForeground(a11y, app)) return Result(false, false, "抖音没能到前台")
        val geo = ScreenGeo.of(app)

        // 1) 打开搜索:首页右上角放大镜
        // 无障碍根节点会滞后(实测切到淘宝后仍报抖音),先用截图确认屏幕上真是抖音
        if (!DouyinNav.confirmOnDouyinScreen(a11y, app)) {
            return Result(false, false, "屏幕上不是抖音(可能你在用别的 App),我没动")
        }
        if (!openSearch(a11y, geo)) return Result(false, false, "没能打开搜索页")
        delay(1200)

        // 2) 输入名字
        if (!typeQuery(a11y, target)) return Result(false, false, "没能把名字打进搜索框")
        delay(800)
        // 触发搜索,并确认到了**结果页**(有「用户/综合」tab);否则还停在建议词上,不能往下走
        pressSearch(a11y)
        delay(2500)
        var onResults = hasTextDeep("用户") || hasTextDeep("综合")
        if (!onResults) {
            pressSearch(a11y)
            delay(3000)
            onResults = hasTextDeep("用户") || hasTextDeep("综合")
        }
        if (!onResults) return Result(false, false, "搜索没出结果页(还停在搜索建议上),没继续")

        // 3) 切到「用户」
        if (!tapText(a11y, listOf("用户"), 4_000)) {
            log("没找到「用户」tab")
        }
        delay(2500)

        // 4) 点第一个名字对得上的用户行
        val row = findUserRow(a11y, target)
        if (row == null) return Result(false, false, "搜索结果里没有名字对得上的「" + target + "」")
        val r = android.graphics.Rect()
        row.getBoundsInScreen(r)
        withTimeoutOrNull(2_500) { a11y.taps(0, r.centerX().toFloat(), r.centerY().toFloat(), 1, 60, 0) }
        delay(3500)

        // 5) 必须确认真的到了某人的主页(建议词列表里也有名字,不能拿它当主页)
        if (!onProfilePage()) {
            return Result(false, false, "点开的不是某人的主页(还停在搜索页),没关注")
        }
        val onProfileName = profileName(a11y, app)
        log("profile name=" + (onProfileName ?: "?"))
        if (onProfileName == null || !sameName(target, onProfileName)) {
            return Result(false, false, "进到的主页名字是「" + (onProfileName ?: "?") + "」,对不上,没关注")
        }
        val followed = DouyinFollow.followOnProfile(app, target)
        return if (followed) {
            Result(true, true, "已关注「" + target + "」")
        } else {
            Result(true, false, "打开了「" + target + "」的主页,但没确认到「已关注」(可能本来就关注了)")
        }
    }

    // ---------- 内部 ----------

    private suspend fun openSearch(a11y: ScreenAccessibility, geo: ScreenGeo.Geo): Boolean {
        // 先找节点:首页右上角的搜索按钮(desc「搜索」)
        val node = withTimeoutOrNull(1_500) { ScreenGeo.findText(a11y, "搜索", contains = true) }
        if (node != null) {
            val r = android.graphics.Rect()
            node.getBoundsInScreen(r)
            if (r.width() > 0 && r.top < geo.height / 3) {
                withTimeoutOrNull(2_500) { a11y.taps(0, r.centerX().toFloat(), r.centerY().toFloat(), 1, 60, 0) }
                delay(1500)
                if (onSearchPage(a11y)) return true
            }
        }
        // 兜底:右上角比例位
        val (x, y) = geo.at(0.93f, 0.055f)
        withTimeoutOrNull(2_500) { a11y.taps(0, x.toFloat(), y.toFloat(), 1, 60, 0) }
        delay(1800)
        return onSearchPage(a11y)
    }

    private fun onSearchPage(a11y: ScreenAccessibility): Boolean {
        val root = runCatching { a11y.rootInActiveWindow }.getOrNull() ?: return false
        return hasText(root, "搜索") || firstEditable(root, 0) != null
    }

    private suspend fun typeQuery(a11y: ScreenAccessibility, q: String): Boolean {
        val root = runCatching { a11y.rootInActiveWindow }.getOrNull() ?: return false
        val edit = firstEditable(root, 0) ?: return false
        val r = android.graphics.Rect()
        edit.getBoundsInScreen(r)
        if (r.width() > 0) {
            withTimeoutOrNull(2_500) { a11y.taps(0, r.centerX().toFloat(), r.centerY().toFloat(), 1, 60, 0) }
            delay(900)
        }
        val target = firstEditable(runCatching { a11y.rootInActiveWindow }.getOrNull(), 0) ?: edit
        val args = android.os.Bundle()
        args.putCharSequence(
            android.view.accessibility.AccessibilityNodeInfo.ACTION_ARGUMENT_SET_TEXT_CHARSEQUENCE, q,
        )
        val ok = runCatching {
            target.performAction(android.view.accessibility.AccessibilityNodeInfo.ACTION_SET_TEXT, args)
        }.getOrDefault(false)
        delay(700)
        return ok
    }

    /** 提交搜索:优先点搜索框右边的「搜索」按钮;没有就点一下输入框让键盘上的搜索键出现。 */
    private suspend fun pressSearch(a11y: ScreenAccessibility) {
        if (tapText(a11y, listOf("搜索"), 2_000)) return
        val root = runCatching { a11y.rootInActiveWindow }.getOrNull()
        val edit = root?.let { firstEditable(it, 0) } ?: return
        val r = android.graphics.Rect()
        edit.getBoundsInScreen(r)
        if (r.width() > 0) {
            withTimeoutOrNull(2_000) { a11y.taps(0, r.centerX().toFloat(), r.centerY().toFloat(), 1, 60, 0) }
        }
    }

    private suspend fun tapText(a11y: ScreenAccessibility, labels: List<String>, timeoutMs: Long): Boolean {
        val deadline = System.currentTimeMillis() + timeoutMs
        while (System.currentTimeMillis() < deadline) {
            val root = runCatching { a11y.rootInActiveWindow }.getOrNull()
            val node = root?.let { findText(it, labels, 0) }
            if (node != null) {
                val r = android.graphics.Rect()
                node.getBoundsInScreen(r)
                if (r.width() > 0) {
                    withTimeoutOrNull(2_500) { a11y.taps(0, r.centerX().toFloat(), r.centerY().toFloat(), 1, 60, 0) }
                    return true
                }
            }
            delay(400)
        }
        return false
    }

    /** 搜索结果里名字对得上的那一行(整宽、desc/text 含名字)。 */
    private fun findUserRow(
        a11y: ScreenAccessibility,
        name: String,
    ): android.view.accessibility.AccessibilityNodeInfo? {
        val root = runCatching { a11y.rootInActiveWindow }.getOrNull() ?: return null
        var found: android.view.accessibility.AccessibilityNodeInfo? = null
        fun walk(n: android.view.accessibility.AccessibilityNodeInfo?, d: Int) {
            if (n == null || d > 24 || found != null) return
            val desc = n.contentDescription?.toString()?.trim().orEmpty()
            val text = n.text?.toString()?.trim().orEmpty()
            val nameHit = (desc.isNotEmpty() && sameName(name, desc)) || (text.isNotEmpty() && sameName(name, text))
            if (nameHit) {
                val r = android.graphics.Rect()
                n.getBoundsInScreen(r)
                if (r.width() > 0) found = n
            }
            for (i in 0 until n.childCount) walk(runCatching { n.getChild(i) }.getOrNull(), d + 1)
        }
        walk(root, 0)
        return found
    }

    /** 主页上认昵称:节点里没有就 OCR 最上面那行大字。 */
    private suspend fun profileName(a11y: ScreenAccessibility, app: Context): String? {
        val root = runCatching { a11y.rootInActiveWindow }.getOrNull()
        if (root != null) {
            val candidates = mutableListOf<String>()
            fun walk(n: android.view.accessibility.AccessibilityNodeInfo?, d: Int) {
                if (n == null || d > 20) return
                n.text?.toString()?.trim()?.takeIf { it.length in 2..30 }?.let { candidates.add(it) }
                for (i in 0 until n.childCount) walk(runCatching { n.getChild(i) }.getOrNull(), d + 1)
            }
            walk(root, 0)
            candidates.firstOrNull { it.length in 2..20 && !it.all { c -> c.isDigit() } }?.let { return it }
        }
        // OCR:主页昵称在顶部,取最上面那个像名字的行
        val shot = runCatching { a11y.takeMainScreenshot() }.getOrNull() ?: return null
        if (shot !is ScreenAccessibility.MainShot.Ok) return null
        val bmp = shot.bitmap
        val lines = runCatching { com.wangzan101.mika.cap.phone.a11y.PhoneOcr.read(bmp) }.getOrNull()
        runCatching { bmp.recycle() }
        return lines.orEmpty()
            .filter { it.text.trim().length in 2..30 && !it.text.trim().startsWith("@") }
            .minByOrNull { if (it.bounds.size >= 4) it.bounds[1] else 999 }
            ?.text?.trim()
    }

    // ---------- 通用 ----------

    /** 当前屏有没有某段文字(递归)。 */
    private fun hasTextDeep(t: String): Boolean {
        val a11y = ScreenAccessibility.instance.value ?: return false
        val root = runCatching { a11y.rootInActiveWindow }.getOrNull() ?: return false
        return hasText(root, t)
    }

    /** 是不是某个人的主页:资料卡上有「粉丝」,并且有「获赞」或「互关」。 */
    private fun onProfilePage(): Boolean {
        val a11y = ScreenAccessibility.instance.value ?: return false
        val root = runCatching { a11y.rootInActiveWindow }.getOrNull() ?: return false
        return hasText(root, "粉丝") && (hasText(root, "获赞") || hasText(root, "互关"))
    }

    private fun sameName(expected: String, got: String): Boolean {
        val a = clean(expected)
        val b = clean(got)
        if (a.isEmpty() || b.isEmpty()) return false
        if (a == b) return true
        return a.contains(b) || b.contains(a)
    }

    private fun clean(s: String) = s.replace(Regex("[\\s\\u00a0·\\-_,，。()（）【】\\[\\]]"), "").trim()

    private fun hasText(n: android.view.accessibility.AccessibilityNodeInfo?, t: String): Boolean {
        if (n == null) return false
        if (n.text?.toString()?.contains(t) == true) return true
        for (i in 0 until n.childCount) {
            if (hasText(runCatching { n.getChild(i) }.getOrNull(), t)) return true
        }
        return false
    }

    private fun findText(
        n: android.view.accessibility.AccessibilityNodeInfo?,
        labels: List<String>,
        d: Int,
    ): android.view.accessibility.AccessibilityNodeInfo? {
        if (n == null || d > 22) return null
        val t = n.text?.toString()?.trim().orEmpty()
        val c = n.contentDescription?.toString()?.trim().orEmpty()
        if (labels.any { it == t || it == c || t.contains(it) }) return n
        for (i in 0 until n.childCount) {
            findText(runCatching { n.getChild(i) }.getOrNull(), labels, d + 1)?.let { return it }
        }
        return null
    }

    private fun firstEditable(
        n: android.view.accessibility.AccessibilityNodeInfo?,
        d: Int,
    ): android.view.accessibility.AccessibilityNodeInfo? {
        if (n == null || d > 20) return null
        if (n.isEditable) return n
        for (i in 0 until n.childCount) {
            firstEditable(runCatching { n.getChild(i) }.getOrNull(), d + 1)?.let { return it }
        }
        return null
    }
}
