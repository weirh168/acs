package com.wangzan101.mika.douyin

import android.content.Context
import android.view.accessibility.AccessibilityNodeInfo
import com.wangzan101.mika.cap.phone.a11y.ScreenAccessibility
import com.wangzan101.mika.cap.phone.a11y.ScreenGeo
import com.wangzan101.mika.task.ReminderLog
import kotlinx.coroutines.delay
import kotlinx.coroutines.withTimeoutOrNull

/**
 * 小红书:采评论 / 关注 / 点赞 / 评论。
 *
 * 一条笔记的进入方式:搜索作者名 → 用户 tab → 点那一行 → 主页 → 点第一条笔记卡片。
 * 为什么要这么绕:小红书不给笔记 id(信息流和主页卡片的 desc 里都没有),所以只能"从人找到笔记"。
 * 好处是过程中**每一步都能核对身份**(用户名、小红书号都存在节点里),不会点错人。
 */
object XhsFlow {

    data class Note(val title: String, val author: String, val likes: Int)

    data class Comment(val user: String, val text: String, val meta: String)

    // ---------- 找到某个人的主页 ----------

    data class Profile(val name: String, val redId: String, val fans: String, val notes: List<Note>, val totalNotes: Int = -1)

    /** 搜名字 → 用户 tab → 点那一行 → 读主页。失败返回 null。 */
    suspend fun openProfile(context: Context, name: String): Profile? {
        val app = context.applicationContext
        fun log(s: String) = Xhs.log(app, s)
        val a11y = Xhs.a11y() ?: return null
        log("step1 无障碍 ok")
        if (!Xhs.ensureForeground(app)) return null
        log("step2 前台 ok pkg=" + Xhs.currentPkg())

        Xhs.openSearch(app, name)
        delay(4000)
        // 切「用户」tab
        val tab = Xhs.findByText(Xhs.root(), "用户")
        log("step3 用户tab=" + (tab != null))
        if (tab == null) {
            log("没找到「用户」tab")
            return null
        }
        Xhs.click(a11y, tab)
        log("step4 点完tab")
        delay(3500)

        // 找到名字那一行
        val root = Xhs.root() ?: return null
        val nameNode = Xhs.collect(root) { n ->
            val t = Xhs.texts(n)
            t.isNotEmpty() && (t == name || (t.contains(name) && t.length <= name.length + 8))
        }.firstOrNull { n ->
            // 用户行:同一行附近应该有「粉丝」或「小红书号」
            true
        }
        if (nameNode == null) {
            log("搜索结果里没有「" + name + "」")
            return null
        }
        log("step5 找到名字节点,准备点进去")
        // 用节点 ACTION_CLICK(往可点祖先找),不用坐标手势 ——
        // 实测 a11y.taps 在小红书上会卡住不回调(抖音那边是偶发,这里更明显)
        Xhs.click(a11y, nameNode)
        delay(4000)
        log("step6 已点进主页 pkg=" + Xhs.currentPkg())

        // 主页笔记卡片要等一会儿才渲染出来:最多等 9 秒
        var prof = Xhs.root()
        repeat(15) {
            val cards = prof?.let { Xhs.collect(it, 400) { n -> isCard(Xhs.desc(n)) } }.orEmpty()
            if (cards.isNotEmpty()) return@repeat
            delay(600)
            prof = Xhs.root()
        }
        prof = prof ?: return null
        val texts = Xhs.collect(prof, 300) { n -> Xhs.texts(n).isNotEmpty() }.map { Xhs.texts(it) }
        val redId = Xhs.collect(prof, 300) { n -> Xhs.texts(n).startsWith("小红书号") }
            .map { Xhs.texts(it).substringAfter("：").substringAfter(":").trim() }
            .firstOrNull().orEmpty()
        if (texts.none { it == name || it.contains(name) }) {
            log("主页名字对不上:" + texts.take(6).joinToString("|"))
            return null
        }
        // 主页笔记卡片:desc 形如「笔记,<标题>,来自<作者>,<N>赞」
        val notes = Xhs.collect(prof, 300) { n -> isCard(Xhs.desc(n)) }
            .mapNotNull { parseNote(Xhs.desc(it)) }
            .take(6)
        // 主页还有「N条原创内容」,这就是作品总数(追踪新作品用)
        val total = texts.firstOrNull { it.contains("条原创内容") }
            ?.let { Regex("(\\d+)\\s*条原创内容").find(it)?.groupValues?.getOrNull(1)?.toIntOrNull() }
            ?: -1
        log("打开主页:" + name + " 号=" + redId + " 笔记卡=" + notes.size + " 总数=" + total)
        return Profile(name, redId, "", notes, total)
    }

