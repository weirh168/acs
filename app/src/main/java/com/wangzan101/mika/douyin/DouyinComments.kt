package com.wangzan101.mika.douyin

import android.content.Context
import android.content.Intent
import android.graphics.Rect
import android.view.accessibility.AccessibilityNodeInfo
import com.wangzan101.mika.cap.phone.a11y.ScreenAccessibility
import com.wangzan101.mika.cap.phone.a11y.ScreenGeo
import com.wangzan101.mika.task.ReminderLog
import kotlinx.coroutines.delay
import kotlinx.coroutines.withTimeoutOrNull
import org.json.JSONObject
import java.io.File
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

/**
 * 采集某条视频的评论区,存成台账。
 *
 * 为什么走手机:开放平台的 `comment list` 已经下线(28001056),但**评论区的无障碍节点是全的**
 * —— 每条评论是一个 FrameLayout,contentDescription 里就是"用户名,评论内容,日期"。
 * 所以从手机读比调接口更靠谱,也不用 OCR。
 *
 * 只读不写:只滚动和读节点,不发评论、不点赞、不关注。
 * 聚类不在这里做 —— 台账交给模型,算法不进代码。
 */
object DouyinComments {

    private const val DOUYIN_PKG = "com.ss.android.ugc.aweme"
    private const val LEDGER = "douyin-comments.jsonl"

    data class Comment(val user: String, val text: String, val date: String, val author: Boolean, val self: Boolean = false)

    data class Result(
        val ok: Boolean,
        val total: Int,
        val collected: Int,
        val ledger: String,
        val notes: List<String>,
        val sample: List<Comment>,
        /** 质量闸报告:有效评论占比,太低就提示换一条。 */
        val quality: CommentQuality.Report? = null,
    )

    suspend fun run(context: Context, video: String, limit: Int): Result {
        val app = context.applicationContext
        fun log(line: String) = ReminderLog.append(app, "douyin comments: " + line)
        val a11y = ScreenAccessibility.instance.value
            ?: return Result(false, 0, 0, "", listOf("无障碍没连上"), emptyList())

        val id = videoIdOf(video)
        if (id == null) {
            return Result(
                false, 0, 0, "",
                listOf("认不出视频 id;请给 www.douyin.com/video/<数字> 这种链接,或直接给数字 id"), emptyList(),
            )
        }

        if (!DouyinNav.ensureForeground(a11y, app)) {
            return Result(false, 0, 0, "", listOf("抖音没能到前台,我停下没动"), emptyList())
        }

        // 用 deeplink 直接打开这条视频(比在信息流里翻稳)
        runCatching {
            app.startActivity(
                Intent(Intent.ACTION_VIEW, android.net.Uri.parse("snssdk1128://aweme/detail/" + id))
                    .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK),
            )
        }
        delay(6000)
        log("opened video " + id)

        val geo = ScreenGeo.of(app)
        log("geo=" + geo)
        // 等视频页真的稳定下来(有进度条 = 视频页在了),再点评论
        var ready = false
        repeat(10) {
            val r = runCatching { a11y.rootInActiveWindow }.getOrNull()
            if (r != null && r.packageName?.toString() == DOUYIN_PKG) {
                val hasSeek = hasNodeDesc(r, "进度条")
                if (hasSeek) ready = true
            }
            if (ready) return@repeat
            delay(600)
        }
        log("video page ready=" + ready)
        // 点评论区:**点完必须验证**(看到「N条评论」才算开),验证不过就换另一种方式再试
        var opened = false
        for (attempt in 0 until 3) {
            tapCommentButton(a11y, geo, preferNode = attempt % 2 == 0)
            repeat(8) {
                if (commentTotal(a11y) > 0) { opened = true; return@repeat }
                delay(400)
            }
            if (opened) break
            log("attempt " + (attempt + 1) + " did not open comments")
            delay(600)
        }
        log("comment panel " + (if (opened) "opened" else "NOT opened"))
        if (!opened) {
            return Result(false, 0, 0, "", listOf("点了三次评论都没打开评论区(没看到「N条评论」)"), emptyList())
        }

