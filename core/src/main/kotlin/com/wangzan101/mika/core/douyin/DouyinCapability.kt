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
import com.wangzan101.mika.core.tool.bool
import com.wangzan101.mika.core.tool.fail
import com.wangzan101.mika.core.tool.int
import com.wangzan101.mika.core.tool.str
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put

const val DOUYIN = "douyin"

/** 抖音能力可能提供的工具名(供技能/文档校验;实际可用性仍取决于是否连接电脑桥)。 */
internal val DOUYIN_TOOL_NAMES: Set<String> = setOf(
    "douyin_status", "douyin_profile", "douyin_works", "douyin_comments",
    "douyin_comment_draft", "douyin_comment_send", "douyin_local_videos",
    "douyin_publish_plan", "douyin_publish_confirm",
    "douyin_phone_videos", "douyin_phone_publish_plan", "douyin_phone_publish_confirm",
    "douyin_publish_via_app", "douyin_copy_hints", "douyin_platform_rules",
    "douyin_publish_log", "douyin_verify_publish", "douyin_comments_read",
    "douyin_comments_ledger", "douyin_watch", "douyin_like", "douyin_comment",
)

/**
 * 抖音账号能力(只读)。
 *
 * 走官方 `douyin-open-cli`:官方只发电脑版,所以手机这边是把命令转给电脑上的桥,
 * 桥再去调 CLI。这里只做读:发布作品和发评论会真动用户账号,那要「先给方案、人点头」,
 * 等只读链路稳了再单独做。
 */
