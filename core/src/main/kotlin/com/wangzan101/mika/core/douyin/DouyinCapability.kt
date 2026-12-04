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
            "工具报没授权时,提醒用户在电脑上重新扫码。"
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