    /** 卡片 desc 的前缀有两种:「笔记,…」和「视频,…」(视频笔记)。 */
    fun isCard(desc: String): Boolean = desc.startsWith("笔记,") || desc.startsWith("视频,")

    /** 解析「笔记,<标题>,来自<作者>,<N>赞」或「视频,<标题>,来自<作者>,<N>赞」。 */
    fun parseNote(desc: String): Note? {
        val body = desc.removePrefix("笔记,").removePrefix("视频,")
        val parts = body.split(",")
        if (parts.size < 3) return null
        val likesPart = parts.last().trim()
        val likes = Regex("(\\d+)\\s*赞").find(likesPart)?.groupValues?.getOrNull(1)?.toIntOrNull() ?: 0
        val author = parts.elementAtOrNull(parts.size - 2)?.removePrefix("来自")?.trim().orEmpty()
        val title = parts.dropLast(2).joinToString(",").trim()
        if (title.isEmpty()) return null
        return Note(title, author, likes)
    }

    // ---------- 采评论 ----------

    data class CollectResult(val ok: Boolean, val note: Note?, val comments: List<Comment>, val notes: String, val body: String = "")

    /** 打开某个人的第一条笔记,采评论。 */
    suspend fun collect(context: Context, authorName: String, limit: Int = 30): CollectResult {
        val app = context.applicationContext
        fun log(s: String) = Xhs.log(app, s)
        val a11y = Xhs.a11y() ?: return CollectResult(false, null, emptyList(), "无障碍没连上")

        val prof = openProfile(app, authorName)
            ?: return CollectResult(false, null, emptyList(), "没能打开「" + authorName + "」的主页")
        if (prof.notes.isEmpty()) return CollectResult(false, null, emptyList(), "主页没有可读的笔记卡片")

        // 点第一条笔记
        val root = Xhs.root() ?: return CollectResult(false, null, emptyList(), "读不到页面")
        val card = Xhs.collect(root) { n -> isCard(Xhs.desc(n)) }.firstOrNull()
        if (card == null) return CollectResult(false, null, emptyList(), "找不到笔记卡片")
        Xhs.click(a11y, card)
        delay(4000)

        val noteRoot = Xhs.root() ?: return CollectResult(false, null, emptyList(), "笔记页没打开")
        val allTexts = Xhs.collect(noteRoot, 400) { n -> Xhs.texts(n).isNotEmpty() }.map { Xhs.texts(it) }
        val author = if (allTexts.any { it == authorName }) authorName else allTexts.firstOrNull().orEmpty()
        val title = prof.notes.firstOrNull()?.title.orEmpty()
        val note = Note(title, author, prof.notes.firstOrNull()?.likes ?: 0)
        log("打开笔记:" + title.take(16) + " 作者=" + author)

        // 评论区要**主动点开**(笔记页默认只显示图片/视频,评论是收起的)
        val commentBtn = Xhs.findByDesc(noteRoot, "评论")
        if (commentBtn != null) {
            Xhs.click(a11y, commentBtn)
            log("点了评论按钮:" + Xhs.desc(commentBtn))
            delay(3000)
        } else {
            log("没找到评论按钮,可能评论已展开")
        }

        // 读评论:评论区里用户名是可点的 TextView,正文是它后面的节点,时间/地区是再后面
        val seen = LinkedHashMap<String, Comment>()
        var idle = 0
        var round = 0
        val geo = ScreenGeo.of(app)
        while (seen.size < limit && idle < 2 && round < 25) {
            round++
            val before = seen.size
            val r2 = Xhs.root()
            if (r2 != null) {
                for (c in readComments(r2)) {
                    val key = c.user + "|" + c.text
                    if (!seen.containsKey(key)) seen[key] = c
                    if (seen.size >= limit) break
                }
            }
            if (seen.size == before) idle++ else idle = 0
            if (seen.size >= limit) break
            Xhs.swipeUp(a11y, geo)
        }
        log("采到 " + seen.size + " 条评论(round=" + round + ")")
        // 笔记正文:详情页里最长的那段文字(排除评论、按钮、UI 文案)
        val body = allTexts
            .filter { it.length >= 20 && !it.contains("评论") && !it.contains("回复") && !it.contains("展开") }
            .maxByOrNull { it.length }
            .orEmpty()
        return CollectResult(
            seen.isNotEmpty(), note, seen.values.toList(),
            "采 " + seen.size + " 条评论(笔记:" + title.take(20) + ")",
            body,
        )
    }