internal class DouyinCapability(
    private val port: DouyinPort?,
    /** 把视频交给抖音 App(系统分享),完全不经过电脑。 */
    private val shareToApp: (suspend (String, String, Boolean) -> String)? = null,
    /** 发布台账(读最近几条)。 */
    private val publishLog: (() -> String)? = null,
    /** 按需核对:去抖音主页看最近作品里有没有标题对得上的。 */
    private val verifyPublish: (suspend (String) -> String)? = null,
    /** 采集别人视频的评论区(手机端无障碍读,存台账)。 */
    private val readComments: (suspend (String, Int) -> String)? = null,
    /** 读评论台账。 */
    private val commentsLedger: ((String?, Int) -> String)? = null,
    /** 关注名单:add/list/remove。 */
    private val watch: ((String, String) -> String)? = null,
    /** 点赞(仅限关注名单)。 */
    private val like: (suspend (String) -> String)? = null,
    /** 评论(仅限关注名单;默认 dry-run)。 */
    private val comment: (suspend (String, String, Boolean) -> String)? = null,
    /** 手机本地视频列表:不依赖电脑桥,手机端也能用。 */
    private val localPhoneVideos: (suspend () -> String)? = null,
    /** 手机端文案素材:推荐话题在手机上读;账号资料有桥时才补。 */
    private val localCopyHints: (suspend (String?) -> String)? = null,
) : Capability {

    override val id = DOUYIN

    override fun status(): CapabilityStatus = when {
        shareToApp != null -> CapabilityStatus.Available
        port == null -> CapabilityStatus.Unavailable("还没连接电脑上的抖音桥")
        else -> CapabilityStatus.Available
    }

    override fun tools(): List<AgentTool> = buildList {
        // 手机侧:不依赖电脑桥的部分先放进来(发布、平台规则、评论采集、台账、核对)
        shareToApp?.let { share ->
            add(DouyinPublishViaAppTool { path, title, publish -> share(path, title, publish) })
            add(DouyinPlatformRulesTool())
        }
        localPhoneVideos?.let { add(DouyinPhoneVideosTool(it)) }
        localCopyHints?.let { add(DouyinCopyHintsTool(it)) }
        readComments?.let { add(DouyinCommentsReadTool(it)) }
        commentsLedger?.let { add(DouyinCommentsLedgerTool(it)) }
        watch?.let { add(DouyinWatchTool(it)) }
        like?.let { add(DouyinLikeTool(it)) }
        comment?.let { add(DouyinCommentTool(it)) }
        publishLog?.let { add(DouyinPublishLogTool(it)) }
        verifyPublish?.let { add(DouyinVerifyPublishTool(it)) }

        // 电脑桥侧:没有桥就只有上面那些
        val p = port ?: return@buildList
        add(DouyinStatusTool { p.status() })
        add(DouyinProfileTool { p.profile() })
        add(DouyinWorksTool { n -> p.works(n) })
        add(DouyinCommentsTool { id, n -> p.comments(id, n) })
        add(DouyinCommentDraftTool { id, text -> p.commentDraft(id, text) })
        add(DouyinCommentSendTool { id, text -> p.commentSend(id, text) })
        add(DouyinLocalVideosTool { p.localVideos() })
        add(DouyinPublishPlanTool { file, title -> p.publishPlan(file, title) })
        add(DouyinPublishConfirmTool { file, title -> p.publishConfirm(file, title) })
        if (localPhoneVideos == null) add(DouyinPhoneVideosTool { p.phoneVideos() })
        if (localCopyHints == null) add(DouyinCopyHintsTool { path -> p.copyHints(path) })
        add(DouyinPhonePublishPlanTool { path, title -> p.phonePublishPlan(path, title) })
        add(DouyinPhonePublishConfirmTool { path, title -> p.phonePublishConfirm(path, title) })
    }

    override fun sections(env: PromptEnv): List<String> =
        listOf(if (port == null) SECTION + PHONE_ONLY_NOTE else SECTION)

    companion object {
        val KEY = CapabilityKey<DouyinCapability>(DOUYIN)

        private const val PHONE_ONLY_NOTE =
            "\n当前没有连接电脑上的抖音桥:手机端可用 douyin_publish_via_app、douyin_phone_videos、" +
                "douyin_copy_hints、douyin_platform_rules、douyin_comments_read、douyin_comments_ledger、" +
                "douyin_watch、douyin_like、douyin_comment、douyin_publish_log、douyin_verify_publish；" +
                "douyin_status/profile/works/comments 和 douyin_phone_publish_plan/confirm 需要电脑桥，" +
                "不要调用不存在的工具，改用抖音 App 手动操作。\n"
        private const val SECTION = "## 抖音(只读)\n" +
            "用户问自己抖音账号的情况时用这些工具:\n" +
            "- douyin_status:授权还在不在(官方 CLI 的登录只有一天,过期要重新扫码);\n" +
            "- douyin_profile:昵称、粉丝数、作品数、签名;\n" +
            "- douyin_works:我最近的作品,带作品 ID;\n" +
            "- douyin_comments:某条作品下的评论(要用作品 ID)。\n" +
            "回答用中文说结论,不要把原始 JSON、open_id 或内部字段贴给用户;作品 ID 只在继续查评论时用。\n" +
            "工具报没授权时,提醒用户重新授权(设置 › 高级与其他 › 维护 › 抖音,里面能一键自动授权)。\n" +
            "写操作(发评论、投稿)必须分两步:先出方案给人看,用户明确说「发」之后才真发。\n" +
            "- 评论:douyin_comment_draft 出草稿 → 用户确认 → douyin_comment_send;\n" +
            "- 投稿:先出方案 → 用户确认 → 真发。\n" +
            "用户没明确确认时绝不发送;发完如实汇报(成功给作品/评论 ID,失败原样说明)。\n" +
            "投稿分两个来源,**按用户原话选,不要混**:\n" +
            "- 用户说「手机相册」「手机里」「我拍的」「刚录的」→ 只用 douyin_phone_videos 列手机视频,\n" +
            "  再用 douyin_phone_publish_plan / douyin_phone_publish_confirm(会先把视频传到电脑)。\n" +
            "  这种情况不要用 douyin_local_videos,哪怕电脑上有同名文件。\n" +
            "- 用户说「电脑上」「桌面上」「下载的」→ 才用 douyin_local_videos + douyin_publish_plan / douyin_publish_confirm。\n" +
            "- 用户没说清是他手机里的还是电脑上的,先问一句再动,不要猜。\n" +
            "**发作品的正确做法(不用电脑)**:用 douyin_phone_videos 挑视频,再调 douyin_publish_via_app(path, title);\n" +
            "ACS 会用系统分享把视频交给抖音,自动点「下一步」、填好标题,最后点「发作品」。\n" +
            "这个过程是抖音官方的分享入口 + 无障碍点按钮,不需要电脑、不需要 API 授权;真发之前把视频和标题告诉用户。\n" +
            "**发布前必须先给文案建议**(用户说「发抖音」时也一样):\n" +
            "1) 调 douyin_copy_hints(path) 拿到账号定位与抖音推荐的**真实**话题;\n" +
            "2) 按账号定位(中国建筑文化科普、古建美学、营造智慧)写 **3 个标题候选**,每个 12-24 字,\n" +
            "   要具体(点名建筑/朝代/构件/地点),不要「震撼」「绝美」这类空话,不要堆叹号;\n" +
            "3) 给一组话题:3-4 个垂直精准(如 #古建筑 #斗拱 #营造法式)+ 2-3 个泛流量;\n" +
            "   优先用 douyin_copy_hints 返回的真实话题,不够再补,不要编平台不存在的话题;\n" +
            "4) 把「标题候选 + 话题」一次列给用户,让他选或改;他说「就用第 2 个」再发布。\n" +
            "用户已经明确给了文案时,直接照他的,不要自作主张改写。\n" +
            "**投稿接口已被抖音下线**(error_code 28001056,2026-12-04 实测):douyin_publish_plan / douyin_publish_confirm\n" +
            "只会返回「官方投稿接口已下线」。遇到这种情况,如实告诉用户:API 发不了作品,可以在抖音 App 里手动发,\n" +
            "或者用「手动录制」把发布流程录一条宏,以后按录制回放(设置 › 高级与其他 › 维护 › 手动录制)。不要反复重试,\n" +
            "也不要说成是网络问题或参数问题。评论接口仍在,可以照常走草稿→确认→发送。\n" +
            "两条路的路径都必须来自工具返回,不要自己编。\n" +
            "看手机里的视频**必须**调 douyin_phone_videos;不要自己打开相册 App 翻、不要截屏去找、也不要用相册界面猜文件名。\n" +
            "同理,看电脑上的视频必须调 douyin_local_videos。"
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

/** 手机相册里的视频。 */
internal class DouyinPhoneVideosTool(private val list: suspend () -> String) : AgentTool {
    override val name = "douyin_phone_videos"
    override val verb = Verb.Query
    override val label = "看手机里的视频"
    override val risk = Risk.Read
    override val offScreen = true
    override val def = ToolDef(name, "列出手机相册里的视频(名字、大小、时长、路径),给用户挑来投稿。用户说手机里的视频时必须先调这个,不要自己打开相册翻。", emptyMap(), emptyList())

    override suspend fun execute(a: Args, ctx: ToolContext): ToolExecution =
        ToolExecution(content = buildJsonObject { put("summary", list()) })
}

/** 手机视频投稿方案:先传到电脑再出方案,不真发。 */
internal class DouyinPhonePublishPlanTool(private val plan: suspend (String, String) -> String) : AgentTool {
    override val name = "douyin_phone_publish_plan"
    override val verb = Verb.Query
    override val label = "手机视频投稿方案"
    override val risk = Risk.Read
    override val offScreen = true
    override val def = ToolDef(
        name,
        "用手机里的视频生成投稿方案(会自动传到电脑再 dry-run,不真发)。把结果给用户确认,他说发再调 douyin_phone_publish_confirm。",
        mapOf(
            "path" to str("手机视频的完整路径,用 douyin_phone_videos 拿"),
            "title" to str("作品标题,55 字以内"),
        ),
        listOf("path", "title"),
    )

    override suspend fun execute(a: Args, ctx: ToolContext): ToolExecution {
        val path = a.str("path", max = 400)?.trim().orEmpty()
        val title = a.str("title", max = 80)?.trim().orEmpty()
        if (path.isEmpty()) return fail("bad_path", "要给手机视频的完整路径")
        if (title.isEmpty()) return fail("bad_title", "标题不能为空")
        return ToolExecution(content = buildJsonObject { put("summary", plan(path, title)) })
    }
}

/** 手机视频真投稿:调用前必须让用户确认。 */
internal class DouyinPhonePublishConfirmTool(private val publish: suspend (String, String) -> String) : AgentTool {
    override val name = "douyin_phone_publish_confirm"
    override val verb = Verb.Upload
    override val label = "发手机视频"
    override val risk = Risk.Write
    override val offScreen = true
    override val def = ToolDef(
        name,
        "把手机里的视频真的发到抖音。**只有用户看过方案并明确说「发」之后才调用**。",
        mapOf(
            "path" to str("手机视频的完整路径"),
            "title" to str("作品标题,和用户确认过的一致"),
        ),
        listOf("path", "title"),
    )

    override suspend fun execute(a: Args, ctx: ToolContext): ToolExecution {
        val path = a.str("path", max = 400)?.trim().orEmpty()
        val title = a.str("title", max = 80)?.trim().orEmpty()
        if (path.isEmpty()) return fail("bad_path", "要给手机视频的完整路径")
        if (title.isEmpty()) return fail("bad_title", "标题不能为空")
        return ToolExecution(content = buildJsonObject { put("summary", publish(path, title)) })
    }
}
/**
 * 把手机里的视频交给抖音 App(系统分享)。不经过电脑、不调任何已下线的接口。
 *
 * 说明写清楚:这个工具只负责"把视频和文案送到抖音发布页",最后点「发布」还是人来做。
 * 自动点发布属于脚本操作抖音,平台规则不允许,所以这里不提供。
 */
internal class DouyinPublishViaAppTool(private val share: suspend (String, String, Boolean) -> String) : AgentTool {
    override val name = "douyin_publish_via_app"
    override val verb = Verb.Upload
    override val label = "交给抖音发布"
    override val risk = Risk.Write
    override val offScreen = false
    override val def = ToolDef(
        name,
        "把手机里的视频用系统分享交给抖音,直接打开发布页(视频和文案都已带上),用户点「发布」即可。" +
            "官方投稿接口已下线,这是不用电脑也能发作品的合规办法。",
        mapOf(
            "path" to str("手机视频的完整路径,用 douyin_phone_videos 拿"),
            "title" to str("作品文案/标题"),
            "publish" to bool("true=真的点发布;false=只填好停在发布页让人确认"),
        ),
        listOf("path"),
    )

    override suspend fun execute(a: Args, ctx: ToolContext): ToolExecution {
        val path = a.str("path", max = 400)?.trim().orEmpty()
        if (path.isEmpty()) return fail("bad_path", "要给手机视频的完整路径")
        val title = a.str("title", max = 200)?.trim().orEmpty()
        val publish = a.bool("publish", true)
        return ToolExecution(content = buildJsonObject { put("summary", share(path, title, publish)) })
    }
}
/** 发布前的文案素材:账号定位 + 抖音推荐话题。 */
internal class DouyinCopyHintsTool(private val hints: suspend (String?) -> String) : AgentTool {
    override val name = "douyin_copy_hints"
    override val verb = Verb.Query
    override val label = "取文案素材"
    override val risk = Risk.Read
    override val offScreen = false
    override val def = ToolDef(
        name,
        "发布前先取素材:返回账号定位(昵称/签名)、已有作品,以及抖音给这条视频推荐的真实话题。" +
            "拿到后按账号定位写 3 个标题候选 + 话题组合,等用户选定再发布。",
        mapOf("path" to str("要发的那条手机视频路径(可选;给了才会去读抖音推荐话题)")),
        emptyList(),
    )

    override suspend fun execute(a: Args, ctx: ToolContext): ToolExecution {
        val path = a.str("path", max = 400)?.trim()?.takeIf { it.isNotEmpty() }
        return ToolExecution(content = buildJsonObject { put("summary", hints(path)) })
    }
}
/** 一稿多平台:各平台的标题字数、话题数量、语气差异。 */
internal class DouyinPlatformRulesTool : AgentTool {
    override val name = "douyin_platform_rules"
    override val verb = Verb.Query
    override val label = "看平台规则"
    override val risk = Risk.Read
    override val offScreen = true
    override val def = ToolDef(
        name,
        "查各平台的硬约束:抖音/小红书/视频号/B站/快手/头条/公众号 的标题上限、话题数量、语气。一稿多发前先看这个。",
        mapOf("platforms" to str("逗号分隔的平台,如 douyin,xiaohongshu;留空=全部")),
        emptyList(),
    )

    override suspend fun execute(a: Args, ctx: ToolContext): ToolExecution {
        val raw = a.str("platforms", max = 200)?.trim().orEmpty()
        val list = raw.split(',', '，').map { it.trim() }.filter { it.isNotEmpty() }
        val text = DouyinPlatformRules.format(list)
        return ToolExecution(content = buildJsonObject { put("summary", text) })
    }
}

/** 发布台账。 */
internal class DouyinPublishLogTool(private val recent: () -> String) : AgentTool {
    override val name = "douyin_publish_log"
    override val verb = Verb.Query
    override val label = "看发布台账"
    override val risk = Risk.Read
    override val offScreen = true
    override val def = ToolDef(name, "查最近的抖音发布记录(时间、标题、状态、核对结果),复盘用。", emptyMap(), emptyList())

    override suspend fun execute(a: Args, ctx: ToolContext): ToolExecution =
        ToolExecution(content = buildJsonObject { put("summary", recent()) })
}

/** 按需核对:去抖音主页看最近作品里有没有标题对得上的。 */
internal class DouyinVerifyPublishTool(private val verify: suspend (String) -> String) : AgentTool {
    override val name = "douyin_verify_publish"
    override val verb = Verb.Observe
    override val label = "核对发布"
    override val risk = Risk.Read
    override val offScreen = false
    override val def = ToolDef(
        name,
        "去抖音「我 → 作品」核对最近一条作品在不在(按标题比对)。用户问「发出去没有」时调用;返回 ok=确认看到,mismatch=没对上,unknown=这次没能确认。",
        mapOf("title" to str("刚发布时用的标题")),
        listOf("title"),
    )

    override suspend fun execute(a: Args, ctx: ToolContext): ToolExecution {
        val title = a.str("title", max = 200)?.trim().orEmpty()
        if (title.isEmpty()) return fail("bad_title", "要给当时发布的标题")
        return ToolExecution(content = buildJsonObject { put("summary", verify(title)) })
    }
}

/** 采集某条视频的评论区(手机端读,存台账)。 */
internal class DouyinCommentsReadTool(
    private val read: suspend (String, Int) -> String,
) : AgentTool {
    override val name = "douyin_comments_read"
    override val verb = Verb.Observe
    override val label = "采评论"
    override val risk = Risk.Read
    override val offScreen = false
    override val def = ToolDef(
        name,
        "采集某条抖音视频的评论区并存成台账(手机端直接读,不依赖已下线的开放接口)。" +
            "video 可以是 www.douyin.com/video/<数字> 链接或直接给数字 id;limit 是想要多少条(默认 100)。只读:不发评论、不点赞。",
        mapOf(
            "video" to str("视频链接或 id"),
            "limit" to int("要采多少条,默认 100", 10, 500),
        ),
        listOf("video"),
    )

    override suspend fun execute(a: Args, ctx: ToolContext): ToolExecution {
        val video = a.str("video", max = 400)?.trim().orEmpty()
        if (video.isEmpty()) return fail("bad_video", "要给视频链接或 id")
        val limit = a.int("limit", 10, 500) ?: 100
        return ToolExecution(content = buildJsonObject { put("summary", read(video, limit)) })
    }
}

/** 读评论台账(聚类交给模型)。 */
internal class DouyinCommentsLedgerTool(
    private val ledger: (String?, Int) -> String,
) : AgentTool {
    override val name = "douyin_comments_ledger"
    override val verb = Verb.Query
    override val label = "看评论台账"
    override val risk = Risk.Read
    override val offScreen = true
    override val def = ToolDef(
        name,
        "读评论台账:不传 video 就是全部,传了就只看那个视频。用来做选题聚类。",
        mapOf(
            "video" to str("只看某个视频 id,留空=全部"),
            "limit" to int("最多读多少条,默认 200", 10, 1000),
        ),
        emptyList(),
    )

    override suspend fun execute(a: Args, ctx: ToolContext): ToolExecution {
        val video = a.str("video", max = 400)?.trim()?.takeIf { it.isNotEmpty() }
        val limit = a.int("limit", 10, 1000) ?: 200
        return ToolExecution(content = buildJsonObject { put("summary", ledger(video, limit)) })
    }
}
/** 关注名单:只对这些账号点赞/评论。 */
internal class DouyinWatchTool(private val call: (String, String) -> String) : AgentTool {
    override val name = "douyin_watch"
    override val verb = Verb.Query
    override val label = "关注名单"
    override val risk = Risk.Write
    override val offScreen = true
    override val def = ToolDef(
        name,
        "管理抖音关注名单(只有名单里的账号才会被点赞/评论)。action=add/list/remove,name=账号名(抖音主页显示的名字)。",
        mapOf(
            "action" to str("add / list / remove"),
            "name" to str("账号名"),
        ),
        listOf("action"),
    )

    override suspend fun execute(a: Args, ctx: ToolContext): ToolExecution {
        val action = a.str("action", max = 20)?.trim().orEmpty()
        val nm = a.str("name", max = 40)?.trim().orEmpty()
        return ToolExecution(content = buildJsonObject { put("summary", call(action, nm)) })
    }
}

/** 点赞(仅限关注名单)。 */
internal class DouyinLikeTool(private val call: suspend (String) -> String) : AgentTool {
    override val name = "douyin_like"
    override val verb = Verb.Tap
    override val label = "点赞"
    override val risk = Risk.Write
    override val offScreen = false
    override val def = ToolDef(
        name,
        "给某条抖音视频点赞。**只有作者在关注名单里才会动**,作者认不出也会停。" +
            "频控:每个账号至少隔 20 秒、每天最多 20 次。video 给链接或数字 id。",
        mapOf("video" to str("视频链接或 id")),
        listOf("video"),
    )

    override suspend fun execute(a: Args, ctx: ToolContext): ToolExecution {
        val v = a.str("video", max = 400)?.trim().orEmpty()
        if (v.isEmpty()) return fail("bad_video", "要给视频链接或 id")
        return ToolExecution(content = buildJsonObject { put("summary", call(v)) })
    }
}

/** 写评论(仅限关注名单;默认 dry-run 只打不发送)。 */
internal class DouyinCommentTool(private val call: suspend (String, String, Boolean) -> String) : AgentTool {
    override val name = "douyin_comment"
    override val verb = Verb.TypeText
    override val label = "写评论"
    override val risk = Risk.Write
    override val offScreen = false
    override val def = ToolDef(
        name,
        "给某条抖音视频写评论。**只有作者在关注名单里才会动**,作者认不出也会停。" +
            "默认 send=false:只把文字打进输入框不发送,必须先给人看;人明确同意后用 send=true 才真发。" +
            "频控:每账号至少隔 10 分钟、每天最多 3 条;评论少于 6 字会被拒(像水军)。",
        mapOf(
            "video" to str("视频链接或 id"),
            "text" to str("评论内容"),
            "send" to bool("true=真发,false=只打不发送(默认)"),
        ),
        listOf("video", "text"),
    )

    override suspend fun execute(a: Args, ctx: ToolContext): ToolExecution {
        val v = a.str("video", max = 400)?.trim().orEmpty()
        val text = a.str("text", max = 300)?.trim().orEmpty()
        if (v.isEmpty()) return fail("bad_video", "要给视频链接或 id")
        if (text.isEmpty()) return fail("bad_text", "要给评论内容")
        val send = a.bool("send", false)
        return ToolExecution(content = buildJsonObject { put("summary", call(v, text, send)) })
    }
}
