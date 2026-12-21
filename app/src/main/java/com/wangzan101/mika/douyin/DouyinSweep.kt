package com.wangzan101.mika.douyin

import android.content.Context
import com.wangzan101.mika.cap.phone.a11y.PhoneOcr
import com.wangzan101.mika.cap.phone.a11y.ScreenAccessibility
import com.wangzan101.mika.cap.phone.a11y.ScreenGeo
import com.wangzan101.mika.task.ReminderLog
import kotlinx.coroutines.delay
import kotlinx.coroutines.withTimeoutOrNull

/**
 * 游走采集:顺着「关注列表」一个个进主页,盲点第一格,用 OCR 认作者是谁,
 * 对得上就采他那条视频的评论。
 *
 * 为什么要这么绕:抖音把"别人的作品列表"锁死了 ——
 * 主页作品格在无障碍里读不到(只能盲点),视频 id 也拿不到。
 * 但**评论区的节点是完整的**,所以只要能进到某条视频的详情页,
 * 就能靠 OCR 认出作者、再把评论采下来,台账里用作者名当标识。
 *
 * 安全:只碰关注列表里的人(这些是你自己关注过的);认错人立刻退出这一步。
 */
object DouyinSweep {

    data class Hit(val account: String, val author: String, val collected: Int, val meaningful: Int, val ratio: Double)

    data class Result(val ok: Boolean, val hits: List<Hit>, val summary: String)

    suspend fun run(context: Context, perAccountLimit: Int = 25, maxAccounts: Int = 6): Result {
        val app = context.applicationContext
        fun log(s: String) = ReminderLog.append(app, "douyin sweep: " + s)
        val a11y = ScreenAccessibility.instance.value ?: return Result(false, emptyList(), "无障碍没连上")

        if (!DouyinFollowing.openList(app)) {
            return Result(false, emptyList(), "没能打开关注列表")
        }
        val people = DouyinFollowing.current()
        if (people.isEmpty()) return Result(false, emptyList(), "关注列表里没读到人")
        log("accounts=" + people.size)

        val hits = mutableListOf<Hit>()
        val notes = mutableListOf<String>()
        for (person in people.take(maxAccounts)) {
            val name = person.name
            if (!DouyinFollowing.tapPerson(name)) {
                notes.add(name + ":点不进去")
                continue
            }
            val geo = ScreenGeo.of(app)
            DouyinNav.scrollToTop(a11y, app, rounds = 2)

            // 盲点第一格作品
            val cell = DouyinGrid.cells(a11y, geo, limit = 1).firstOrNull()
                ?: DouyinGrid.ratioCell(geo, 0, DouyinGrid.gridTopY(a11y, geo))
            log("open " + name + " tile at (" + cell.x + "," + cell.y + ") via=" + cell.via)
            // 盲点之后必须确认真的进了视频页(有进度条),否则再点一次;两次都不行就跳过
            var onDetail = false
            for (attempt in 0 until 2) {
                withTimeoutOrNull(2_500) { a11y.taps(0, cell.x.toFloat(), cell.y.toFloat(), 1, 60, 0) }
                delay(5000)
                val root = runCatching { a11y.rootInActiveWindow }.getOrNull()
                onDetail = root != null && hasDescDeep(root, "进度条")
                log("detail attempt " + (attempt + 1) + " onDetail=" + onDetail)
                if (onDetail) break
            }
            if (!onDetail) {
                notes.add(name + ":点开第一格没进到视频页,跳过")
                backToList(a11y, app)
                continue
            }

            // 认作者:对不上就退出,别采错人的评论
            val author = authorName(a11y, app)
            log("opened author=" + (author ?: "?"))
            if (author == null || !samePerson(name, author)) {
                notes.add(name + ":认到的作者是「" + (author ?: "?") + "」,对不上,跳过")
            backToList(a11y, app)
                continue
            }

            // 采评论(视频 id 拿不到,用作者名做台账标识)
            val collected = DouyinComments.collectCurrent(app, limit = perAccountLimit)
            if (collected != null) {
                val q = CommentQuality.report(collected.second)
                hits.add(Hit(name, author, collected.first, q.meaningful, q.ratio))
                notes.add(name + ":采 " + collected.first + " 条,有效 " + q.meaningful)
            } else {
                notes.add(name + ":没采到评论")
            }
            backToList(a11y, app)
        }

        val sb = StringBuilder()
        sb.append("游走采集完成:看了 ").append(people.take(maxAccounts).size).append(" 个关注账号\n")
        for (h in hits) {
            sb.append("- ").append(h.account).append(": ").append(h.collected).append(" 条,有效 ")
                .append(h.meaningful).append("(").append((h.ratio * 100).toInt()).append("%)\n")
        }
        if (hits.isEmpty()) sb.append("一个都没采到\n")
        for (n in notes) sb.append("· ").append(n).append('\n')
        return Result(hits.isNotEmpty(), hits, sb.toString())
    }

    /** 从视频页退回到作者主页(两次返回通常够)。 */
    /** 子树里有没有某个 contentDescription(用来确认「真的进了视频页」)。 */
    private fun hasDescDeep(n: android.view.accessibility.AccessibilityNodeInfo?, d: String): Boolean {
        if (n == null) return false
        if (n.contentDescription?.toString()?.contains(d) == true) return true
        for (i in 0 until n.childCount) {
            if (hasDescDeep(runCatching { n.getChild(i) }.getOrNull(), d)) return true
        }
        return false
    }