    /**
     * 从一屏的节点里读评论。
     *
     * 结构(实测):用户名 TextView(可点)→ 正文 TextView → 「N小时前 地区 回复」TextView。
     * 所以按顺序扫:**正文后面紧跟一条 时间/地区/回复** 的才算一条评论。
     */
    internal fun readCommentsPublic(root: AccessibilityNodeInfo): List<Comment> = readComments(root)

    private fun readComments(root: AccessibilityNodeInfo): List<Comment> {
        val nodes = Xhs.collect(root, 500) { n -> Xhs.texts(n).isNotEmpty() }
        val out = mutableListOf<Comment>()
        val meta = Regex("(\\d+\\s*(分钟|小时|天)前|\\d{2}-\\d{2}).{0,12}(回复)?$")
        for (i in nodes.indices) {
            val body = Xhs.texts(nodes[i])
            if (body.isEmpty()) continue
            val nxt = nodes.getOrNull(i + 1)?.let { Xhs.texts(it) } ?: continue
            if (!meta.containsMatchIn(nxt)) continue
            // 正文再往前一个是用户名
            val user = nodes.getOrNull(i - 1)?.let { Xhs.texts(it) } ?: continue
            if (user.isEmpty() || user.length > 24 || user == body) continue
            // 用户名一般不带标点且不很长;正文至少 2 个字
            if (body.length < 2) continue
            out.add(Comment(user, body, nxt))
        }
        return out
    }

    // ---------- 关注 ----------

    data class ActionResult(val ok: Boolean, val summary: String)

    /** 搜名字 → 用户 tab → 点那一行的「关注」。 */
    suspend fun follow(context: Context, name: String): ActionResult {
        val app = context.applicationContext
        fun log(s: String) = Xhs.log(app, s)
        val a11y = Xhs.a11y() ?: return ActionResult(false, "无障碍没连上")
        if (!Xhs.ensureForeground(app)) return ActionResult(false, "小红书没能到前台")

        Xhs.openSearch(app, name)
        delay(4000)
        val tab = Xhs.findByText(Xhs.root(), "用户") ?: return ActionResult(false, "没找到「用户」tab")
        Xhs.click(a11y, tab)
        delay(3500)

        val root = Xhs.root() ?: return ActionResult(false, "读不到页面")
        // 用户行:名字节点 + 同一行右侧的「关注」
        val rows = Xhs.collect(root) { n -> Xhs.texts(n) == name || Xhs.texts(n) == "关注" }
        val nameNode = rows.firstOrNull { Xhs.texts(it) == name }
            ?: return ActionResult(false, "搜索结果里没有「" + name + "」")
        val nr = android.graphics.Rect()
        nameNode.getBoundsInScreen(nr)
        // 找同一水平线上的「关注」
        val followBtn = rows.filter { Xhs.texts(it) == "关注" }.firstOrNull { n ->
            val r = android.graphics.Rect()
            n.getBoundsInScreen(r)
            kotlin.math.abs(r.centerY() - nr.centerY()) < 80 && r.centerX() > nr.centerX()
        }
        if (followBtn == null) {
            if (Xhs.hasText(root, "已关注")) return ActionResult(true, "「" + name + "」已经是关注状态,没动")
            return ActionResult(false, "「" + name + "」这一行没找到关注按钮")
        }
        Xhs.click(a11y, followBtn)
        delay(2000)
        val after = Xhs.root()
        if (after != null && Xhs.hasText(after, "已关注")) {
            log("关注成功:" + name)
            return ActionResult(true, "已关注「" + name + "」")
        }
        log("关注没确认:" + name)
        return ActionResult(false, "点了关注但没确认到「已关注」,不敢当成功")
    }

