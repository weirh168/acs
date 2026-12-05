package com.wangzan101.mika.douyin

import android.content.Context
import android.graphics.Rect
import com.wangzan101.mika.cap.phone.a11y.PhoneOcr
import com.wangzan101.mika.cap.phone.a11y.ScreenAccessibility
import com.wangzan101.mika.cap.phone.a11y.ScreenGeo
import com.wangzan101.mika.task.ReminderLog
import kotlinx.coroutines.delay
import kotlinx.coroutines.withTimeoutOrNull

/**
 * 「搜名字 → 进主页 → 关注」。
 *
 * 为什么整条链路改用 OCR 判据:
 * 抖音的搜索/结果页**无障碍树几乎是空的**(实测结果页只有 返回/搜索框/清空/搜索/筛选 五个节点),
 * 靠节点根本判断不出"现在在哪一页"。而截图 OCR 能稳定认出「填入搜索框」「用户」「粉丝」这些字,
 * 所以每一步都先 OCR 判断页面状态,再决定点哪里。
 *
 * 规矩不变:
 * - 只对关注名单里的账号动手? 这里不查名单(这是"加入名单"的动作),但**名字必须对得上**才关注;
 * - 已经是「已关注」就不点(点第二次会变取关);
 * - 屏幕黑(息屏/通话)时什么都不做,如实报。
 */
object DouyinSearchFollow {

    private const val DOUYIN_PKG = "com.ss.android.ugc.aweme"

    data class Result(val ok: Boolean, val followed: Boolean, val summary: String)

    private data class Line(val text: String, val rect: Rect)

    private enum class Page { Splash, Suggest, Results, Profile, Unknown }

    suspend fun run(context: Context, name: String): Result {
        val app = context.applicationContext
        fun log(s: String) = ReminderLog.append(app, "douyin search-follow: " + s)
        val a11y = ScreenAccessibility.instance.value ?: return Result(false, false, "无障碍没连上")
        val target = name.trim()
        keywordForState = target
        if (target.length < 2) return Result(false, false, "名字太短,不敢搜")

        if (!DouyinNav.ensureForeground(a11y, app)) return Result(false, false, "抖音没能到前台")
        val geo = ScreenGeo.of(app)

        // 1) 等抖音真的加载出来(开屏页/黑屏都等着)
        if (!waitLoaded(a11y, app, geo, { s -> log(s) })) {
            return Result(false, false, "抖音没加载出来(可能息屏或在别的 App),我没动")
        }

        // 2) 打开搜索
        if (!openSearch(a11y, app, geo, { s -> log(s) })) return Result(false, false, "没能打开搜索页")
        delay(1200)

        // 3) 输入关键词
        if (!typeQuery(a11y, target)) return Result(false, false, "没能把名字打进搜索框")
        delay(900)

        // 4) 状态机推进:每轮 OCR 判断在哪一页,再动手
        var entered = false
        for (round in 1..12) {
            val page = pageOf(a11y, app, geo, { s -> log(s) }, "r" + round)
            log("round " + round + " page=" + page)
            when (page) {
                Page.Suggest -> tapSuggestion(a11y, app, geo, target, { s -> log(s) })
                Page.Results -> {
                    // 结果页默认是「综合」(视频);先切「用户」,否则点名字会点到人家的视频上
                    tapByText(a11y, app, geo, "用户", { s -> log(s) })
                    delay(2600)
                    tapUserRow(a11y, app, geo, target, { s -> log(s) })
                }
                Page.Profile -> { entered = true; break }
                Page.Splash, Page.Unknown -> delay(1500)
            }
            delay(2000)
            if (pageOf(a11y, app, geo, { s -> log(s) }, "chk" + round) == Page.Profile) {
                entered = true
                break
            }
        }
        if (!entered) return Result(false, false, "没能进到「" + target + "」的主页(12 轮都没对上)")

        // 5) 核对昵称再关注
        val shown = profileName(a11y, app, geo)
        log("profile name=" + (shown ?: "?"))
        if (shown == null || !sameName(target, shown)) {
            return Result(false, false, "进到的主页名字是「" + (shown ?: "?") + "」,对不上,没关注")
        }
        val followed = followHere(a11y, app, geo, target, { s -> log(s) })
        return if (followed) {
            Result(true, true, "已关注「" + target + "」")
        } else {
            Result(true, false, "打开并核对到了「" + target + "」的主页,但没能确认「已关注」(可能本来就关注了)")
        }
    }

    // ---------- 页面判断(OCR) ----------

