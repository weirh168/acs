package com.wangzan101.mika.douyin

import android.content.Context
import android.graphics.Rect
import android.view.accessibility.AccessibilityNodeInfo
import com.wangzan101.mika.cap.phone.a11y.ScreenAccessibility
import com.wangzan101.mika.cap.phone.a11y.ScreenGeo
import com.wangzan101.mika.task.ReminderLog
import kotlinx.coroutines.delay
import kotlinx.coroutines.withTimeoutOrNull
import org.json.JSONArray
import org.json.JSONObject
import java.io.File

/**
 * 读「我 → 关注」列表。
 *
 * 为什么这块能做:关注列表页(FollowRelationTabActivity)的无障碍树是**完整**的 ——
 * 每个账号是整行 Button,contentDescription 就是账号名,旁边还有「已关注」「更多」。
 * 实测一次能读全(本机 6 个全读到)。
 *
 * 与之对比:评论区点某人头像进主页**不可行**(点击被评论行吃掉,会变成"展开回复"),
 * 而且别人主页的作品格同样读不到 —— 所以"从评论区反向找人"这条路只能到"名字"为止。
 */
object DouyinFollowing {

    private const val DOUYIN_PKG = "com.ss.android.ugc.aweme"

    data class Person(val name: String, val note: String = "")

    data class Result(val ok: Boolean, val people: List<Person>, val summary: String)

    suspend fun list(context: Context, limit: Int = 100): Result {
        val app = context.applicationContext
        fun log(s: String) = ReminderLog.append(app, "douyin following: " + s)
        val a11y = ScreenAccessibility.instance.value ?: return Result(false, emptyList(), "无障碍没连上")

        if (!DouyinNav.ensureForeground(a11y, app)) return Result(false, emptyList(), "抖音没能到前台")

        // 0) 先回首页:上一次操作可能停在任何页面,没底部导航时「我」必然点不到
        DouyinNav.goHome(a11y, app)

        // 1) 回「我」页
        if (!DouyinNav.tapLabel(a11y, app, "我", 6_000)) {
            return Result(false, emptyList(), "找不到底部「我」")
        }
        delay(2500)

        // 2) 点「关注」数字:它在资料卡第一行的第三列,按可用区比例点(这一页节点常是空的,不能靠找)
        val geo = ScreenGeo.of(app)
        val (x, y) = geo.at(0.405f, 0.292f)
        withTimeoutOrNull(2_500) { a11y.taps(0, x.toFloat(), y.toFloat(), 1, 60, 0) }
        delay(3500)

        // 3) 等关注列表页出现("我的关注" 或 有人名的行)
        var ready = false
        repeat(10) {
            val root = runCatching { a11y.rootInActiveWindow }.getOrNull()
            if (root != null && (hasText(root, "我的关注") || readPeople(root).isNotEmpty())) {
                ready = true
                return@repeat
            }
            delay(700)
        }
        if (!ready) return Result(false, emptyList(), "没能打开关注列表")

        // 4) 滚动读取
        val seen = LinkedHashMap<String, Person>()
        var idle = 0
        var round = 0
        while (seen.size < limit && idle < 2 && round < 20) {
            round++
            val before = seen.size
            val root = runCatching { a11y.rootInActiveWindow }.getOrNull()
            if (root != null) {
                for (p in readPeople(root)) {
                    if (!seen.containsKey(p.name)) seen[p.name] = p
                    if (seen.size >= limit) break
                }
            }
            if (seen.size == before) idle++ else idle = 0
            swipeUp(a11y, geo)
            delay(1200)
        }
        log("rounds=" + round + " people=" + seen.size)

        val names = seen.keys.toList()
        val summary = if (names.isEmpty()) {
            "没读到关注列表(这一页可能需要滑动或页面结构变了)"
        } else {
            "关注 " + names.size + " 人:\n" + names.joinToString("\n") { "- " + it }
        }
        return Result(names.isNotEmpty(), seen.values.toList(), summary)
    }