    // ---------- 点赞 / 评论(当前笔记) ----------

    /**
     * 给当前打开着的笔记点赞。
     *
     * 两种情况:
     * - 图文笔记:有 `点赞 611` 这样的 desc,点完变 `已点赞6`,直接可读;
     * - 视频笔记:底部那排(说点什么/心/星/评论)是自绘的,**只有收藏和评论有 desc,点赞没有**。
     *   所以兜底:按可用区比例点心脏位置(0.56W / 0.925H),再用**红色像素占比**判断有没有变实心。
     */
    suspend fun like(context: Context): ActionResult {
        val app = context.applicationContext
        val a11y = Xhs.a11y() ?: return ActionResult(false, "无障碍没连上")
        val root = Xhs.root() ?: return ActionResult(false, "读不到页面")
        val liked = Xhs.findByDesc(root, "已点赞")
        if (liked != null) return ActionResult(false, "这条已经赞过了")

        val btn = Xhs.findByDesc(root, "点赞")
        if (btn != null) {
            val before = Xhs.desc(btn)
            if (!Xhs.click(a11y, btn)) return ActionResult(false, "点不动点赞按钮")
            delay(1500)
            val after = Xhs.root()?.let { Xhs.findByDesc(it, "已点赞") }
            return if (after != null) {
                ActionResult(true, "点赞成功(" + before + " → " + Xhs.desc(after) + ")")
            } else {
                ActionResult(false, "点了赞但状态没变")
            }
        }

        // 视频笔记:底部那排是自绘的,点赞没有节点。
        // 位置用**相邻节点推算**:心脏在「说点什么」输入框右边、「收藏」左边。
        // (固定比例不可靠 —— 输入框宽度随笔记变化,实测同一个人的两条笔记心脏位置差 100+ 像素)
        val root2 = Xhs.root() ?: return ActionResult(false, "读不到页面")
        val fav = Xhs.findByDesc(root2, "收藏")
        val box = Xhs.findByText(root2, "说点什么", exact = false)
            ?: Xhs.findByDesc(root2, "评论框")
        if (fav == null) return ActionResult(false, "没找到「收藏」按钮,推不出点赞位置")
        val fr = android.graphics.Rect()
        fav.getBoundsInScreen(fr)
        val br = android.graphics.Rect()
        box?.getBoundsInScreen(br)
        val heartX = if (br.width() > 0 && br.right < fr.left) (br.right + fr.left) / 2 else (fr.left - 110)
        val heartY = fr.centerY()
        val before = redRatio(a11y, heartX, heartY)
        // 已经是红心就**绝不能再点** —— 在小红书上点第二次是取消赞(实测把已经赞过的又取消了)
        if (before > 0.05) {
            return ActionResult(false, "这条已经是红心了(像素 " + fmt(before) + "),没重复点")
        }
        if (!Xhs.tap(a11y, heartX, heartY)) return ActionResult(false, "点不动心脏位置")
        delay(1800)
        val after = redRatio(a11y, heartX, heartY)
        ReminderLog.append(
            app, "xhs like: heart=(" + heartX + "," + heartY + ") box=" + br.right + " fav=" + fr.left +
                " pixel before=" + fmt(before) + " after=" + fmt(after),
        )
        return if (after > 0.05 && before < 0.03) {
            ActionResult(true, "点赞成功(红心像素 " + fmt(before) + " → " + fmt(after) + ")")
        } else if (after > 0.05) {
            ActionResult(false, "这条看起来已经是红心了,没重复点")
        } else {
            ActionResult(false, "点了心脏位置(" + heartX + "," + heartY + ")但没变红")
        }
    }

