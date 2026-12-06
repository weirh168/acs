package com.wangzan101.mika.douyin

import android.content.Context
import android.content.Intent
import android.graphics.Rect
import android.view.accessibility.AccessibilityNodeInfo
import com.wangzan101.mika.cap.phone.a11y.PhoneOcr
import com.wangzan101.mika.core.uistate.VisibleTextLine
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
 * 给「关注的账号」点赞 / 写评论。
 *
 * 三条硬规矩(不是可选项):
 * 1. **只对白名单里的账号动手**。作者名从屏上认(OCR 读 "@xxx"),认出来不在名单里就直接返回;
 *    认不出作者名也算不动 —— 宁可不动,不能动错人。
 * 2. **频控**:点赞至少隔 20 秒、每天最多 20 次;评论至少隔 10 分钟、每天最多 3 条,
 *    而且评论要够长(太短像水军)。数字都是保守值。
 * 3. **写评论必须先给人看**。默认 dryRun=true:只把文字打进输入框、不点发送,
 *    人确认后才真发。
 *
 * 为什么走手机:开放接口的写操作(`comment create` 等)已经 28001056 下线,只能走 App。
 */
object DouyinEngage {

    private const val DOUYIN_PKG = "com.ss.android.ugc.aweme"
    private const val LOG = "douyin-engage.jsonl"

    data class Result(val ok: Boolean, val summary: String, val details: List<String> = emptyList())

    // ---------- 点赞 ----------

    suspend fun like(context: Context, video: String): Result {
        val app = context.applicationContext
        fun log(s: String) = ReminderLog.append(app, "douyin like: " + s)
        val a11y = ScreenAccessibility.instance.value ?: return Result(false, "无障碍没连上")
        val id = videoIdOf(video) ?: return Result(false, "认不出视频 id")

        if (!DouyinNav.ensureForeground(a11y, app)) return Result(false, "抖音没能到前台")
        openVideo(app, a11y, id)
        val geo = ScreenGeo.of(app)

        val author = authorName(a11y, app, geo)
        log("author=" + (author ?: "?"))
        if (author == null) return Result(false, "认不出这条视频的作者名,为了不赞错人,我停下了")
        val target = DouyinWatch.match(app, author)
            ?: return Result(false, "「" + author + "」不在关注名单里,不动它")

        DouyinEngageGuard.check(target, like = true)?.let { return Result(false, it) }

        // 已经赞过就别再点(这一版抖音点第二次是取消,反而坏事):
        // 无障碍读不到状态,先用节点试,再退到像素(红心=已赞)
        val before = likeButtonState(a11y) ?: likedByPixel(a11y, geo)
        if (before == true) return Result(false, "这条已经赞过了(界面上是红心)")
        tapLike(a11y, geo)
        delay(1400)
        val after = likeButtonState(a11y) ?: likedByPixel(a11y, geo)
        if (after != true) {
            log("like state after tap=" + after)
            return Result(false, "点了赞但界面上没变成红心,不敢当成功")
        }
        DouyinWatch.record(app, target.name, like = true)
        writeLog(app, id, target.name, "like", "", "ok")
        return Result(true, "给「" + target.name + "」点了个赞")
    }

    // ---------- 写评论 ----------

    suspend fun comment(context: Context, video: String, text: String, dryRun: Boolean = true): Result {
        val app = context.applicationContext
        fun log(s: String) = ReminderLog.append(app, "douyin comment: " + s)
        val a11y = ScreenAccessibility.instance.value ?: return Result(false, "无障碍没连上")
        val id = videoIdOf(video) ?: return Result(false, "认不出视频 id")
        val body = text.trim()
        if (body.length < DouyinEngageGuard.COMMENT_MIN_CHARS) {
            return Result(false, "评论太短(" + body.length + " 字),少于 " + DouyinEngageGuard.COMMENT_MIN_CHARS + " 字容易被当成水军,不写")
        }

        if (!DouyinNav.ensureForeground(a11y, app)) return Result(false, "抖音没能到前台")
        openVideo(app, a11y, id)
        val geo = ScreenGeo.of(app)

        val author = authorName(a11y, app, geo) ?: videoText(app).first.takeIf { it.isNotBlank() }
        log("author=" + (author ?: "?"))
        if (author == null) return Result(false, "认不出这条视频的作者名,为了不评错人,我停下了")
        val target = DouyinWatch.match(app, author)
            ?: return Result(false, "「" + author + "」不在关注名单里,不动它")

        DouyinEngageGuard.check(target, like = false)?.let { return Result(false, it) }

        // 打开评论面板
        if (!openCommentPanel(a11y, geo)) return Result(false, "没能打开评论区")
        if (!setCommentText(a11y, body)) return Result(false, "没找到评论输入框")

        if (dryRun) {
            log("dry-run, text typed but not sent")
            return Result(
                true,
                "已经把评论打到输入框里了,没点发送(dry-run):「" + body + "」",
                listOf("确认要发就再说一次,让我用 send=true 发出去"),
            )
        }

        if (!tapSend(a11y, geo)) return Result(false, "没找到「发送」按钮(节点和 OCR 都没有)")
        delay(2500)
        // 验证:自己的评论应该出现在列表里(或至少输入框被清空)
        val appeared = commentExists(a11y, body)
        if (!appeared) {
            log("send not confirmed")
            return Result(false, "点了发送但没在评论区看到这条内容,不确定发出去没有")
        }
        DouyinWatch.record(app, target.name, like = false)
        writeLog(app, id, target.name, "comment", body, "ok")
        return Result(true, "给「" + target.name + "」评论了:「" + body + "」")
    }

