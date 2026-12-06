package com.wangzan101.mika.douyin

import android.content.Context
import com.wangzan101.mika.task.ReminderLog
import kotlinx.coroutines.delay

/**
 * 一键全流程:采集 → 挖候选 → 关注 → 点赞 → 评论。
 *
 * 设计意图:一条命令把日常动作做完,人只看最后那几行结果。
 *
 * 各步的"要不要做"都由现实约束决定:
 * - 采集/点赞/评论都需要**一个视频链接**(抖音不给别人的视频列表);不传链接就只做后两步;
 * - 关注走候选名单,数量受日上限约束(见 DouyinFollowCandidates);
 * - 点赞/评论只对**关注名单里的作者**动手,并且各自有节奏限制(DouyinEngageGuard);
 * - 任何一步失败都**不阻断**后面的步骤,但在汇总里写明原因 —— 半途而废比全盘放弃更糟。
 */
object DouyinPipeline {

    data class Result(val ok: Boolean, val summary: String)

    suspend fun run(
        context: Context,
        video: String? = null,
        maxFollow: Int = 2,
        commentText: String? = null,
        doLike: Boolean = true,
        doComment: Boolean = true,
        commentLimit: Int = 30,
        dryComment: Boolean = false,
    ): Result {
        val app = context.applicationContext
        fun log(s: String) = ReminderLog.append(app, "douyin pipeline: " + s)
        val sb = StringBuilder()
        var anyAction = false

        // 1) 采集 + 质量闸
        if (video != null) {
            sb.append("【采集】")
            val r = DouyinComments.run(app, video, commentLimit)
            if (r.ok) {
                val q = r.quality
                sb.append("采 ").append(r.collected).append(" 条")
                if (q != null) {
                    sb.append(",有料 ").append(q.meaningful).append("/").append(q.total)
                        .append("(").append((q.ratio * 100).toInt()).append("%)")
                    if (q.low) sb.append(" —— ").append(q.hint)
                }
                sb.append('\n')
                anyAction = true
            } else {
                sb.append("失败:").append(r.notes.firstOrNull() ?: "没采到").append('\n')
            }
            log("collect ok=" + r.ok + " n=" + r.collected)

            // 2) 挖候选
            val cands = DouyinCandidates.harvest(app, video)
            sb.append("【候选】").append(cands.size).append(" 个")
            if (cands.isNotEmpty()) {
                sb.append(":").append(cands.take(5).joinToString("、") { it.name })
            }
            sb.append('\n')
            log("candidates=" + cands.size)
        } else {
            sb.append("【采集】没给视频链接,跳过(候选名单用已有台账)\n")
        }

        // 3) 关注候选
        sb.append("【关注】")
        val f = DouyinFollowCandidates.run(app, maxFollow)
        if (f.ok) {
            anyAction = true
            sb.append(f.summary.lines().filter { it.startsWith("- ") }.joinToString(""))
        } else {
            sb.append(f.summary)
        }
        sb.append('\n')
        log("follow ok=" + f.ok)

        // 4) 关注名单新作品追踪(读作品数,和上次比)
        sb.append("【追踪】")
        val track = DouyinTrack.run(app, maxAccounts = 4)
        if (track.ok) {
            anyAction = true
            sb.append(track.summary.lines().firstOrNull() ?: "")
            for (e in track.events) {
                sb.append(" → ").append(e.name).append("(+" ).append(e.now - e.old).append(")")
            }
        } else {
            sb.append(track.summary.lines().firstOrNull() ?: "没查到")
        }
        sb.append('\n')
        log("track ok=" + track.ok + " events=" + track.events.size)

        // 5) 点赞 + 评论(只对有视频链接的那条,而且作者必须在名单里)
        if (video != null) {
            if (doLike) {
                sb.append("【点赞】")
                val l = DouyinEngage.like(app, video)
                if (l.ok) anyAction = true
                sb.append(l.summary).append('\n')
                log("like ok=" + l.ok + " " + l.summary)
                delay(3_000)
            }
            if (doComment) {
                // 没给文案就**按这条视频的内容生成**(和抖音那边的固定文案说再见)
                var finalText = commentText?.takeIf { it.isNotBlank() }
                if (finalText == null) {
                    val (author, captionOrNull) = DouyinEngage.videoText(app)
                    val caption = captionOrNull.orEmpty()
                    log("视频内容 author=" + author + " 有锚点=" + (captionOrNull != null) + " caption=" + caption.take(40))
                    // 抖音的文案来自整屏 OCR,噪声很大。干净中文不够就**不生成** ——
                    // 宁可不评论,也不去评论"可进入设置>隐私"这种平台提示语(踩过)。
                    val cleanCjk = caption.count { it in '\u4e00'..'\u9fa5' }
                    // 没锚点 = 这一屏不是视频详情页或 OCR 全乱 → 绝不生成
                    if (captionOrNull == null || cleanCjk < 12) {
                        sb.append("【评论】文案不可靠(有锚点=").append(captionOrNull != null)
                            .append(",中文 ").append(cleanCjk).append(" 字),今天不发\n")
                        log("caption 不可靠 有锚点=" + (captionOrNull != null) + " cjk=" + cleanCjk + ",跳过评论")
                    } else {
                    finalText = CommentWriter.write(
                        app,
                        platform = "douyin",
                        title = caption.take(40),
                        body = caption,
                        sampleComments = emptyList(),
                        author = author,
                    )
                    sb.append("【评论】按内容生成…")
                    sb.append(if (finalText == null) "失败,今天不发\n" else "「" + finalText + "」\n")
                    }
                }
                if (finalText != null) {
                    val c = DouyinEngage.comment(app, video, finalText, dryRun = dryComment)
                    if (c.ok) anyAction = true
                    sb.append("【评论】").append(c.summary).append('\n')
                    log("comment ok=" + c.ok + " " + c.summary)
                }
            }
        } else {
            sb.append("【点赞/评论】没给视频链接,跳过\n")
        }

        val head = if (anyAction) "全流程跑完:" else "全流程跑完,但没有一步真正生效:"
        return Result(anyAction, head + "\n" + sb.toString().trimEnd())
    }
}
