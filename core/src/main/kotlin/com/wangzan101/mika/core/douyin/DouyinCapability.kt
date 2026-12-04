package com.wangzan101.mika.core.douyin

import com.wangzan101.mika.core.capability.Capability
import com.wangzan101.mika.core.capability.CapabilityKey
import com.wangzan101.mika.core.capability.CapabilityStatus
import com.wangzan101.mika.core.capability.PromptEnv
import com.wangzan101.mika.core.tool.AgentTool
import com.wangzan101.mika.core.tool.Args
import com.wangzan101.mika.core.tool.Risk
import com.wangzan101.mika.core.tool.ToolContext
import com.wangzan101.mika.core.tool.ToolDef
import com.wangzan101.mika.core.tool.ToolExecution
import com.wangzan101.mika.core.tool.Verb
import com.wangzan101.mika.core.tool.fail
import com.wangzan101.mika.core.tool.int
import com.wangzan101.mika.core.tool.str
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put

const val DOUYIN = "douyin"

/**
 * 抖音账号能力(只读)。
 *
 * 走官方 `douyin-open-cli`:官方只发电脑版,所以手机这边是把命令转给电脑上的桥,
 * 桥再去调 CLI。这里只做读:发布作品和发评论会真动用户账号,那要「先给方案、人点头」,
 * 等只读链路稳了再单独做。
 */
internal class DouyinCapability(private val port: DouyinPort?) : Capability {

    override val id = DOUYIN

    override fun status(): CapabilityStatus =
        if (port == null) CapabilityStatus.Unavailable("还没连接电脑上的抖音桥") else CapabilityStatus.Available

    override fun tools(): List<AgentTool> = if (port == null) {
        emptyList()
    } else {
        listOf(
            DouyinStatusTool { port.status() },
            DouyinProfileTool { port.profile() },
            DouyinWorksTool { n -> port.works(n) },
            DouyinCommentsTool { id, n -> port.comments(id, n) },
            DouyinCommentDraftTool { id, text -> port.commentDraft(id, text) },
            DouyinCommentSendTool { id, text -> port.commentSend(id, text) },
            DouyinLocalVideosTool { port.localVideos() },
            DouyinPublishPlanTool { file, title -> port.publishPlan(file, title) },
            DouyinPublishConfirmTool { file, title -> port.publishConfirm(file, title) },
        )
    }

    override fun sections(env: PromptEnv): List<String> = listOf(SECTION)

    companion object {
        val KEY = CapabilityKey<DouyinCapability>(DOUYIN)

        private const val SECTION = "## 抖音(只读)\n" +
            "用户问自己抖音账号的情况时用这些工具:\n" +
            "- douyin_status:授权还在不在(官方 CLI 的登录只有一天,过期要重新扫码);\n" +
            "- douyin_profile:昵称、粉丝数、作品数、签名;\n" +
            "- douyin_works:我最近的作品,带作品 ID;\n" +
            "- douyin_comments:某条作品下的评论(要用作品 ID)。\n" +
            "回答用中文说结论,不要把原始 JSON、open_id 或内部字段贴给用户;作品 ID 只在继续查评论时用。\n" +
            "发布作品、发评论、回复评论还没做,用户要这些时直说「这一步还没接上」,不要用手机点抖音代替。\n" +
            "工具报没授权时,提醒用户重新授权(设置 › 高级与其他 › 维护 › 抖音,里面能一键自动授权)。\n" +
            "写操作(发评论、投稿)必须分成两步:先用 douyin_comment_draft / douyin_publish_plan 出方案给人看,\n" +
            "把作品、内容或文件、标题原样摆出来,等用户明确说「发」之后才调 douyin_comment_send / douyin_publish_confirm。\n" +
            "用户没明确确认时绝不发送;发送后如实汇报结果(成功给作品/评论 ID,失败原样说明)。\n" +
            "投稿要先 douyin_local_videos 列出电脑上的视频给用户挑,不要自己编路径。"
    }
}

/** 授权状态:先看这一条,后面的工具都依赖它。 */
internal class DouyinStatusTool(private val status: suspend () -> DouyinStatus) : AgentTool {
    override val name = "douyin_status"
    override val verb = Verb.Query
    override val label = "看抖音授权"
    override val risk = Risk.Read
    override val offScreen = true
    override val def = ToolDef(
        name,
        "查抖音授权是否还有效。官方 CLI 的登录态只有一天,过期要重新扫码。",
        emptyMap(),
        emptyList(),
    )