    // ---------- 内部 ----------

    private fun videoIdOf(input: String): String? =
        Regex("(\\d{18,20})").find(input.trim())?.groupValues?.get(1)

    private suspend fun openVideo(app: Context, a11y: ScreenAccessibility, id: String) {
        runCatching {
            app.startActivity(
                Intent(Intent.ACTION_VIEW, android.net.Uri.parse("snssdk1128://aweme/detail/" + id))
                    .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK),
            )
        }
        delay(6000)
        // 等进度条出现 = 视频页到了
        repeat(12) {
            val r = runCatching { a11y.rootInActiveWindow }.getOrNull()
            if (r != null && r.packageName?.toString() == DOUYIN_PKG && hasDesc(r, "进度条")) return
            delay(500)
        }
    }

    private fun hasDesc(n: AccessibilityNodeInfo?, d: String): Boolean {
        if (n == null) return false
        if (n.contentDescription?.toString()?.contains(d) == true) return true
        for (i in 0 until n.childCount) {
            if (hasDesc(runCatching { n.getChild(i) }.getOrNull(), d)) return true
        }
        return false
    }

    /**
     * 认作者名:视频页是无障碍黑洞,所以用 OCR 找 "@名字" 那一行(实测页面左下角就是 "@国翠儿 · 09月14日")。
     */
    /**
     * 读当前视频页的「作者 + 文案」——生成评论要用。
     * 抖音视频页的无障碍基本是空的,所以整屏 OCR:
     * 作者是 `@名字 · 日期` 那行,文案是它下面最长的那些行(排掉 UI 字样)。
     */
    /**
     * 读当前视频页的「作者 + 文案」——生成评论要用。
     *
     * 抖音视频页的无障碍基本是空的(而且视频一直在播,`uiautomator dump` 永远拿不到 idle 状态),
     * 所以只能整屏 OCR。以前按"最长行"猜文案,会抓到平台提示语(「疑似使用了 AI 生成技术」)
     * 和系统弹窗 —— 现在改成**按位置取**:
     *
     * 实测布局(左上角起算):
     *   @作者 · 09月14日        ← 锚点
     *   飞檐斗拱,一砖一瓦皆是东方风骨…   ← 正文就在锚点**正下方**,左侧一栏
     *   疑似使用了 AI 生成技术…  ← 提示语,在正文下面
     *   相关搜索·一巡
     *
     * 做法:找到 @ 那行的 y,取它下面一段、左侧区域的所有行(排除提示语/UI),按 y 拼起来。
     */
    suspend fun videoText(context: Context): Pair<String, String> {
        val a11y = ScreenAccessibility.instance.value ?: return "" to ""
        val shot = runCatching { a11y.takeMainScreenshot() }.getOrNull() ?: return "" to ""
        if (shot !is ScreenAccessibility.MainShot.Ok) return "" to ""
        val bmp = shot.bitmap
        val lines = runCatching { PhoneOcr.read(bmp) }.getOrNull().orEmpty()
        runCatching { bmp.recycle() }

        // bounds 是 0..999 的归一化坐标
        fun top(l: VisibleTextLine) = l.bounds.getOrNull(1) ?: 0
        fun left(l: VisibleTextLine) = l.bounds.getOrNull(0) ?: 0
        fun txt(l: VisibleTextLine) = l.text.trim()

        val anchor = lines.filter { txt(it).startsWith("@") }.minByOrNull { top(it) }
        val author = anchor?.let { l ->
            txt(l).removePrefix("@").split("·", " ").firstOrNull()?.trim().orEmpty()
        }.orEmpty()

        val ui = listOf(
            "疑似", "AI 生成", "AI生成", "甄别", "酌情", "展开", "相关搜", "抖音精选", "拍同款",
            "留下你的友善评论", "条评论", "大家都在", "全屏观看", "音乐", "合集", "下一集",
            "首页", "朋友", "消息", "搜索", "分享", "收藏", "评论", "点赞", "关注", "观看",
        )
        fun clean(t: String): Boolean =
            t.length >= 4 && ui.none { t.contains(it) } &&
                t.count { it in '\u4e00'..'\u9fa5' } * 1.0 / t.length >= 0.5

        val caption = if (anchor != null) {
            val ay = top(anchor)
            lines
                .filter { top(it) > ay && top(it) < ay + 140 }   // 锚点下方一段(≈330px)
                .filter { left(it) < 700 }                        // 左侧文本栏
                .filter { clean(txt(it)) }
                .sortedBy { top(it) }
                .joinToString("") { txt(it) }
        } else {
            // 没找到 @ 锚点(有时 OCR 认不出):退化成"左侧中段最像正文的几行"
            lines
                .filter { top(it) in 550..750 && left(it) < 700 }
                .filter { clean(txt(it)) }
                .sortedBy { top(it) }
                .joinToString("") { txt(it) }
        }

        ReminderLog.append(
            context.applicationContext,
            "douyin video-text: author=" + author + " anchorY=" + (anchor?.let { top(it) } ?: -1) +
                " caption=" + caption.take(90),
        )
        return author to caption
    }

    private suspend fun authorName(a11y: ScreenAccessibility, app: Context, geo: ScreenGeo.Geo): String? {
        val shot = runCatching { a11y.takeMainScreenshot() }.getOrNull() ?: return null
        if (shot !is ScreenAccessibility.MainShot.Ok) return null
        val bmp = shot.bitmap
        val lines = runCatching { PhoneOcr.read(bmp) }.getOrNull()
        runCatching { bmp.recycle() }
        val candidates = lines.orEmpty()
            .map { it.text.trim() }
            .filter { it.startsWith("@") && it.length in 2..40 }
        val raw = candidates.firstOrNull() ?: return null
        // "@国翠儿 · 09月14日" → "国翠儿";OCR 有时把日期粘上来("国翠儿094日"),从第一个数字处截断
        var name = raw.removePrefix("@")
            .split("·", " ", "\u00a0")
            .firstOrNull { it.isNotBlank() }
            ?.trim()
            .orEmpty()
        val cut = name.indexOfFirst { !(it in '一'..'龥' || it.isLetterOrDigit()) }
        if (cut > 0) name = name.substring(0, cut).trim()
        return name.takeIf { it.isNotEmpty() }
    }

    /** 赞按钮当前状态:true=已赞,false=未赞,null=认不出。 */
    private fun likeButtonState(a11y: ScreenAccessibility): Boolean? {
        val root = runCatching { a11y.rootInActiveWindow }.getOrNull() ?: return null
        val descs = mutableListOf<String>()
        fun walk(n: AccessibilityNodeInfo?, d: Int) {
            if (n == null || d > 20) return
            n.contentDescription?.toString()?.let { descs.add(it) }
            n.text?.toString()?.let { descs.add(it) }
            for (i in 0 until n.childCount) walk(runCatching { n.getChild(i) }.getOrNull(), d + 1)
        }
        walk(root, 0)
        return when {
            descs.any { it.contains("已赞") } -> true
            descs.any { it.trim() == "赞" || it.startsWith("赞,") || it.startsWith("赞 ") } -> false
            else -> null
        }
    }

    /**
     * 用像素判断有没有赞过:这一版抖音的赞按钮**不暴露无障碍状态**(实测读出来是 null),
     * 只能看图标颜色 —— 未赞是白色描边,已赞是红色实心。区域从 ScreenGeo 算,换机型也跟着走。
     */
    private suspend fun likedByPixel(a11y: ScreenAccessibility, geo: ScreenGeo.Geo): Boolean? {
        val shot = runCatching { a11y.takeMainScreenshot() }.getOrNull() ?: return null
        if (shot !is ScreenAccessibility.MainShot.Ok) return null
        val bmp = shot.bitmap
        return try {
            val sx = bmp.width.toFloat() / geo.width.coerceAtLeast(1)
            val sy = bmp.height.toFloat() / geo.height.coerceAtLeast(1)
            val (cx, cy) = geo.at(0.91f, 0.473f)
            val half = (geo.width * 0.045f).toInt().coerceAtLeast(20)
            var red = 0
            var total = 0
            var y = (cy - half)
            while (y <= cy + half) {
                var x = (cx - half)
                while (x <= cx + half) {
                    val px = (x * sx).toInt()
                    val py = (y * sy).toInt()
                    if (px in 0 until bmp.width && py in 0 until bmp.height) {
                        val c = bmp.getPixel(px, py)
                        val r = (c shr 16) and 0xFF
                        val g = (c shr 8) and 0xFF
                        val b = c and 0xFF
                        total++
                        // 抖音的已赞红:~#FE2C55,判据放宽一点,避免压到别的配色
                        if (r > 140 && r > g * 1.5 && r > b * 1.3) red++
                    }
                    x += 3
                }
                y += 3
            }
            if (total == 0) null else (red.toFloat() / total) > 0.06f
        } finally {
            runCatching { bmp.recycle() }
        }
    }

    private suspend fun tapLike(a11y: ScreenAccessibility, geo: ScreenGeo.Geo) {
        // 赞在右侧竖排第一个大按钮:实测 0.91W / 0.473H
        val (x, y) = geo.at(0.91f, 0.473f)
        withTimeoutOrNull(2_500) { a11y.taps(0, x.toFloat(), y.toFloat(), 1, 60, 0) }
    }

    private suspend fun openCommentPanel(a11y: ScreenAccessibility, geo: ScreenGeo.Geo): Boolean {
        val (x, y) = geo.at(0.91f, 0.545f)
        withTimeoutOrNull(2_500) { a11y.taps(0, x.toFloat(), y.toFloat(), 1, 60, 0) }
        repeat(10) {
            if (totalComments(a11y) > 0) return true
            delay(400)
        }
        return false
    }

    private fun totalComments(a11y: ScreenAccessibility): Int {
        val root = runCatching { a11y.rootInActiveWindow }.getOrNull() ?: return 0
        var n = 0
        fun walk(node: AccessibilityNodeInfo?, d: Int) {
            if (node == null || d > 20) return
            val t = node.text?.toString().orEmpty()
            if (t.endsWith("条评论")) Regex("(\\d+)").find(t)?.let { n = it.groupValues[1].toIntOrNull() ?: n }
            for (i in 0 until node.childCount) walk(runCatching { node.getChild(i) }.getOrNull(), d + 1)
        }
        walk(root, 0)
        return n
    }

    /** 把文字打进评论输入框:先点一下输入框进入编辑态(否则「发送」按钮不出现),再 ACTION_SET_TEXT。 */
    private suspend fun setCommentText(a11y: ScreenAccessibility, text: String): Boolean {
        val root = runCatching { a11y.rootInActiveWindow }.getOrNull() ?: return false
        val edit = findEditable(root, 0) ?: return false
        // 1) 点输入框:这是关键,不点它抖音不显示「发送」
        val r = Rect()
        edit.getBoundsInScreen(r)
        if (r.width() > 0) {
            withTimeoutOrNull(2_500) { a11y.taps(0, r.centerX().toFloat(), r.centerY().toFloat(), 1, 60, 0) }
            delay(1200)
        }
        // 2) 写文字
        val target = findEditable(runCatching { a11y.rootInActiveWindow }.getOrNull(), 0) ?: edit
        val args = android.os.Bundle()
        args.putCharSequence(AccessibilityNodeInfo.ACTION_ARGUMENT_SET_TEXT_CHARSEQUENCE, text)
        val ok = runCatching { target.performAction(AccessibilityNodeInfo.ACTION_SET_TEXT, args) }.getOrDefault(false)
        delay(800)
        return ok
    }

    private fun findEditable(n: AccessibilityNodeInfo?, d: Int): AccessibilityNodeInfo? {
        if (n == null || d > 20) return null
        if (n.isEditable) return n
        for (i in 0 until n.childCount) {
            findEditable(runCatching { n.getChild(i) }.getOrNull(), d + 1)?.let { return it }
        }
        return null
    }

    private suspend fun tapSend(a11y: ScreenAccessibility, geo: ScreenGeo.Geo): Boolean {
        // 1) 节点:找到「发送」后**沿父链点**(抖音的「发送」是个不可点的 TextView,直接点它没反应)
        repeat(6) {
            val root = runCatching { a11y.rootInActiveWindow }.getOrNull()
            val btn = root?.let { findText(it, listOf("发送"), 0) }
            if (btn != null) {
                if (clickNodeOrAncestor(btn)) {
                    delay(300)
                    return true
                }
                // 动作不行就用坐标兜底
                val r = Rect()
                btn.getBoundsInScreen(r)
                if (r.width() > 0) {
                    withTimeoutOrNull(2_500) { a11y.taps(0, r.centerX().toFloat(), r.centerY().toFloat(), 1, 60, 0) }
                    delay(300)
                    return true
                }
            }
            delay(500)
        }
        // 2) OCR:有些版本「发送」是自绘的
        val shot = runCatching { a11y.takeMainScreenshot() }.getOrNull()
        if (shot is ScreenAccessibility.MainShot.Ok) {
            val bmp = shot.bitmap
            val lines = runCatching { PhoneOcr.read(bmp) }.getOrNull()
            runCatching { bmp.recycle() }
            val hit = lines.orEmpty().firstOrNull { it.text.trim().contains("发送") }
            if (hit != null) {
                val b = hit.bounds
                if (b.size >= 4) {
                    val w = geo.width.toFloat()
                    val h = geo.height.toFloat()
                    val x = (b[0].coerceIn(0, 999) / 999f * w + b[2].coerceIn(0, 999) / 999f * w) / 2f
                    val y = (b[1].coerceIn(0, 999) / 999f * h + b[3].coerceIn(0, 999) / 999f * h) / 2f
                    withTimeoutOrNull(2_500) { a11y.taps(0, x, y, 1, 60, 0) }
                    delay(300)
                    return true
                }
            }
        }
        return false
    }

    /** 点节点;它自己不可点就往上找可点的父节点(最多 5 层)。 */
    private fun clickNodeOrAncestor(node: AccessibilityNodeInfo?): Boolean {
        var n = node
        var depth = 0
        while (n != null && depth < 5) {
            if (n.isClickable) {
                if (runCatching { n.performAction(AccessibilityNodeInfo.ACTION_CLICK) }.getOrDefault(false)) return true
            }
            n = runCatching { n.parent }.getOrNull()
            depth++
        }
        return false
    }

    private fun findText(n: AccessibilityNodeInfo?, labels: List<String>, d: Int): AccessibilityNodeInfo? {
        if (n == null || d > 20) return null
        val t = n.text?.toString()?.trim().orEmpty()
        val c = n.contentDescription?.toString()?.trim().orEmpty()
        if (labels.any { it == t || it == c || t.contains(it) }) return n
        for (i in 0 until n.childCount) {
            findText(runCatching { n.getChild(i) }.getOrNull(), labels, d + 1)?.let { return it }
        }
        return null
    }

    /**
     * 发出去没有:自己的评论应该出现在**评论列表**里。
     * 注意要**跳过输入框** —— 输入框里还留着同样的文字,不排除就会假成功(踩过这个坑)。
     */
    private fun commentExists(a11y: ScreenAccessibility, text: String): Boolean {
        val root = runCatching { a11y.rootInActiveWindow }.getOrNull() ?: return false
        val key = text.take(8)
        fun walk(n: AccessibilityNodeInfo?, d: Int): Boolean {
            if (n == null || d > 24) return false
            if (n.isEditable) return false
            val s = (n.text?.toString().orEmpty() + " " + n.contentDescription?.toString().orEmpty())
            if (s.contains(key)) return true
            for (i in 0 until n.childCount) {
                if (walk(runCatching { n.getChild(i) }.getOrNull(), d + 1)) return true
            }
            return false
        }
        return walk(root, 0)
    }

    private fun writeLog(context: Context, video: String, author: String, kind: String, text: String, result: String) {
        val dir = context.getExternalFilesDir(null) ?: context.filesDir
        dir.mkdirs()
        val at = SimpleDateFormat("yyyy-MM-dd HH:mm:ss", Locale.CHINA).format(Date())
        val o = JSONObject()
            .put("at", at)
            .put("video", video)
            .put("author", author)
            .put("kind", kind)
            .put("text", text)
            .put("result", result)
        runCatching { File(dir, LOG).appendText(o.toString() + "\n") }
    }
}
