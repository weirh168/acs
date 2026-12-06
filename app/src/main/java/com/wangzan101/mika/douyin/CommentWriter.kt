package com.wangzan101.mika.douyin

import android.content.Context
import com.wangzan101.mika.core.model.Author
import com.wangzan101.mika.core.model.Message
import com.wangzan101.mika.core.model.ModelReply
import com.wangzan101.mika.core.model.ModelRole
import com.wangzan101.mika.core.model.Part
import com.wangzan101.mika.core.model.Role
import com.wangzan101.mika.settings.ProviderStore
import com.wangzan101.mika.task.ReminderLog

/**
 * 按**内容**写评论(抖音/小红书共用)。
 *
 * 为什么不套模板:固定文案读起来像机器人,还会和内容对不上 ——
 * 有人发斗拱、有人发城墙、有人发佛塔,同一句「太震撼了」就露馅。
 *
 * 做法:把标题 + 正文摘要 + 两条已有评论(只为对齐语气)丢给应用里已配好的模型,
 * 要求写一句**具体到这条内容**的短评论。模型不可用/超时/输出不像话时返回 null,
 * 上层就"今天不发",绝不硬发。
 */
object CommentWriter {

    private const val MAX_OUT = 60
    private const val MIN_OUT = 6

    private val SYSTEM = """
你在社媒上给人评论。只输出一句评论正文,不要引号、不要解释、不要话题标签。

硬要求:
- 8~30 个字,一口气说完,不要分行;
- 必须**具体到这条内容**(提到画面里的东西、讲到的信息、或作者的做法),不要放之四海而皆准;
- 口语,像真人随手写的,可以用一个表情但不要堆;
- 不要出现:夸赞套话(「太美了」「学习了」「涨知识了」)、求关注求回赞、任何营销或导流、感叹号堆叠;
- 不许照抄我给你的已有评论。
""".trimIndent()

    /**
     * 生成一句针对 [title]/[body] 的评论;失败返回 null。
     * [platform] 只用于日志("douyin"/"xhs")。
     */
    suspend fun write(
        context: Context,
        platform: String,
        title: String,
        body: String,
        sampleComments: List<String> = emptyList(),
        author: String = "",
    ): String? {
        val app = context.applicationContext
        fun log(s: String) = ReminderLog.append(app, platform + " comment-writer: " + s)

        if (title.isBlank() && body.isBlank()) {
            log("没有任何内容可参考,放弃")
            return null
        }

        val model = runCatching { ProviderStore.get(app).modelFor(ModelRole.Main) }.getOrNull()
        if (model == null) {
            log("没有可用的模型配置,放弃生成")
            return null
        }

        val user = buildString {
            append("作者:").append(author.ifBlank { "(不知道)" }).append('\n')
            if (title.isNotBlank()) append("标题/开头:").append(title).append('\n')
            if (body.isNotBlank()) append("正文:").append(body.take(300)).append('\n')
            if (sampleComments.isNotEmpty()) {
                append("\n已有评论(只用来对齐语气,不要抄):\n")
                for (c in sampleComments.take(3)) append("- ").append(c.take(40)).append('\n')
            }
            append("\n请写一句评论。")
        }

        var lastError: String? = null
        val reply: ModelReply? = runCatching {
            kotlinx.coroutines.withTimeoutOrNull(60_000) {
                model.complete(
                    SYSTEM,
                    listOf(Message(Role.User, listOf(Part.Text(user)), Author.Mika)),
                    emptyList(),
                )
            }
        }.onFailure { e -> lastError = e::class.simpleName + ": " + (e.message ?: "") }.getOrNull()
        if (reply == null) {
            log("模型没在 60 秒内返回或报错(" + (lastError ?: "超时") + "),放弃")
            return null
        }

        val raw = reply.parts.filterIsInstance<Part.Text>().joinToString("") { it.text }
        val text = sanitize(raw)
        if (text == null) {
            log("生成的评论不合规,放弃:" + raw.take(60))
            return null
        }
        log("生成评论:" + text + "(模型 " + model.name + ")")
        return text
    }

    /** 去掉引号/换行/多余空白,并做长度与套话检查。 */
    fun sanitize(raw: String): String? {
        var t = raw.trim()
        t = t.removePrefix("评论:").removePrefix("评论：").trim()
        t = t.trim('"', '\'', '“', '”', '‘', '’', '「', '」').trim()
        t = t.lines().firstOrNull { it.isNotBlank() }?.trim().orEmpty()
        t = t.replace(Regex("\\s+"), " ")
        if (t.length < MIN_OUT || t.length > MAX_OUT) return null
        val banned = listOf(
            "求关注", "互赞", "互关", "私信", "加我", "链接", "课程", "带货", "学习了", "太美了", "涨知识了",
        )
        if (banned.any { t.contains(it) }) return null
        // 纯表情/纯符号不算评论:先去掉 [笑哭R] 这类表情代码和表情符号,再要求至少 4 个中文
        val plain = t
            .replace(Regex("\\[[^\\]]{1,10}\\]"), "")
            .replace(Regex("[\\uD83C\\uDF00-\\uDBFF\\uDC00-\\uDFFF\\u2600-\\u27BF]"), "")
            .replace(Regex("\\s+"), "")
        val cjk = plain.count { it in '\u4e00'..'\u9fa5' }
        if (cjk < 4) return null
        return t
    }
}
