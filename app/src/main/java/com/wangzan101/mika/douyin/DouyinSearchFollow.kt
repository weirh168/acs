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

    data class Result(val ok: Boolean, val followed: Boolean, val summary: String, val id: String? = null)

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

        // 3) 切「用户」再点人名(记下那条结果行的抖音号,后面用它核对身份)
        var entered = false
        var rowId: String? = null
        for (round in 1..6) {
            if (pageOf(a11y, app, geo, { s -> log(s) }, "r" + round) == Page.Profile) { entered = true; break }
            tapTab(a11y, app, geo, "用户", { s -> log(s) })
            delay(2800)
            if (pageOf(a11y, app, geo, { s -> log(s) }, "aftertab" + round) == Page.Profile) { entered = true; break }
            val (hit, id) = tapUserRow(a11y, app, geo, target, { s -> log(s) })
            if (hit) rowId = id
            delay(3200)
        }
        if (pageOf(a11y, app, geo, { s -> log(s) }, "final") == Page.Profile) entered = true
        if (!entered) return Result(false, false, "没能进到「" + target + "」的主页")

        // 4) 核对身份:优先用**抖音号**(比昵称可靠 —— 昵称会被 OCR 认花,比如「甄洁」认成「立甄洁」)
        val shown = profileName(a11y, app, geo)
        val profileId = douyinId(a11y, app, geo)
        log("profile name=" + (shown ?: "?") + " id=" + (profileId ?: "?") + " rowId=" + (rowId ?: "-"))
        if (rowId != null && profileId != null) {
            if (!sameId(profileId, rowId)) {
                return Result(false, false, "进来的是抖音号 " + profileId + ",与点选那条(" + rowId + ")不一致,没关注")
            }
            log("抖音号一致,身份确认")
        } else if (shown == null || !clean(shown).contains(clean(target))) {
            return Result(false, false, "进到的主页是「" + (shown ?: "?") + "」,对不上「" + target + "」,没关注")
        }
        val followed = followHere(a11y, app, geo, target, { s -> log(s) })
        return if (followed) {
            Result(true, true, "已关注「" + target + "」", profileId ?: rowId)
        } else {
            Result(true, false, "打开并核对到了「" + target + "」的主页,但没能确认「已关注」(可能本来就关注了)", profileId ?: rowId)
        }
    }

    /** 打开某个人的主页,返回 (抖音号, 作品数)。给「新作品追踪」复用。 */
    data class Opened(val id: String?, val works: Int)

    /** 公开的抖音号比对(关注列表那条捷径要用)。 */
    fun sameDouyinId(a: String, b: String): Boolean = sameId(a, b)

    /**
     * 只读**当前已经在屏幕上的主页**(不做任何导航)。
     *
     * 用途:关注名单追踪可以走「我 → 关注列表 → 点某个人」这条捷径进去,
     * 比"搜索 → 用户 tab → 找行"稳定得多(实测搜索那条路约一半会打不开)。
     */
    suspend fun readOpenProfile(context: Context): Opened? {
        val app = context.applicationContext
        val a11y = ScreenAccessibility.instance.value ?: return null
        val geo = ScreenGeo.of(app)
        if (pageOf(a11y, app, geo, { _ -> }, "ro") != Page.Profile) return null
        return Opened(douyinId(a11y, app, geo), worksCount(a11y, app, geo))
    }

    suspend fun openProfile(context: Context, name: String): Opened? {
        val app = context.applicationContext
        fun log(s: String) = ReminderLog.append(app, "douyin open-profile: " + s)
        val a11y = ScreenAccessibility.instance.value ?: return null
        val target = name.trim()
        if (target.length < 2) return null
        if (!DouyinNav.ensureForeground(a11y, app)) return null
        // 回到首页再走 deeplink:否则可能拿"上一次停留的页面"当搜索结果页,判据全错
        DouyinNav.goHome(a11y, app)
        val geo = ScreenGeo.of(app)

        openResults(app, target)
        delay(4000)
        var ready = false
        repeat(12) {
            if (pageOf(a11y, app, geo, { s -> log(s) }, "wait") == Page.Results) { ready = true; return@repeat }
            delay(900)
        }
        if (!ready) return null

        var rowId: String? = null
        var entered = false
        for (round in 1..4) {
            if (pageOf(a11y, app, geo, { s -> log(s) }, "r" + round) == Page.Profile) { entered = true; break }
            tapTab(a11y, app, geo, "用户", { s -> log(s) })
            delay(2800)
            if (pageOf(a11y, app, geo, { s -> log(s) }, "tab" + round) == Page.Profile) { entered = true; break }
            val (hit, id) = tapUserRow(a11y, app, geo, target, { s -> log(s) })
            if (hit) rowId = id
            delay(3200)
        }
        if (pageOf(a11y, app, geo, { s -> log(s) }, "final") == Page.Profile) entered = true
        if (!entered) return null

        val profileId = douyinId(a11y, app, geo)
        if (rowId != null && profileId != null && !sameId(profileId, rowId)) {
            log("抖音号不一致(" + profileId + " vs " + rowId + "),当成没打开")
            return null
        }
        return Opened(profileId ?: rowId, worksCount(a11y, app, geo))
    }

    /** 主页上的作品数(「作品 129」那一行)。读不到返回 -1。 */
    private suspend fun worksCount(a11y: ScreenAccessibility, app: Context, geo: ScreenGeo.Geo): Int {
        val lines = ocr(a11y, app, geo)
        for (l in lines) {
            if (!l.text.contains("作品")) continue
            val digits = Regex("作品\\D{0,3}(\\d{1,6})").find(l.text)?.groupValues?.getOrNull(1) ?: continue
            return digits.toIntOrNull() ?: -1
        }
        return -1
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
        // 主页判据:有「作品 N」(主页才有这个 tab)或「IP:」;
        // 不再依赖「获赞」—— 实测 OCR 会把「获赞」认成「荻赞」,害得主页被当成未知页。
        if (texts.any { Regex("作品\\s*\\d").containsMatchIn(it) } || any("IP:", "IP：")) return Page.Profile
        if (any("获赞", "荻赞", "获賛")) return Page.Profile
        if (any("粉丝", "万丝") && any("关注", "关汪")) return Page.Profile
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

    /**
     * 结果页点开某个用户。
     *
     * 两个坑都踩过:
     * 1) 不按「粉丝」定位就按名字硬点 → 综合 tab 下点到人家视频;
     * 2) **优先点最上面那行 → 点到了「甄洁有🍓」而不是「甄洁」**。
     *    所以这里先挑**完全同名**的行,没有才退回"包含"关系。
     */
    private suspend fun tapUserRow(
        a11y: ScreenAccessibility,
        app: Context,
        geo: ScreenGeo.Geo,
        name: String,
        log: (String) -> Unit,
    ): Pair<Boolean, String?> {
        val want = clean(name)
        repeat(3) { attempt ->
            val lines = ocr(a11y, app, geo)
            val fansYs = lines.filter { it.text.contains("粉丝") }.map { it.rect.top }
            val rows = lines
                .filter { it.text.contains(name) && it.rect.top > geo.height * 0.12f }
                .filter { l -> fansYs.any { fy -> fy > l.rect.top && fy - l.rect.top < 340 } }

            // tier 0 = 去掉符号后完全同名;tier 1 = 只是包含
            val exact = rows.filter { clean(it.text) == want }.minByOrNull { it.rect.top }
            val loose = rows.minByOrNull { it.rect.top }
            val cand = exact ?: loose
            if (cand == null) {
                log("attempt " + (attempt + 1) + " 没找到用户行(ocr=" + lines.size + ")")
                delay(1400)
                return@repeat
            }
            log(
                "tap user " + cand.text.take(12) + " @" + cand.rect.centerX() + "," + cand.rect.centerY() +
                    (if (exact != null) " [精确]" else " [包含]"),
            )
            // 顺手把这条结果行的抖音号记下来(在名字下面一两行),后面用它核对身份
            val id = lines
                .filter { it.text.contains("抖音号") && it.rect.top > cand.rect.top && it.rect.top - cand.rect.top < 220 }
                .firstOrNull()
                ?.text?.substringAfter("抖音号")?.trim()?.trimStart(':','：')?.trim()
            tap(a11y, cand.rect.centerX(), cand.rect.centerY())
            return true to id
        }
        return false to null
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

    /** 主页上的抖音号(资料卡里「抖音号: xxx」那一行)。 */
    private suspend fun douyinId(a11y: ScreenAccessibility, app: Context, geo: ScreenGeo.Geo): String? =
        ocr(a11y, app, geo)
            .firstOrNull { it.text.contains("抖音号") }
            ?.text
            ?.substringAfter("抖音号")
            ?.trim()
            ?.trimStart(':', '：')
            ?.trim()
            ?.takeIf { it.isNotEmpty() }

    /**
     * 抖音号比对。
     * OCR 常在末尾多吃一个字符(CHAROTTE11 → CHAROTTE110,复制图标被认成数字),
     * 还会把 1/l/I、0/O 认混(hgl1234561ingD vs hgl123456ling)。
     * 所以先把易混字符归一,再比字母数字部分,允许前缀包含与 1 字符误差。
     */
    private fun sameId(a: String, b: String): Boolean {
        fun norm(s: String) = s.filter { it.isLetterOrDigit() || it == '_' }
            .uppercase()
            .replace('L', '1')
            .replace('I', '1')
            .replace('O', '0')
        val x = norm(a)
        val y = norm(b)
        if (x.isEmpty() || y.isEmpty()) return false
        if (x == y) return true
        if (x.startsWith(y) || y.startsWith(x)) return true
        // OCR 会吃掉/多写一个字符(实测 hgl1234561ingD → hgl123456ing,少了一个 1),
        // 长号允许 2 个字符误差,短号仍只允许 1 个,免得把两个人认成同一个。
        val tolerance = if (minOf(x.length, y.length) >= 8) 2 else 1
        return editDistance(x, y) <= tolerance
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