    override suspend fun execute(a: Args, ctx: ToolContext): ToolExecution {
        val st = status()
        val payload = buildJsonObject {
            put("reachable", st.reachable)
            put("logged_in", st.loggedIn)
            if (st.expiresAt != null) put("expires_at", st.expiresAt)
            put("summary", st.describe())
        }
        return ToolExecution(content = payload)
    }
}

internal class DouyinProfileTool(private val profile: suspend () -> String) : AgentTool {
    override val name = "douyin_profile"
    override val verb = Verb.Query
    override val label = "看抖音资料"
    override val risk = Risk.Read
    override val offScreen = true
    override val def = ToolDef(name, "查我抖音账号的资料:昵称、粉丝数、作品数、签名。", emptyMap(), emptyList())

    override suspend fun execute(a: Args, ctx: ToolContext): ToolExecution {
        val text = profile()
        if (text.isBlank()) return fail("douyin_empty", "抖音没返回资料")
        return ToolExecution(content = buildJsonObject { put("summary", text) })
    }
}

internal class DouyinWorksTool(private val works: suspend (Int) -> String) : AgentTool {
    override val name = "douyin_works"
    override val verb = Verb.Query
    override val label = "看抖音作品"
    override val risk = Risk.Read
    override val offScreen = true
    override val def = ToolDef(
        name,
        "查我最近发布的作品(标题、发布时间、作品 ID)。查评论前先用它拿作品 ID。",
        mapOf("count" to int("要几条,默认 10,最多 50", 1, 50)),
        emptyList(),
    )

    override suspend fun execute(a: Args, ctx: ToolContext): ToolExecution {
        val n = a.int("count", 1, 50) ?: 10
        val text = works(n)
        return ToolExecution(content = buildJsonObject { put("summary", text) })
    }
}

internal class DouyinCommentsTool(private val comments: suspend (String, Int) -> String) : AgentTool {
    override val name = "douyin_comments"
    override val verb = Verb.Query
    override val label = "看抖音评论"
    override val risk = Risk.Read
    override val offScreen = true
    override val def = ToolDef(
        name,
        "查某个抖音作品下的评论。item_id 用 douyin_works 拿到的作品 ID。",
        mapOf(
            "item_id" to str("作品 ID,纯数字"),
            "count" to int("要几条,默认 20,最多 50", 1, 50),
        ),
        listOf("item_id"),
    )

    override suspend fun execute(a: Args, ctx: ToolContext): ToolExecution {
        val id = a.str("item_id", max = 40)?.trim().orEmpty()
        if (!id.all { it.isDigit() } || id.length < 6) return fail("bad_item_id", "item_id 必须是纯数字的作品 ID")
        val n = a.int("count", 1, 50) ?: 20
        val text = comments(id, n)
        return ToolExecution(content = buildJsonObject { put("summary", text) })
    }
}

/** 评论草稿:只预览,不发送。 */
internal class DouyinCommentDraftTool(private val draft: suspend (String, String) -> String) : AgentTool {
    override val name = "douyin_comment_draft"
    override val verb = Verb.Query
    override val label = "评论草稿"
    override val risk = Risk.Read
    override val offScreen = true
    override val def = ToolDef(
        name,
        "给某条作品写一条评论的**草稿**(只预览,不发送)。把结果原样给用户看,等他确认再调 douyin_comment_send。",
        mapOf(
            "video_id" to str("作品 ID,纯数字"),
            "text" to str("评论内容,150 字以内"),
        ),
        listOf("video_id", "text"),
    )

    override suspend fun execute(a: Args, ctx: ToolContext): ToolExecution {
        val id = a.str("video_id", max = 40)?.trim().orEmpty()
        val text = a.str("text", max = 200)?.trim().orEmpty()
        if (!id.all { it.isDigit() } || id.length < 6) return fail("bad_video_id", "video_id 必须是纯数字作品 ID")
        if (text.isEmpty()) return fail("bad_text", "评论不能为空")
        return ToolExecution(content = buildJsonObject { put("summary", draft(id, text)) })
    }
}