    /**
     * 从一屏里读出关注的人。
     * 关注列表每一行是整宽 Button,desc 就是名字;头像 Button 的 desc 以「头像」结尾,要排除。
     */
    /**
     * 从一屏里读出关注的人。
     * 关注列表每一行是整宽 Button,desc 就是名字;头像 Button 的 desc 以「头像」结尾,要排除。
     */
    /** 打开关注列表(我 → 关注数字)。给游走采集复用。 */
    suspend fun openList(context: Context): Boolean {
        val app = context.applicationContext
        val a11y = ScreenAccessibility.instance.value ?: return false
        // 先回首页:上一次操作可能把页面停在别人主页/视频详情,那里没有底部导航
        if (!DouyinNav.goHome(a11y, app)) return false
        if (!DouyinNav.tapLabel(a11y, app, "我", 6_000)) return false
        delay(2500)
        val geo = ScreenGeo.of(app)

        // 点「N关注」那个数字。
        // 以前按固定比例(0.405, 0.292)点 —— 主页布局一变就点空,连我们自己主页也点不进去。
        // 现在用 OCR:统计行常被读成一行(「2604.2万获赞438关注174.7万粉丝」),
        // 就按"关注"在这行里的字符位置折算横向坐标。
        var tapped = false
        val shot = runCatching { a11y.takeMainScreenshot() }.getOrNull()
        if (shot is ScreenAccessibility.MainShot.Ok) {
            val bmp = shot.bitmap
            val lines = runCatching { com.wangzan101.mika.cap.phone.a11y.PhoneOcr.read(bmp) }.getOrNull().orEmpty()
            runCatching { bmp.recycle() }
            val stats = lines.firstOrNull { l ->
                val t = l.text
                t.contains("关注") && (t.contains("粉丝") || t.contains("获赞") || t.contains("荻赞"))
            }
            if (stats != null) {
                val t = stats.text
                val idx = t.indexOf("关注").coerceAtLeast(0)
                val ratio = (idx + 0.5f) / t.length.toFloat()
                val b = stats.bounds
                if (b.size >= 4) {
                    val xN = b[0] + (b[2] - b[0]) * ratio
                    val yN = (b[1] + b[3]) / 2f
                    val (px, _) = geo.at(0f, 0f)
                    val (px2, _) = geo.at(999f, 999f)
                    val x = (xN / 999f * px2).toInt()
                    val y = (yN / 999f * geo.at(0f, 999f).second).toInt()
                    ReminderLog.append(app, "douyin openList: 统计行[" + t.take(24) + "] 点(" + x + "," + y + ")")
                    withTimeoutOrNull(2_500) { a11y.taps(0, x.toFloat(), y.toFloat(), 1, 60, 0) }
                    tapped = true
                }
            }
        }
        if (!tapped) {
            ReminderLog.append(app, "douyin openList: 没读到统计行,退回固定比例")
            val (x, y) = geo.at(0.405f, 0.292f)
            withTimeoutOrNull(2_500) { a11y.taps(0, x.toFloat(), y.toFloat(), 1, 60, 0) }
        }
        delay(3500)
        // 只认「我的关注」这个标题 —— 以前只要读到"整行 desc"就算成功,
        // 结果在**自己主页**上就把「私密作品」当成一个人读了出来(2026-12-06 踩到)。
        repeat(12) {
            val root = runCatching { a11y.rootInActiveWindow }.getOrNull()
            if (root != null && hasText(root, "我的关注")) {
                // 列表是懒加载的:再等它把行渲染出来(数量连续两次不变才认为稳定)
                // 要求**连续 3 次**数量相同才算稳定(实测只等 2 次会读到半截:9 人只拿到 5 人)
                var last = -1
                var same = 0
                repeat(16) {
                    val r2 = runCatching { a11y.rootInActiveWindow }.getOrNull()
                    val n = if (r2 == null) 0 else readPeople(r2).size
                    if (n > 0 && n == last) same++ else same = 0
                    last = n
                    if (n > 0 && same >= 2) return true
                    delay(700)
                }
                return true
            }
            delay(700)
        }
        return false
    }

    /** 当前屏上的人(给游走采集用)。 */
    fun current(): List<Person> {
        val a11y = ScreenAccessibility.instance.value ?: return emptyList()
        val root = runCatching { a11y.rootInActiveWindow }.getOrNull() ?: return emptyList()
        return readPeople(root)
    }

    /** 点某个人那一行,进他的主页。 */
    suspend fun tapPerson(name: String): Boolean {
        val a11y = ScreenAccessibility.instance.value ?: return false
        val root = runCatching { a11y.rootInActiveWindow }.getOrNull() ?: return false
        var hit: AccessibilityNodeInfo? = null
        fun walk(n: AccessibilityNodeInfo?, d: Int) {
            if (n == null || d > 26 || hit != null) return
            val desc = n.contentDescription?.toString()?.trim().orEmpty()
            if (desc.substringBefore(",").trim() == name) {
                val r = Rect()
                n.getBoundsInScreen(r)
                if (r.width() > 900) hit = n
            }
            for (i in 0 until n.childCount) walk(runCatching { n.getChild(i) }.getOrNull(), d + 1)
        }
        walk(root, 0)
        val node = hit ?: return false
        val r = Rect()
        node.getBoundsInScreen(r)
        withTimeoutOrNull(2_500) { a11y.taps(0, r.centerX().toFloat(), r.centerY().toFloat(), 1, 60, 0) }
        delay(3000)
        return true
    }
    /**
     * 关注列表页里那些"看起来像一个人"的界面行,必须排除。
     *
     * 注意只能**精确匹配**:行描述里经常带附加信息(「太阳东升,3个作品未看」「仙桃,5个群聊」),
     * 早先这里用 contains("作品") 过滤,结果把「3个作品未看」的行全误杀,9 个人只读出 1 个。
     */
    private val UI_ROWS = setOf(
        "私密作品", "添加朋友", "一起去看看", "我的关注", "搜索用户", "综合排序", "粉丝指数",
        "全部", "互关", "粉丝", "更新", "直播", "橱窗", "商品橱窗", "推荐", "可能认识",
    )