    private suspend fun ocr(a11y: ScreenAccessibility, app: Context, geo: ScreenGeo.Geo): List<Line> {
        val shot = runCatching { a11y.takeMainScreenshot() }.getOrNull() ?: return emptyList()
        if (shot !is ScreenAccessibility.MainShot.Ok) return emptyList()
        val bmp = shot.bitmap
        val lines = runCatching { PhoneOcr.read(bmp) }.getOrNull()
        val w = bmp.width.toFloat().takeIf { it > 0 } ?: geo.width.toFloat()
        val h = bmp.height.toFloat().takeIf { it > 0 } ?: geo.height.toFloat()
        runCatching { bmp.recycle() }
        fun px(v: Int, dim: Float) = (v.coerceIn(0, 999) / 999f * dim).toInt()
        return lines.orEmpty().mapNotNull { l ->
            val b = l.bounds
            if (b.size < 4) return@mapNotNull null
            Line(l.text.replace(" ", "").replace("\u00a0", ""), Rect(px(b[0], w), px(b[1], h), px(b[2], w), px(b[3], h)))
        }
    }

    private var keywordForState = ""
    private suspend fun pageOf(
        a11y: ScreenAccessibility,
        app: Context,
        geo: ScreenGeo.Geo,
        log: (String) -> Unit,
        tag: String,
    ): Page {
        val lines = ocr(a11y, app, geo)
        if (lines.isEmpty()) return Page.Splash
        val texts = lines.map { it.text }
        fun any(vararg keys: String) = keys.any { k -> texts.any { it.contains(k) } }

        // 主页:资料卡上有「粉丝」,并且有「获赞/互关」
        if (any("粉丝") && (any("获赞") || any("互关"))) return Page.Profile
        // 结果页:有「筛选」或「用户/综合」tab
        if (any("筛选") || any("用户") || any("综合")) {
            // 「填入搜索框」是建议页每行右侧的按钮,出现它说明还在建议页
            if (any("填入搜索框")) return Page.Suggest
            return Page.Results
        }
        // 建议页:每行右侧有「填入搜索框」,或底部有「语音搜索」,
        // 或者屏上出现大量以关键词开头的行(实测图标会被认成 Q,所以按"同前缀行数"判更稳)
        if (any("填入搜索框") || any("语音搜索")) return Page.Suggest
        if (texts.count { it.contains(keywordForState) } >= 3) return Page.Suggest
        // 开屏/其它
        log(tag + " unknown: " + texts.take(10).joinToString("|"))
        return Page.Unknown
    }

    // ---------- 具体动作 ----------

    private suspend fun waitLoaded(
        a11y: ScreenAccessibility,
        app: Context,
        geo: ScreenGeo.Geo,
        log: (String) -> Unit,
    ): Boolean {
        repeat(20) {
            val lines = ocr(a11y, app, geo)
            val texts = lines.map { it.text }
            val hits = listOf("首页", "朋友", "消息", "推荐", "关注", "商城", "团购", "同城", "抖音", "搜索")
                .count { k -> texts.any { it.contains(k) } }
            if (hits >= 2) return true
            delay(900)
        }
        log("等待加载超时")
        return false
    }

    private suspend fun openSearch(
        a11y: ScreenAccessibility,
        app: Context,
        geo: ScreenGeo.Geo,
        log: (String) -> Unit,
    ): Boolean {
        // 首页右上角放大镜:先 OCR 找「搜索」两个字,找不到就按右上角比例点
        repeat(2) { attempt ->
            val hit = ocr(a11y, app, geo).firstOrNull { it.text.contains("搜索") }
            if (hit != null) {
                tap(a11y, hit.rect.centerX(), hit.rect.centerY())
            } else {
                val (x, y) = geo.at(0.93f, 0.055f)
                tap(a11y, x, y)
            }
            delay(1800)
            val page = pageOf(a11y, app, geo, { s -> log(s) }, "open" + attempt)
            if (page == Page.Suggest || page == Page.Results) return true
        }
        return false
    }