/** 真发评论:调用前必须让用户确认过内容。 */
internal class DouyinCommentSendTool(private val send: suspend (String, String) -> String) : AgentTool {
    override val name = "douyin_comment_send"
    override val verb = Verb.Interact
    override val label = "发评论"
    override val risk = Risk.Write
    override val offScreen = true
    override val def = ToolDef(
        name,
        "把评论真的发出去。**只有用户看过草稿并明确说「发」之后才调用**,内容和作品要和草稿完全一致。",
        mapOf(
            "video_id" to str("作品 ID,纯数字"),
            "text" to str("评论内容,和用户确认过的一致"),
        ),
        listOf("video_id", "text"),
    )

    override suspend fun execute(a: Args, ctx: ToolContext): ToolExecution {
        val id = a.str("video_id", max = 40)?.trim().orEmpty()
        val text = a.str("text", max = 200)?.trim().orEmpty()
        if (!id.all { it.isDigit() } || id.length < 6) return fail("bad_video_id", "video_id 必须是纯数字作品 ID")
        if (text.isEmpty()) return fail("bad_text", "评论不能为空")
        return ToolExecution(content = buildJsonObject { put("summary", send(id, text)) })
    }
}

/** 电脑上可用的视频。 */
internal class DouyinLocalVideosTool(private val list: suspend () -> String) : AgentTool {
    override val name = "douyin_local_videos"
    override val verb = Verb.Query
    override val label = "看电脑上的视频"
    override val risk = Risk.Read
    override val offScreen = true
    override val def = ToolDef(name, "列出电脑 视频/桌面/下载 目录里的视频文件,投稿前给用户挑。", emptyMap(), emptyList())

    override suspend fun execute(a: Args, ctx: ToolContext): ToolExecution =
        ToolExecution(content = buildJsonObject { put("summary", list()) })
}

/** 投稿方案:上传并预览,不真发。 */
internal class DouyinPublishPlanTool(private val plan: suspend (String, String) -> String) : AgentTool {
    override val name = "douyin_publish_plan"
    override val verb = Verb.Query
    override val label = "投稿方案"
    override val risk = Risk.Read
    override val offScreen = true
    override val def = ToolDef(
        name,
        "生成投稿方案(上传视频并预览,不真发)。把文件和标题给用户确认,他明确说发之后才调 douyin_publish_confirm。",
        mapOf(
            "file" to str("电脑上的视频文件完整路径"),
            "title" to str("作品标题,55 字以内"),
        ),
        listOf("file", "title"),
    )

    override suspend fun execute(a: Args, ctx: ToolContext): ToolExecution {
        val file = a.str("file", max = 400)?.trim().orEmpty()
        val title = a.str("title", max = 80)?.trim().orEmpty()
        if (file.isEmpty()) return fail("bad_file", "要给电脑上的视频完整路径")
        if (title.isEmpty()) return fail("bad_title", "标题不能为空")
        return ToolExecution(content = buildJsonObject { put("summary", plan(file, title)) })
    }
}

/** 真投稿:调用前必须让用户确认过文件与标题。 */
internal class DouyinPublishConfirmTool(private val publish: suspend (String, String) -> String) : AgentTool {
    override val name = "douyin_publish_confirm"
    override val verb = Verb.Upload
    override val label = "发布作品"
    override val risk = Risk.Write
    override val offScreen = true
    override val def = ToolDef(
        name,
        "真正把视频发布到抖音。**只有用户看过方案并明确说「发」之后才调用**。",
        mapOf(
            "file" to str("电脑上的视频文件完整路径"),
            "title" to str("作品标题,和用户确认过的一致"),
        ),
        listOf("file", "title"),
    )

    override suspend fun execute(a: Args, ctx: ToolContext): ToolExecution {
        val file = a.str("file", max = 400)?.trim().orEmpty()
        val title = a.str("title", max = 80)?.trim().orEmpty()
        if (file.isEmpty()) return fail("bad_file", "要给电脑上的视频完整路径")
        if (title.isEmpty()) return fail("bad_title", "标题不能为空")
        return ToolExecution(content = buildJsonObject { put("summary", publish(file, title)) })
    }
}
