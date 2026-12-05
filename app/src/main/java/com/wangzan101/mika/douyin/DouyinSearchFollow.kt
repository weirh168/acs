package com.wangzan101.mika.douyin

import android.content.Context
import android.content.Intent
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
 * 关键简化:**用 deeplink 直接打开搜索结果页**(`snssdk1128://search?keyword=xxx`),
 * 绕掉"点放大镜 → 点搜索框 → 打字 → 点建议行"这一串 —— 那几步是这条链路里最容易翻车的部分
 * (实测搜索框旁边那个「搜索」按钮点了根本不出结果,必须点建议行,而建议行的图标会被 OCR 认成 Q)。
 *
 * 剩下的两步用 OCR 判断:
 * - 结果页默认是「综合」(视频),按名字硬点会点开人家的视频 → 必须先切「用户」,
 *   再点「粉丝」那一行**上面最近**的人名(只有用户行才有粉丝数);
 * - 主页上核对昵称,再关注;已经是「已关注」就不点(点第二次会变取关)。
 *
 * 屏幕黑(息屏/通话)时什么都不做,如实报。
 */
object DouyinSearchFollow {

    private const val DOUYIN_PKG = "com.ss.android.ugc.aweme"

    data class Result(val ok: Boolean, val followed: Boolean, val summary: String)

    private data class Line(val text: String, val rect: Rect)

    private enum class Page { Loading, Results, Profile, Unknown }

    suspend fun run(context: Context, name: String): Result {
        val app = context.applicationContext
        fun log(s: String) = ReminderLog.append(app, "douyin search-follow: " + s)
        val a11y = ScreenAccessibility.instance.value ?: return Result(false, false, "无障碍没连上")
        val target = name.trim()
        if (target.length < 2) return Result(false, false, "名字太短,不敢搜")

        if (!DouyinNav.ensureForeground(a11y, app)) return Result(false, false, "抖音没能到前台")
        val geo = ScreenGeo.of(app)

        // 1) 用 deeplink 直接进搜索结果页
        openResults(app, target)
        delay(4000)
        log("deeplink opened")

        // 2) 等结果页出来
        var ready = false
        repeat(12) {
            val p = pageOf(a11y, app, geo, { s -> log(s) }, "wait")
            if (p == Page.Results) { ready = true; return@repeat }
            delay(900)
        }
        if (!ready) return Result(false, false, "搜索结果页没出来(可能息屏或在别的 App)")

        // 3) 切「用户」再点人名
        var entered = false
        for (round in 1..6) {
            if (pageOf(a11y, app, geo, { s -> log(s) }, "r" + round) == Page.Profile) { entered = true; break }
            tapTab(a11y, app, geo, "用户", { s -> log(s) })
            delay(2800)
            if (pageOf(a11y, app, geo, { s -> log(s) }, "aftertab" + round) == Page.Profile) { entered = true; break }
            tapUserRow(a11y, app, geo, target, { s -> log(s) })
            delay(3200)
        }
        if (pageOf(a11y, app, geo, { s -> log(s) }, "final") == Page.Profile) entered = true
        if (!entered) return Result(false, false, "没能进到「" + target + "」的主页")

        // 4) 核对昵称再关注
        val shown = profileName(a11y, app, geo)
        log("profile name=" + (shown ?: "?"))
        // 必须**完全一致**才关注:实测搜「甄洁」时会点进「甄洁有🍓」(同名前缀的不同账号),
        // 名字只是"包含"关系就动手,等于关注错了人。
        if (shown == null || clean(shown) != clean(target)) {
            return Result(false, false, "进到的主页是「" + (shown ?: "?") + "」,与「" + target + "」不完全一致,没关注")
        }
        val followed = followHere(a11y, app, geo, target, { s -> log(s) })
        return if (followed) {
            Result(true, true, "已关注「" + target + "」")
        } else {
            Result(true, false, "打开并核对到了「" + target + "」的主页,但没能确认「已关注」(可能本来就关注了)")
        }
    }

