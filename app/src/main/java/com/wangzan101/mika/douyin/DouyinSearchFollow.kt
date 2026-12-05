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

        // 1) 等抖音加载完,再打开搜索(首页右上角放大镜)
        // 无障碍根节点会滞后(实测切到淘宝后仍报抖音),所以用截图核对屏幕上真是抖音;
        // 冷启动有几秒只有开屏,因此要求"至少 2 个抖音特征词"才算就绪
        if (!DouyinNav.waitDouyinReady(a11y, app)) {
            return Result(false, false, "屏幕上不是抖音(息屏/在别的 App/还没加载完),我没动")
        }
        if (!openSearch(a11y, geo)) return Result(false, false, "没能打开搜索页")
        delay(1200)

        // 2) 输入名字
        if (!typeQuery(a11y, target)) return Result(false, false, "没能把名字打进搜索框")
        delay(800)
        // 用一个状态机推进:每轮先判断"现在在哪一页",再决定点哪里。
        // 建议词页 → 点第一条建议;结果页 → 切「用户」再点人名;主页 → 停。
        var onProfile = false
        repeat(8) { round ->
            if (onProfilePage()) { onProfile = true; return@repeat }
            val onSuggest = hasTextDeep("填入搜索框")
            val onResults = hasTextDeep("筛选") || hasTextDeep("综合")
            log("round " + (round + 1) + " suggest=" + onSuggest + " results=" + onResults)
            when {
                onSuggest -> pressSearch(a11y, geo, target)
                onResults -> {
                    tapText(a11y, listOf("用户"), 1_800)
                    delay(2000)
                    tapByOcr(a11y, app, geo, target, minY = 0.12f)
                }
                else -> {
                    // 既不是建议页也不是结果页:可能是详情页/广告,退回去重来
                    runCatching {
                        a11y.performGlobalAction(android.accessibilityservice.AccessibilityService.GLOBAL_ACTION_BACK)
                    }
                }
            }
            delay(2200)
        }
        if (!onProfile) return Result(false, false, "没能进到「" + target + "」的主页(搜索结果或建议页都没对上)")

        // 5) 已经确认在主页上了:核对昵称,再关注(已关注则不动)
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

    /**
     * 提交搜索。实测:**点「搜索」按钮不起作用**(还停在建议词页),
     * 必须点**第一条搜索建议**才会真的进搜索结果页;而且第一次点击常被键盘动画吃掉,要重试。
     */
    private suspend fun pressSearch(a11y: ScreenAccessibility, geo: ScreenGeo.Geo, keyword: String) {
        repeat(3) {
            val root = runCatching { a11y.rootInActiveWindow }.getOrNull()
            var hit: android.view.accessibility.AccessibilityNodeInfo? = null
            fun walk(n: android.view.accessibility.AccessibilityNodeInfo?, d: Int) {
                if (n == null || d > 22 || hit != null) return
                val t = n.text?.toString()?.trim().orEmpty()
                if (t == keyword || t.startsWith(keyword)) {
                    val r = android.graphics.Rect()
                    n.getBoundsInScreen(r)
                    if (r.width() > 0 && r.top < geo.height * 0.5 && r.top > geo.height * 0.05) hit = n
                }
                for (i in 0 until n.childCount) walk(runCatching { n.getChild(i) }.getOrNull(), d + 1)
            }
            walk(root, 0)
            val node = hit
            if (node != null) {
                val r = android.graphics.Rect()
                node.getBoundsInScreen(r)
                withTimeoutOrNull(2_500) { a11y.taps(0, r.centerX().toFloat(), r.centerY().toFloat(), 1, 60, 0) }
            } else {
                val (x, y) = geo.at(0.46f, 0.096f)
                withTimeoutOrNull(2_500) { a11y.taps(0, x.toFloat(), y.toFloat(), 1, 60, 0) }
            }
            delay(1800)
            if (onResultsPage(a11y)) return
        }
        tapText(a11y, listOf("搜索"), 2_000)
        delay(2000)
    }

    /**
     * 用 OCR 找屏幕上的字并点它。
     * 搜索结果页的无障碍树几乎是空的(实测只有返回/搜索框/筛选五个节点),
     * 所以「用户」tab 和第几个用户都得从截图里认。
     */
    private suspend fun tapByOcr(
        a11y: ScreenAccessibility,
        app: Context,
        geo: ScreenGeo.Geo,
        label: String,
        minY: Float = 0f,
    ): Boolean {
        val shot = runCatching { a11y.takeMainScreenshot() }.getOrNull() ?: return false
        if (shot !is ScreenAccessibility.MainShot.Ok) return false
        val bmp = shot.bitmap
        val lines = runCatching { com.wangzan101.mika.cap.phone.a11y.PhoneOcr.read(bmp) }.getOrNull()
        runCatching { bmp.recycle() }
        val key = label.replace(" ", "")
        val hit = lines.orEmpty()
            .filter { l ->
                val t = l.text.replace(" ", "").replace("\u00a0", "")
                val b = l.bounds
                val ny = if (b.size >= 4) b[1].coerceIn(0, 999) / 999f else 0f
                t.contains(key) && ny >= minY
            }
            .minByOrNull { if (it.bounds.size >= 4) it.bounds[1] else 999 }
            ?: return false
        val b = hit.bounds
        if (b.size < 4) return false
        val x = (b[0].coerceIn(0, 999) / 999f * geo.width + b[2].coerceIn(0, 999) / 999f * geo.width) / 2f
        val y = (b[1].coerceIn(0, 999) / 999f * geo.height + b[3].coerceIn(0, 999) / 999f * geo.height) / 2f
        withTimeoutOrNull(2_500) { a11y.taps(0, x, y, 1, 60, 0) }
        return true
    }

    /**
     * 是不是搜索结果页。
     * 建议词页的特征是每行带「填入搜索框」按钮;结果页有「筛选」或「综合/用户/视频」这些 tab。
     */
    private fun onResultsPage(a11y: ScreenAccessibility): Boolean {
        val root = runCatching { a11y.rootInActiveWindow }.getOrNull() ?: return false
        if (hasText(root, "填入搜索框")) return false
        return hasText(root, "筛选") || hasText(root, "综合") || hasText(root, "用户") ||
            hasText(root, "视频") || hasText(root, "直播")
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