        val totalCount = commentTotal(a11y)
        log("total=" + totalCount)
        val notes = mutableListOf<String>()
        if (totalCount > 0) notes.add("评论区共 " + totalCount + " 条")

        // 滚动采集:每轮读当前屏,连续两轮没有新内容就停
        val seen = LinkedHashMap<String, Comment>()
        var idle = 0
        var round = 0
        while (seen.size < limit && idle < 2 && round < 40) {
            round++
            val before = seen.size
            for (c in readScreen(a11y)) {
                val key = c.user + "|" + c.text
                if (!seen.containsKey(key)) seen[key] = c
                if (seen.size >= limit) break
            }
            log("round " + round + " have=" + seen.size)
            if (seen.size == before) idle++ else idle = 0
            if (seen.size >= limit) break
            val swiped = withTimeoutOrNull(2_500) { swipeUp(a11y, geo) }
            if (swiped == null) {
                log("swipe timeout, stop scrolling")
                notes.add("滚动卡住了,已停在 " + seen.size + " 条")
                break
            }
            delay(1500)
        }
        log("done rounds=" + round + " collected=" + seen.size)

        if (seen.isEmpty()) {
            return Result(false, totalCount, 0, "", notes + "这一屏没读到评论节点", emptyList())
        }

        val path = writeLedger(app, id, totalCount, seen.values.toList())
        notes.add("台账:" + File(path).name + "(" + seen.size + " 条)")
        // 质量闸:有效评论占比太低就提醒换一条,别拿噪声去聚类
        val quality = CommentQuality.report(seen.values.map { it.text })
        log("quality=" + quality.meaningful + "/" + quality.total + " low=" + quality.low)
        notes.add(quality.hint)
        return Result(true, totalCount, seen.size, path, notes, seen.values.take(5), quality)
    }

    /** 从 id 或链接里取出视频 id。 */
    private fun videoIdOf(input: String): String? {
        val m = Regex("(\\d{18,20})").find(input.trim())
        return m?.groupValues?.get(1)
    }

    private suspend fun tapCommentButton(a11y: ScreenAccessibility, geo: ScreenGeo.Geo, preferNode: Boolean = true): Boolean {
        // 节点:文字或描述里带「评论」的都试(有的版本是「评论」「评论,1847」)
        val node = if (preferNode) withTimeoutOrNull(1_500) { ScreenGeo.findText(a11y, "评论", contains = true) } else null
        if (node != null) {
            val r = Rect()
            node.getBoundsInScreen(r)
            if (r.width() > 0) {
                withTimeoutOrNull(2_500) {
                    a11y.taps(0, r.centerX().toFloat(), r.centerY().toFloat(), 1, 60, 0)
                }
                return true
            }
        }
        // 比例兜底:右侧竖排按钮,评论在「赞」下面一格
        val (x, y) = geo.at(0.91f, 0.545f)
        withTimeoutOrNull(2_500) { a11y.taps(0, x.toFloat(), y.toFloat(), 1, 60, 0) }
        return true
    }

    private fun hasNodeDesc(root: AccessibilityNodeInfo, desc: String): Boolean {
        if (root.contentDescription?.toString()?.contains(desc) == true) return true
        for (i in 0 until root.childCount) {
            val c = runCatching { root.getChild(i) }.getOrNull() ?: continue
            if (hasNodeDesc(c, desc)) return true
        }
        return false
    }

    private fun commentTotal(a11y: ScreenAccessibility): Int {
        val root = runCatching { a11y.rootInActiveWindow }.getOrNull() ?: return 0
        var total = 0
        fun walk(n: AccessibilityNodeInfo?, d: Int) {
            if (n == null || d > 20) return
            val t = n.text?.toString().orEmpty()
            if (t.endsWith("条评论")) {
                Regex("(\\d+)").find(t)?.let { total = it.groupValues[1].toIntOrNull() ?: total }
            }
            for (i in 0 until n.childCount) walk(runCatching { n.getChild(i) }.getOrNull(), d + 1)
        }
        walk(root, 0)
        return total
    }

    /** 读当前屏的评论节点。 */
    private fun readScreen(a11y: ScreenAccessibility): List<Comment> {
        val root = runCatching { a11y.rootInActiveWindow }.getOrNull() ?: return emptyList()
        val out = mutableListOf<Comment>()
        fun walk(n: AccessibilityNodeInfo?, d: Int) {
            if (n == null || d > 24) return
            val desc = n.contentDescription?.toString()?.trim().orEmpty()
            if (desc.isNotEmpty()) parse(desc)?.let { out.add(it) }
            for (i in 0 until n.childCount) walk(runCatching { n.getChild(i) }.getOrNull(), d + 1)
        }
        walk(root, 0)
        return out.distinctBy { it.user + "|" + it.text }
    }

    /**
     * 解析一条评论的 contentDescription。
     * 形态:"用户名,评论内容" / "用户名,评论内容,09-16" / "国翠儿,作者,还会继续努力,09-16"
     */
    /**
     * 解析一条评论的 contentDescription。
     * 实测形态:"用户名,评论内容,09-16, · 四川,回复 按钮,"
     * —— 除了用户名和内容,后面还跟着日期、地区(带 ·)、回复按钮,都得切掉。
     */
    private fun parse(desc: String): Comment? {
        val ui = listOf("未选中", "已选中", "插入图片", "留下你的友善评论吧", "放大评论区", "大家都在搜", "条评论", "关闭", "表情")
        if (ui.any { desc.contains(it) }) return null
        if (desc.length < 4 || !desc.contains(',')) return null

        val parts = desc.split(',').map { it.trim() }.filter { it.isNotEmpty() }
        if (parts.size < 2) return null
        val user = parts[0]
        if (user.isEmpty() || user.length > 40) return null
        if (Regex("^(赞|踩)\\d*$").matches(user)) return null

        var idx = 1
        var author = false
        var self = false
        // 第二段可能是身份标记:作者的评论是「作者」,自己发的是「我」——都跳过,别混进正文
        val tag = parts.getOrNull(idx)
        if (tag == "作者" || tag == "我") {
            author = tag == "作者"
            self = tag == "我"
            idx++
        }
        if (idx >= parts.size) return null

        val dateRegex = Regex("^\\d{2}-\\d{2}$|^\\d{4}-\\d{2}-\\d{2}$|^\\d+天前$|^\\d+小时前$|^\\d+分钟前$|^刚刚$")
        // 内容到「日期 / 地区 / 回复按钮」为止
        var stop = parts.size
        var date = ""
        for (i in idx until parts.size) {
            val p = parts[i]
            if (dateRegex.matches(p)) { stop = i; date = p; break }
            if (p.startsWith("·")) { stop = i; break }
            if (p == "回复" || p.startsWith("回复")) { stop = i; break }
        }
        val text = parts.subList(idx, stop).joinToString(",").trim()
        if (text.isEmpty()) return null
        return Comment(user, text, date, author, self)
    }
    private suspend fun swipeUp(a11y: ScreenAccessibility, geo: ScreenGeo.Geo) {
        val cx = geo.at(0.5f, 0f).first.toFloat()
        val fromY = geo.at(0f, 0.78f).second.toFloat()
        val toY = geo.at(0f, 0.42f).second.toFloat()
        val path = android.graphics.Path().apply {
            moveTo(cx, fromY)
            lineTo(cx, toY)
        }
        a11y.gesture(0, path, 320)
    }

    /**
     * 采集**当前已经打开**的那条视频的评论(游走采集用)。
     *
     * 和 [run] 的区别:这里没有视频 id(从主页盲点进去的,拿不到 id),
     * 所以台账里用 label(一般是作者名)当标识。
     * 返回 (采到的条数, 评论文本列表);打不开评论区返回 null。
     */
    suspend fun collectCurrent(app: Context, limit: Int, label: String = "current"): Pair<Int, List<String>>? {
        val a11y = ScreenAccessibility.instance.value ?: return null
        val geo = ScreenGeo.of(app)

        var opened = false
        for (attempt in 0 until 3) {
            if (attempt < 2) {
                tapCommentButton(a11y, geo, preferNode = attempt == 0)
            } else {
                // 最后一招:点底部「留下你的友善评论吧」那个输入框,它一定会把评论区拉起来
                val root = runCatching { a11y.rootInActiveWindow }.getOrNull()
                val edit = root?.let { firstEditable(it, 0) }
                if (edit != null) {
                    val r = android.graphics.Rect()
                    edit.getBoundsInScreen(r)
                    if (r.width() > 0) {
                        withTimeoutOrNull(2_500) {
                            a11y.taps(0, r.centerX().toFloat(), r.centerY().toFloat(), 1, 60, 0)
                        }
                    }
                }
            }
            repeat(10) {
                if (commentTotal(a11y) > 0) opened = true
                if (opened) return@repeat
                delay(400)
            }
            if (opened) break
        }
        if (!opened) return null

        val total = commentTotal(a11y)
        val seen = LinkedHashMap<String, Comment>()
        var idle = 0
        var round = 0
        while (seen.size < limit && idle < 2 && round < 30) {
            round++
            val before = seen.size
            for (c in readScreen(a11y)) {
                val key = c.user + "|" + c.text
                if (!seen.containsKey(key)) seen[key] = c
                if (seen.size >= limit) break
            }
            if (seen.size == before) idle++ else idle = 0
            if (seen.size >= limit) break
            val swiped = withTimeoutOrNull(2_500) { swipeUp(a11y, geo) }
            if (swiped == null) break
            delay(1500)
        }
        if (seen.isEmpty()) return null
        writeLedger(app, label, total, seen.values.toList())
        return seen.size to seen.values.map { it.text }
    }

    /** 找第一个可编辑节点(评论输入框)。 */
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

    /** 追加写台账:一行一条评论,带视频 id 和采集时间,方便按视频聚合。 */
    private fun writeLedger(context: Context, videoId: String, total: Int, items: List<Comment>): String {
        val dir = context.getExternalFilesDir(null) ?: context.filesDir
        dir.mkdirs()
        val f = File(dir, LEDGER)
        val at = SimpleDateFormat("yyyy-MM-dd HH:mm:ss", Locale.CHINA).format(Date())
        val sb = StringBuilder()
        for (c in items) {
            val o = JSONObject()
                .put("at", at)
                .put("video", videoId)
                .put("video_total", total)
                .put("user", c.user)
                .put("text", c.text)
                .put("date", c.date)
                .put("author", c.author)
                .put("self", c.self)
            sb.append(o.toString()).append('\n')
        }
        f.appendText(sb.toString())
        return f.absolutePath
    }

    /** 读台账:给模型做聚类用(按视频过滤,取最近 N 条)。 */
    fun ledger(context: Context, videoId: String?, limit: Int = 200): String {
        val dir = context.getExternalFilesDir(null) ?: context.filesDir
        val f = File(dir, LEDGER)
        if (!f.exists()) return "还没有评论台账"
        val rows = runCatching { f.readLines() }.getOrDefault(emptyList())
            .filter { it.isNotBlank() }
            .mapNotNull { runCatching { JSONObject(it) }.getOrNull() }
            .filter { videoId == null || it.optString("video") == videoId }
            .takeLast(limit)
        if (rows.isEmpty()) return "台账里没有这个视频的评论"
        val sb = StringBuilder("评论台账(" + rows.size + " 条):\n")
        for (o in rows) {
            sb.append("- ").append(o.optString("user")).append(": ").append(o.optString("text"))
            val d = o.optString("date")
            if (d.isNotBlank()) sb.append(" [").append(d).append("]")
            sb.append('\n')
        }
        return sb.toString()
    }
}