    // ---------- 打开 ----------

    private fun openResults(app: Context, keyword: String) {
        val enc = android.net.Uri.encode(keyword)
        runCatching {
            app.startActivity(
                Intent(Intent.ACTION_VIEW, android.net.Uri.parse("snssdk1128://search?keyword=" + enc))
                    .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK),
            )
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
            Line(
                l.text.replace(" ", "").replace("\u00a0", ""),
                Rect(px(b[0], w), px(b[1], h), px(b[2], w), px(b[3], h)),
            )
        }
    }

    private suspend fun pageOf(
        a11y: ScreenAccessibility,
        app: Context,
        geo: ScreenGeo.Geo,
        log: (String) -> Unit,
        tag: String,
    ): Page {
        val lines = ocr(a11y, app, geo)
        if (lines.isEmpty()) return Page.Loading
        val texts = lines.map { it.text }
        fun any(vararg keys: String) = keys.any { k -> texts.any { it.contains(k) } }
        if (any("粉丝") && (any("获赞") || any("互关"))) return Page.Profile
        if (any("筛选") || any("综合") || any("用户")) return Page.Results
        log(tag + " unknown: " + texts.take(8).joinToString("|"))
        return Page.Unknown
    }

    // ---------- 动作 ----------

    /**
     * 点结果页顶部的 tab。
     *
     * 实测坑:搜索结果页那一排 tab 会被 OCR 合并成**一整行**「综合用户视频商品直播音乐」,
     * 按"包含用户"去点它的中心,会落到「视频」上 —— 所以必须按 tab 顺序**算横向位置**。
     */
    private suspend fun tapTab(
        a11y: ScreenAccessibility,
        app: Context,
        geo: ScreenGeo.Geo,
        tab: String,
        log: (String) -> Unit,
    ): Boolean {
        val order = listOf("综合", "用户", "视频", "商品", "直播", "音乐")
        val idx = order.indexOf(tab)
        if (idx < 0) return false
        val lines = ocr(a11y, app, geo)
        // 找到包含「综合」且同时包含至少两个其它 tab 的合并行
        val bar = lines.firstOrNull { l ->
            l.text.contains("综合") && order.count { l.text.contains(it) } >= 3
        }
        if (bar != null) {
            val n = order.count { bar.text.contains(it) }.coerceAtLeast(2)
            val x = bar.rect.left + (bar.rect.width() * (idx + 0.5f) / n).toInt()
            val y = bar.rect.centerY()
            log("tap tab " + tab + " @" + x + "," + y + " (bar=" + bar.text.take(15) + ", n=" + n + ")")
            tap(a11y, x, y)
            return true
        }
        // 没合并成一行时,正常按文字点
        return tapByText(a11y, app, geo, tab, { s -> log(s) }, minY = 0.06f)
    }

    /** 结果页点开某个用户:找「粉丝」那一行,点它上面最近的人名。 */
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
                .filter { l -> fansYs.any { fy -> fy > l.rect.top && fy - l.rect.top < 340 } }
                .minByOrNull { it.rect.top }
            if (cand != null) {
                log("tap user " + cand.text.take(12) + " @" + cand.rect.centerX() + "," + cand.rect.centerY())
                tap(a11y, cand.rect.centerX(), cand.rect.centerY())
                return true
            }
            log("attempt " + (attempt + 1) + " 没找到用户行(ocr=" + lines.size + ")")
            delay(1400)
        }
        return false
    }

    private suspend fun tapByText(
        a11y: ScreenAccessibility,
        app: Context,
        geo: ScreenGeo.Geo,
        label: String,
        log: (String) -> Unit,
        minY: Float = 0f,
    ): Boolean {
        val lines = ocr(a11y, app, geo)
        val hit = lines
            .filter { it.text.contains(label) && it.rect.top >= geo.height * minY }
            .minByOrNull { it.rect.top }
        if (hit == null) {
            log("找不到「" + label + "」")
            return false
        }
        log("tap " + hit.text.take(12) + " @" + hit.rect.centerX() + "," + hit.rect.centerY())
        tap(a11y, hit.rect.centerX(), hit.rect.centerY())
        return true
    }

    private suspend fun tap(a11y: ScreenAccessibility, x: Int, y: Int) {
        withTimeoutOrNull(2_500) { a11y.taps(0, x.toFloat(), y.toFloat(), 1, 60, 0) }
        delay(600)
    }

    /**
     * 主页昵称。
     * 实测坑:直接取"最上面那行"会拿到「求更新」按钮之类的杂字;
     * 昵称是资料卡上**字号最大**的那一行,所以按文字高度取最大。
     */
    private suspend fun profileName(a11y: ScreenAccessibility, app: Context, geo: ScreenGeo.Geo): String? {
        val skip = listOf(
            "获赞", "粉丝", "关注", "互关", "编辑主页", "私信", "已关注", "回关",
            "作品", "日常", "收藏", "喜欢", "抖音号", "添加好友", "搜索", "求更新",
        )
        val clock = Regex("^\\d{1,2}:\\d{2}")
        val cands = ocr(a11y, app, geo)
            .filter { it.rect.top > geo.height * 0.05f && it.rect.top < geo.height * 0.42f }
            .filter { it.text.length in 2..24 && !clock.containsMatchIn(it.text) }
            .filter { l -> skip.none { l.text.contains(it) } }
            .filter { l -> l.text.any { c -> c in '\u4e00'..'\u9fa5' || c.isLetterOrDigit() } }
        // 昵称字号最大
        return cands.maxByOrNull { it.rect.height() }?.text
    }

    /**
     * 关注。
     *
     * 实测坑:资料卡第一行是「关注 2813 / 粉丝指数」这样的统计,**那行「关注」不是按钮**,
     * 点了会跳进她的关注列表。真正的关注按钮在资料卡右侧,文字就是干净的「关注」(不带数字)。
     * 所以按"无数字 + 在右上区域"来认按钮,并且不碰无障碍节点那条路(主页节点稀疏,容易点错)。
     */
    private suspend fun followHere(
        a11y: ScreenAccessibility,
        app: Context,
        geo: ScreenGeo.Geo,
        name: String,
        log: (String) -> Unit,
    ): Boolean {
        repeat(3) { attempt ->
            val lines = ocr(a11y, app, geo)
            // 已经关注(按钮变成「已关注」/「互相关注」)
            if (lines.any { it.text.contains("已关注") || it.text.contains("互相关注") }) {
                log("已经是关注状态,不动")
                return true
            }
            val digits = Regex("\\d")
            // 关注按钮:红色长条,文字是「关注」/「＋ 关注」;要排掉资料卡上「2813 关注」那种统计
            val btn = lines.firstOrNull { l ->
                val t = l.text.trim()
                t.contains("关注") &&
                    !digits.containsMatchIn(t) &&
                    !t.contains("粉丝") && !t.contains("获赞") && !t.contains("已关注") &&
                    l.rect.left > geo.width * 0.30f &&
                    l.rect.top > geo.height * 0.20f &&
                    l.rect.top < geo.height * 0.62f
            }
            if (btn == null) {
                log("attempt " + (attempt + 1) + " 没找到关注按钮(ocr=" + lines.size + ")")
                delay(1500)
                return@repeat
            }
            log("tap follow btn @" + btn.rect.centerX() + "," + btn.rect.centerY())
            tap(a11y, btn.rect.centerX(), btn.rect.centerY())
            delay(2000)
            if (ocr(a11y, app, geo).any { it.text.contains("已关注") || it.text.contains("互相关注") }) {
                return true
            }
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
}
