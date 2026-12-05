package com.wangzan101.mika.douyin

import android.content.Context
import com.wangzan101.mika.task.ReminderLog
import kotlinx.coroutines.delay

/**
 * 小红书一键流程:打开某人主页 → 进第一条笔记 → 点赞 → 采评论 → 质量闸 →(可选)评论。
 *
 * 和抖音那套的区别:这里**不需要 OCR、不需要像素判断**,
 * 因为小红书把状态都放在无障碍节点里(`点赞 5`→`已点赞6`、`已关注`、评论的用户名/正文/时间分开)。
 * 所以每一步都能拿到确凿的确认,失败也能说清是哪一步。
 */
object XhsPipeline {

    data class Result(val ok: Boolean, val summary: String)

    suspend fun run(
        context: Context,
        author: String,
        commentText: String? = null,
        doLike: Boolean = true,
        limit: Int = 20,
    ): Result {
        val app = context.applicationContext
        fun log(s: String) = ReminderLog.append(app, "xhs pipeline: " + s)
        val sb = StringBuilder()
        var anyAction = false

        // 1) 主页(顺便拿到作品总数,后面可以做新作品追踪)
        val prof = XhsFlow.openProfile(app, author)
        if (prof == null) {
            return Result(false, "全流程没跑起来:没能打开「" + author + "」的主页")
        }
        sb.append("【主页】").append(prof.name).append(" 小红书号 ").append(prof.redId)
        if (prof.totalNotes >= 0) sb.append(",作品 ").append(prof.totalNotes).append(" 条")
        sb.append(",首屏卡片 ").append(prof.notes.size).append(" 条\n")
        if (prof.notes.isNotEmpty()) {
            sb.append("  最新:").append(prof.notes.first().title.take(28))
            sb.append("(").append(prof.notes.first().likes).append(" 赞)\n")
        }

        // 2) 进第一条笔记
        val a11y = Xhs.a11y()
        val root = Xhs.root()
        val card = root?.let { Xhs.collect(it) { n -> XhsFlow.isCard(Xhs.desc(n)) } }?.firstOrNull()
        if (a11y == null || card == null) {
            return Result(false, sb.append("【笔记】没找到可点开的笔记卡片").toString())
        }
        Xhs.click(a11y, card)
        delay(4000)
        val noteRoot = Xhs.root()
        val noteTitle = prof.notes.firstOrNull()?.title.orEmpty()
        sb.append("【笔记】已打开:").append(noteTitle.take(26)).append('\n')
        // 正文(生成评论要用):详情页里最长的那段文字,排掉按钮/UI
        val noteBody = runCatching {
            Xhs.collect(noteRoot, 300) { n -> Xhs.texts(n).length >= 20 }
                .map { Xhs.texts(it) }
                .filter { b -> !b.contains("评论") && !b.contains("回复") && !b.contains("展开") && b != noteTitle }
                .maxByOrNull { it.length }
                .orEmpty()
        }.getOrDefault("")

        // 3) 点赞
        if (doLike) {
            val l = XhsFlow.like(app)
            if (l.ok) anyAction = true
            sb.append("【点赞】").append(l.summary).append('\n')
            log("like ok=" + l.ok + " " + l.summary)
            delay(1500)
        }

        // 4) 打开评论区并采集
        val btn = noteRoot?.let { Xhs.findByDesc(it, "评论") }
        if (btn != null) {
            Xhs.click(a11y, btn)
            delay(3000)
        }
        val comments = readAll(app, limit)
        val quality = CommentQuality.report(comments.map { it.text })
        sb.append("【采集】采 ").append(comments.size).append(" 条,有料 ")
            .append(quality.meaningful).append("/").append(quality.total)
            .append("(").append((quality.ratio * 100).toInt()).append("%)")
        if (quality.low) sb.append(" —— ").append(quality.hint)
        sb.append('\n')
        if (comments.isNotEmpty()) anyAction = true
        for (c in comments.take(3)) {
            sb.append("  · ").append(c.user).append(":").append(c.text.take(24)).append('\n')
        }

        // 5) 评论:给了文案就用;没给就**按这条笔记的内容生成一句**
        var finalText = commentText?.takeIf { it.isNotBlank() }
        if (finalText == null) {
            sb.append("【评论】没给文案,按内容生成…")
            finalText = XhsCommentWriter.write(
                app,
                title = noteTitle,
                body = noteBody,
                sampleComments = comments.take(3).map { it.text },
                author = author,
            )
            if (finalText == null) {
                sb.append("生成失败,今天不发\n")
            } else {
                sb.append("「").append(finalText).append("」\n")
            }
        }
        if (finalText != null) {
            val c = XhsFlow.comment(app, finalText)
            if (c.ok) anyAction = true
            sb.append("【评论】").append(c.summary).append('\n')
        }

        val head = if (anyAction) "小红书流程跑完:" else "小红书流程跑完,但没有一步真正生效:"
        return Result(anyAction, head + "\n" + sb.toString().trimEnd())
    }

    /** 滚屏读评论(评论面板已经打开的前提下)。 */
    private suspend fun readAll(context: Context, limit: Int): List<XhsFlow.Comment> {
        val a11y = Xhs.a11y() ?: return emptyList()
        val geo = com.wangzan101.mika.cap.phone.a11y.ScreenGeo.of(context.applicationContext)
        val seen = LinkedHashMap<String, XhsFlow.Comment>()
        var idle = 0
        var round = 0
        while (seen.size < limit && idle < 2 && round < 20) {
            round++
            val before = seen.size
            val r = Xhs.root()
            if (r != null) {
                for (c in XhsFlow.readCommentsPublic(r)) {
                    val k = c.user + "|" + c.text
                    if (!seen.containsKey(k)) seen[k] = c
                    if (seen.size >= limit) break
                }
            }
            if (seen.size == before) idle++ else idle = 0
            if (seen.size >= limit) break
            Xhs.swipeUp(a11y, geo)
        }
        return seen.values.toList()
    }
}