    fun readPeople(root: AccessibilityNodeInfo): List<Person> {
        val out = mutableListOf<Person>()
        fun walk(n: AccessibilityNodeInfo?, d: Int) {
            if (n == null || d > 26) return
            val desc = n.contentDescription?.toString()?.trim().orEmpty()
            if (desc.isNotEmpty()) {
                val r = Rect()
                n.getBoundsInScreen(r)
                val fullRow = r.width() > 900 && r.height() in 150..400
                val uiRow = desc in UI_ROWS
                if (fullRow && !uiRow && !desc.endsWith("头像") && !desc.contains("已关注") && desc.length in 1..40) {
                    // 行描述可能带附加信息(「布可星球博物世界,5个群聊」),名字只取逗号前
                    out.add(Person(desc.substringBefore(",").trim()))
                }
            }
            for (i in 0 until n.childCount) walk(runCatching { n.getChild(i) }.getOrNull(), d + 1)
        }
        walk(root, 0)
        return out.distinctBy { it.name }
    }

    private fun hasText(root: AccessibilityNodeInfo, text: String): Boolean {
        if (root.text?.toString()?.contains(text) == true) return true
        for (i in 0 until root.childCount) {
            if (hasText(runCatching { root.getChild(i) }.getOrNull() ?: continue, text)) return true
        }
        return false
    }

    private suspend fun swipeUp(a11y: ScreenAccessibility, geo: ScreenGeo.Geo) {
        val cx = geo.at(0.5f, 0f).first.toFloat()
        val fromY = geo.at(0f, 0.7f).second.toFloat()
        val toY = geo.at(0f, 0.35f).second.toFloat()
        val path = android.graphics.Path().apply { moveTo(cx, fromY); lineTo(cx, toY) }
        withTimeoutOrNull(2_500) { a11y.gesture(0, path, 300) }
    }
}

/**
 * 从评论台账里挑出「有料评论」的作者,存成候选账号名单。
 *
 * 这是"从评论区反向找"唯一走得通的做法:评论节点的 desc 里本来就有用户名和内容,
 * 点进他们主页不行(会被当成展开回复),但**名字和理由能留下来** ——
 * 以后在别处刷到他们的视频,拿名字去关注名单就能对上。
 */
object DouyinCandidates {

    private const val FILE = "douyin-candidates.json"

    data class Candidate(val name: String, val reason: String, val video: String, val date: String)

    private fun file(context: Context): File {
        val dir = context.getExternalFilesDir(null) ?: context.filesDir
        dir.mkdirs()
        return File(dir, FILE)
    }

    /** 从台账里挑有料的评论者(同一个人的多条只留最长那条当理由)。 */
    fun harvest(context: Context, videoId: String? = null, minLength: Int = 8): List<Candidate> {
        val dir = context.getExternalFilesDir(null) ?: context.filesDir
        val ledger = File(dir, "douyin-comments.jsonl")
        if (!ledger.exists()) return emptyList()
        val best = LinkedHashMap<String, Candidate>()
        for (line in runCatching { ledger.readLines() }.getOrDefault(emptyList())) {
            if (line.isBlank()) continue
            val o = runCatching { JSONObject(line) }.getOrNull() ?: continue
            val v = o.optString("video")
            if (videoId != null && v != videoId) continue
            val user = o.optString("user").trim()
            val text = o.optString("text").trim()
            if (user.isEmpty() || text.isEmpty()) continue
            if (o.optBoolean("author")) continue
            if (o.optBoolean("self")) continue   // 自己发的评论不算候选
            if (!CommentQuality.isMeaningful(text)) continue
            val body = CommentQuality.plain(text)
            if (body.length < minLength) continue
            val cur = best[user]
            if (cur == null || body.length > cur.reason.length) {
                best[user] = Candidate(user, body, v, o.optString("date"))
            }
        }
        val list = best.values.toList()
        save(context, list)
        return list
    }

    private fun save(context: Context, list: List<Candidate>) {
        val arr = JSONArray()
        for (c in list) {
            arr.put(
                JSONObject()
                    .put("name", c.name)
                    .put("reason", c.reason)
                    .put("video", c.video)
                    .put("date", c.date),
            )
        }
        runCatching { file(context).writeText(arr.toString()) }
    }

    fun describe(list: List<Candidate>): String {
        if (list.isEmpty()) return "台账里没有有料的评论者(评论太水)"
        val sb = StringBuilder("候选账号 " + list.size + " 个(来自评论区,评论有料):\n")
        for (c in list) {
            sb.append("- ").append(c.name).append(":")
            sb.append(c.reason.take(30))
            if (c.date.isNotBlank()) sb.append(" [").append(c.date).append("]")
            sb.append('\n')
        }
        return sb.toString()
    }
}