    /** 从视频/主页退回关注列表:先按返回,再用「读到人」校验,不行才重新打开。 */
    private suspend fun backToList(a11y: ScreenAccessibility, app: android.content.Context) {
        repeat(3) {
            runCatching {
                a11y.performGlobalAction(android.accessibilityservice.AccessibilityService.GLOBAL_ACTION_BACK)
            }
            kotlinx.coroutines.delay(900)
        }
        if (DouyinFollowing.current().isEmpty()) DouyinFollowing.openList(app)
    }

    private suspend fun backToProfile(a11y: ScreenAccessibility) {
        repeat(2) {
            runCatching {
                a11y.performGlobalAction(android.accessibilityservice.AccessibilityService.GLOBAL_ACTION_BACK)
            }
            delay(900)
        }
    }

    /** OCR 认作者名(视频页左下角 "@名字 · 日期")。取**屏幕最下面**那个 @ 行 —— 作者和标题都在底部。 */
    private suspend fun authorName(a11y: ScreenAccessibility, app: Context): String? {
        val shot = runCatching { a11y.takeMainScreenshot() }.getOrNull() ?: return null
        if (shot !is ScreenAccessibility.MainShot.Ok) return null
        val bmp = shot.bitmap
        val lines = runCatching { PhoneOcr.read(bmp) }.getOrNull()
        runCatching { bmp.recycle() }
        val at = lines.orEmpty()
            .filter { it.text.trim().startsWith("@") && it.text.trim().length in 2..40 }
            .maxByOrNull { if (it.bounds.size >= 4) it.bounds[3] else 0 }
            ?: return null
        var name = at.text.trim().removePrefix("@")
            .split("·", " ", "\u00a0")
            .firstOrNull { it.isNotBlank() }
            ?.trim()
            .orEmpty()
        val cut = name.indexOfFirst { !(it in '一'..'龥' || it.isLetter()) }
        if (cut > 0) name = name.substring(0, cut).trim()
        return name.takeIf { it.length >= 2 }
    }

    /**
     * 名字对得上:OCR 常把字认错(「博物」→「傅物」),所以用编辑距离判,
     * 不是严格相等。短名字(2-3 字)要求更紧,避免把「JL」这种噪声当成某人。
     */
    private fun samePerson(expected: String, got: String): Boolean {
        val a = clean(expected)
        val b = clean(got)
        if (a.isEmpty() || b.isEmpty()) return false
        if (a == b) return true
        val d = editDistance(a, b)
        return if (a.length >= 4 && b.length >= 4) {
            // 长名字:允许 2 个字的 OCR 误差
            d <= 2 || a.startsWith(b.take(3)) || b.startsWith(a.take(3)) || a.contains(b) || b.contains(a)
        } else {
            // 短名字:必须几乎完全一致
            d <= 1 && kotlin.math.abs(a.length - b.length) <= 1
        }
    }

    private fun clean(s: String): String =
        s.replace(Regex("[\\s\\u00a0·\\-_,，。()（）【】\\[\\]]"), "").trim()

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

/**
 * 关注同类优质账号。
 *
 * 来源只认「评论里有料的人」(douyin_candidates)——不是随便刷到谁就关注。
 * 频控:每次最多 3 个、两个之间至少 30 秒、每天最多 10 个。
 */
object DouyinFollow {

    const val DAY_MAX = 10
    const val GAP_MS = 30_000L

    data class Result(val ok: Boolean, val followed: List<String>, val summary: String)

    /** 在某人主页上点「关注」。返回是否点成功。 */
    suspend fun followOnProfile(context: Context, name: String): Boolean {
        val app = context.applicationContext
        val a11y = ScreenAccessibility.instance.value ?: return false
        val root = runCatching { a11y.rootInActiveWindow }.getOrNull() ?: return false
        // 已关注就别再点(点第二次是取关)
        if (hasDesc(root, "已关注")) {
            ReminderLog.append(app, "douyin follow: " + name + " 已经是关注状态")
            return false
        }
        val btn = findText(root, listOf("关注"), 0) ?: return false
        val r = android.graphics.Rect()
        btn.getBoundsInScreen(r)
        if (r.width() <= 0) return false
        withTimeoutOrNull(2_500) { a11y.taps(0, r.centerX().toFloat(), r.centerY().toFloat(), 1, 60, 0) }
        delay(1500)
        val ok = hasDesc(runCatching { a11y.rootInActiveWindow }.getOrNull(), "已关注")
        ReminderLog.append(app, "douyin follow: " + name + " -> " + (if (ok) "已关注" else "没确认"))
        return ok
    }

    private fun hasDesc(n: android.view.accessibility.AccessibilityNodeInfo?, d: String): Boolean {
        if (n == null) return false
        if (n.contentDescription?.toString()?.contains(d) == true) return true
        for (i in 0 until n.childCount) {
            if (hasDesc(runCatching { n.getChild(i) }.getOrNull(), d)) return true
        }
        return false
    }

    private fun findText(
        n: android.view.accessibility.AccessibilityNodeInfo?,
        labels: List<String>,
        depth: Int,
    ): android.view.accessibility.AccessibilityNodeInfo? {
        if (n == null || depth > 20) return null
        val t = n.text?.toString()?.trim().orEmpty()
        val c = n.contentDescription?.toString()?.trim().orEmpty()
        if (labels.any { it == t || it == c }) return n
        for (i in 0 until n.childCount) {
            findText(runCatching { n.getChild(i) }.getOrNull(), labels, depth + 1)?.let { return it }
        }
        return null
    }
}