    private fun fmt(v: Double): String = String.format(java.util.Locale.US, "%.2f", v)

    /** 区域内小红书红的像素占比(用来判断红心是否点亮)。 */
    private suspend fun redRatio(a11y: ScreenAccessibility, cx: Int, cy: Int): Double {
        val shot = runCatching { a11y.takeMainScreenshot() }.getOrNull() ?: return 0.0
        if (shot !is ScreenAccessibility.MainShot.Ok) return 0.0
        val bmp = shot.bitmap
        var red = 0
        var total = 0
        var y = cy - 40
        while (y <= cy + 40) {
            var x = cx - 40
            while (x <= cx + 40) {
                if (x in 0 until bmp.width && y in 0 until bmp.height) {
                    val c = bmp.getPixel(x, y)
                    val r = c shr 16 and 0xFF
                    val g = c shr 8 and 0xFF
                    val b = c and 0xFF
                    if (r > 190 && g < 110 && b < 130) red++
                    total++
                }
                x += 4
            }
            y += 4
        }
        runCatching { bmp.recycle() }
        return if (total > 0) red.toDouble() / total else 0.0
    }

    /** 给当前笔记发评论。 */
    suspend fun comment(context: Context, text: String): ActionResult {
        val a11y = Xhs.a11y() ?: return ActionResult(false, "无障碍没连上")
        if (text.trim().length < 4) return ActionResult(false, "评论太短,不敢发")
        val root = Xhs.root() ?: return ActionResult(false, "读不到页面")
        // 评论框有几种形态:收起时「说点什么…」,输入面板里「有话要说,快来评论」,或者是 EditText 本身
        val box = Xhs.findByDesc(root, "评论框")
            ?: Xhs.findByText(root, "说点什么", exact = false)
            ?: Xhs.findByText(root, "有话要说", exact = false)
            ?: Xhs.collect(root) { n -> runCatching { n.isEditable }.getOrDefault(false) }.firstOrNull()
            ?: return ActionResult(false, "没找到评论框")
        Xhs.click(a11y, box)
        delay(1800)
        // 输入
        val r2 = Xhs.root() ?: return ActionResult(false, "输入框没出来")
        val edit = Xhs.collect(r2) { n -> runCatching { n.isEditable }.getOrDefault(false) }.firstOrNull()
            ?: return ActionResult(false, "没找到可编辑的输入框")
        val args = android.os.Bundle()
        args.putCharSequence(
            AccessibilityNodeInfo.ACTION_ARGUMENT_SET_TEXT_CHARSEQUENCE, text.trim(),
        )
        val typed = runCatching {
            edit.performAction(AccessibilityNodeInfo.ACTION_SET_TEXT, args)
        }.getOrDefault(false)
        if (!typed) return ActionResult(false, "文字没能写进输入框")
        delay(1200)
        val r3 = Xhs.root() ?: return ActionResult(false, "发送前读不到页面")
        val send = Xhs.findByText(r3, "发送")
            ?: return ActionResult(false, "没找到「发送」按钮")
        if (!Xhs.click(a11y, send)) return ActionResult(false, "点不动「发送」")
        delay(2500)
        // 核对:评论区里出现这条文字
        val ok = Xhs.root()?.let { Xhs.hasText(it, text.trim().take(10)) } == true
        return if (ok) ActionResult(true, "评论成功:「" + text.trim() + "」")
        else ActionResult(false, "点了发送但没在评论里看到内容,不确定发出去没有")
    }
}