    private suspend fun typeQuery(a11y: ScreenAccessibility, q: String): Boolean {
        val root = runCatching { a11y.rootInActiveWindow }.getOrNull() ?: return false
        val edit = firstEditable(root, 0) ?: return false
        val r = Rect()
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

    /** 建议页:点第一条建议(文本以关键词开头、在上半屏)。 */
    private suspend fun tapSuggestion(
        a11y: ScreenAccessibility,
        app: Context,
        geo: ScreenGeo.Geo,
        keyword: String,
        log: (String) -> Unit,
    ) {
        repeat(2) {
            val lines = ocr(a11y, app, geo)
            val cand = lines
                .filter { it.text.contains(keyword) && it.rect.top > geo.height * 0.10f && it.rect.top < geo.height * 0.60f }
                .minByOrNull { it.rect.top }
            if (cand == null) {
                log("建议页没找到可点的行(ocr=" + lines.size + ")")
            }
            if (cand != null) {
                log("tap suggestion " + cand.text.take(12) + " @" + cand.rect.centerX() + "," + cand.rect.centerY())
                tap(a11y, cand.rect.centerX(), cand.rect.centerY())
                delay(2200)
                return
            }
            delay(800)
        }
    }

    /**
     * 结果页点开某个用户。
     * 不按名字硬点 —— 综合 tab 下同名的视频一堆,点了就跑去播视频。
     * 改成:找「粉丝」那一行(用户行才有),点它**上面最近**的那行名字。
     */
    private suspend fun tapUserRow(
        a11y: ScreenAccessibility,
        app: Context,
        geo: ScreenGeo.Geo,
        name: String,
        log: (String) -> Unit,
    ): Boolean {
        repeat(3) { attempt ->
            val lines = ocr(a11y, app, geo)
            val fansYs = lines.filter { it.text.contains("粉丝") }.map { it.rect.top }
            val cand = lines
                .filter { it.text.contains(name) && it.rect.top > geo.height * 0.12f }
                .filter { l -> fansYs.any { fy -> fy > l.rect.top && fy - l.rect.top < 320 } }
                .minByOrNull { it.rect.top }
            if (cand != null) {
                log("tap user " + cand.text.take(12) + " @" + cand.rect.centerX() + "," + cand.rect.centerY())
                tap(a11y, cand.rect.centerX(), cand.rect.centerY())
                return true
            }
            log("attempt " + (attempt + 1) + " 没找到「" + name + "」的用户行(ocr=" + lines.size + ")")
            delay(1500)
        }
        return false
    }

    /** 在 OCR 结果里找某段文字并点它。 */
    private suspend fun tapByText(
        a11y: ScreenAccessibility,
        app: Context,
        geo: ScreenGeo.Geo,
        label: String,
        log: (String) -> Unit,
        minY: Float = 0f,
    ): Boolean {
        repeat(2) {
            val lines = ocr(a11y, app, geo)
            val hit = lines
                .filter { it.text.contains(label) && it.rect.top >= geo.height * minY }
                .minByOrNull { it.rect.top }
            if (hit != null) {
                log("tap " + hit.text.take(12) + " @" + hit.rect.centerX() + "," + hit.rect.centerY())
                tap(a11y, hit.rect.centerX(), hit.rect.centerY())
                return true
            }
            delay(800)
        }
        log("找不到「" + label + "」")
        return false
    }

    private suspend fun tap(a11y: ScreenAccessibility, x: Int, y: Int) {
        withTimeoutOrNull(2_500) { a11y.taps(0, x.toFloat(), y.toFloat(), 1, 60, 0) }
        delay(500)
    }

    /** 主页昵称:取屏幕上方区域里最像名字的一行。 */
    private suspend fun profileName(a11y: ScreenAccessibility, app: Context, geo: ScreenGeo.Geo): String? {
        val lines = ocr(a11y, app, geo)
            .filter { it.rect.top < geo.height * 0.35f }
            .filter { !it.text.startsWith("@") && it.text.length in 2..24 }
            .filter { l -> l.text.none { it.isDigit() } || l.text.length > 4 }
        // 「获赞/粉丝/关注/编辑主页/私信」这些是资料卡标签,不是名字
        val skip = listOf("获赞", "粉丝", "关注", "互关", "编辑主页", "私信", "已关注", "回关", "作品", "日常", "收藏", "喜欢", "抖音号")
        return lines.firstOrNull { l -> skip.none { l.text.contains(it) } }?.text
    }

    /** 关注:节点优先,不行就用 OCR 点「关注」再核对「已关注」。 */
    private suspend fun followHere(
        a11y: ScreenAccessibility,
        app: Context,
        geo: ScreenGeo.Geo,
        name: String,
        log: (String) -> Unit,
    ): Boolean {
        // 已经关注就不动
        if (ocr(a11y, app, geo).any { it.text.contains("已关注") }) {
            log("已经是已关注状态,不动")
            return true
        }
        if (DouyinFollow.followOnProfile(app, name)) return true
        // OCR 兜底
        if (tapByText(a11y, app, geo, "关注", { s -> log(s) })) {
            delay(1800)
            if (ocr(a11y, app, geo).any { it.text.contains("已关注") }) return true
        }
        return false
    }

    // ---------- 通用 ----------

    private fun sameName(expected: String, got: String): Boolean {
        val a = clean(expected)
        val b = clean(got)
        if (a.isEmpty() || b.isEmpty()) return false
        if (a == b) return true
        return a.contains(b) || b.contains(a) || editDistance(a, b) <= 2
    }

    private fun clean(s: String) = s.replace(Regex("[\\s\\u00a0·\\-_,，。()（）【】\\[\\]]"), "").trim()

    private fun editDistance(x: String, y: String): Int {
        if (x == y) return 0
        if (x.isEmpty()) return y.length
        if (y.isEmpty()) return x.length
        var prev = IntArray(y.length + 1) { it }
        for (i in 1..x.length) {
            val cur = IntArray(y.length + 1)
            cur[0] = i
            for (j in 1..y.length) {
                val cost = if (x[i - 1] == y[j - 1]) 0 else 1
                cur[j] = minOf(cur[j - 1] + 1, prev[j] + 1, prev[j - 1] + cost)
            }
            prev = cur
        }
        return prev[y.length]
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
