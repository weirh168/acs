package com.wangzan101.mika.core.social

import com.wangzan101.mika.core.capability.Capability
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
import com.wangzan101.mika.core.tool.str
import com.wangzan101.mika.core.tool.strArray
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put

const val SOCIAL = "social"

/** 一次平台发布请求。media 是手机上的图片/视频路径(可空);publish=false 时只打开/预填,不点发布。 */
data class SocialPublishRequest(
    val platform: String,
    val title: String,
    val body: String,
    val media: List<String>,
    val publish: Boolean,
)

/** 平台发布的 App 侧实现。 */
interface SocialPort {
    suspend fun publish(request: SocialPublishRequest): String
    suspend fun verify(platform: String, title: String): String
    fun recent(platform: String): String
    suspend fun phoneMedia(): String
}

data class SocialPlatform(val id: String, val label: String)

val SOCIAL_PLATFORMS: List<SocialPlatform> = listOf(
    SocialPlatform("xiaohongshu", "小红书"),
    SocialPlatform("kuaishou", "快手"),
    SocialPlatform("shipinhao", "视频号"),
    SocialPlatform("bilibili", "B站"),
    SocialPlatform("gongzhonghao", "公众号"),
)

/** 文档校验用:所有可能出现的自媒体工具名。 */
val SOCIAL_TOOL_NAMES: Set<String> = SOCIAL_PLATFORMS.flatMap { p ->
    listOf("${p.id}_publish", "${p.id}_verify_publish", "${p.id}_publish_log")
}.toSet() + "social_phone_media"

/**
 * 小红书/快手/视频号/B站/公众号的专用发布能力。
 * 真正操作 App/浏览器的代码在 app 侧;这里只定义稳定的工具接口与安全默认值。
 */
internal class SocialCapability(private val port: SocialPort?) : Capability {
    override val id = SOCIAL

    override fun status(): CapabilityStatus =
        if (port == null) CapabilityStatus.Unavailable("没有社交媒体端口") else CapabilityStatus.Available

    override fun tools(): List<AgentTool> {
        val p = port ?: return emptyList()
        return buildList {
            for (platform in SOCIAL_PLATFORMS) {
                add(SocialPublishTool(platform, p))
                add(SocialVerifyTool(platform, p))
                add(SocialLogTool(platform, p))
            }
            add(SocialPhoneMediaTool(p))
        }
    }

    override fun sections(env: PromptEnv): List<String> = listOf(SECTION)

    companion object {
        private const val SECTION = "## 自媒体平台发布\n" +
            "发到小红书、快手、视频号、B站、公众号时,用各自平台的专用工具(如 xiaohongshu_publish、kuaishou_publish、shipinhao_publish、bilibili_publish、gongzhonghao_publish)。\n" +
            "先调用平台的 publish_log 看历史、需要时用 social_phone_media 选手机里的图片/视频(不要自己打开相册猜);\n" +
            "发布前先把平台、账号、标题、正文、媒体文件给用户确认。默认 publish=false:工具只打开平台发布页并预填,不点发布;\n" +
            "用户明确确认后再用 publish=true 提交。发布失败或找不到入口时照实说明,不要反复点发布。\n" +
            "不同平台登录/风控/页面版本不同;需要登录或验证码时交给用户。工具返回的页面状态是依据,不要凭空说已发布。"
    }
}

private class SocialPublishTool(private val platform: SocialPlatform, private val port: SocialPort) : AgentTool {
    override val name = "${platform.id}_publish"
    override val verb = Verb.Upload
    override val label = "发布到${platform.label}"
    override val risk = Risk.Write
    override val offScreen = false
    override val capability = SOCIAL
    override val def = ToolDef(
        name,
        "在${platform.label}发布图文或视频。title=标题,body=正文/说明,media=手机上的图片或视频路径列表(可空),publish=false(默认)只打开并预填、不点发布,publish=true 才提交;提交前必须让用户明确确认。",
        mapOf(
            "title" to str("标题或视频标题"),
            "body" to str("正文/作品说明;没有可留空"),
            "media" to strArray("手机上的图片或视频路径列表;可空", 9),
            "publish" to bool("true=点发布/提交;false=只打开并预填(默认)"),
        ),
        listOf("title"),
    )

    override suspend fun execute(a: Args, ctx: ToolContext): ToolExecution {
        val title = a.str("title", max = 300)?.trim().orEmpty()
        if (title.isEmpty()) return fail("bad_title", "标题不能为空")
        val body = a.str("body", max = 20000)?.trim().orEmpty()
        val media = a.strList("media", 0, 9, 1200).orEmpty()
        val publish = a.bool("publish", false)
        val result = try {
            port.publish(SocialPublishRequest(platform.id, title, body, media, publish))
        } catch (e: kotlinx.coroutines.CancellationException) {
            throw e
        } catch (e: Exception) {
            return fail("publish_failed", e.message ?: "发布失败")
        }
        return ToolExecution(content = buildJsonObject {
            put("ok", true)
            put("result", result)
        })
    }
}

private class SocialVerifyTool(private val platform: SocialPlatform, private val port: SocialPort) : AgentTool {
    override val name = "${platform.id}_verify_publish"
    override val verb = Verb.Observe
    override val label = "核对${platform.label}发布"
    override val risk = Risk.Read
    override val offScreen = false
    override val capability = SOCIAL
    override val def = ToolDef(
        name,
        "去${platform.label}的作品/主页核对标题是否已出现。返回 ok/unknown 等结论;能确认才说发布成功,不能确认就如实说 unknown。",
        mapOf("title" to str("当时发布用的标题")),
        listOf("title"),
    )

    override suspend fun execute(a: Args, ctx: ToolContext): ToolExecution {
        val title = a.str("title", max = 300)?.trim().orEmpty()
        if (title.isEmpty()) return fail("bad_title", "要给当时发布的标题")
        val result = try {
            port.verify(platform.id, title)
        } catch (e: kotlinx.coroutines.CancellationException) {
            throw e
        } catch (e: Exception) {
            return fail("verify_failed", e.message ?: "核对失败")
        }
        return ToolExecution(content = buildJsonObject {
            put("ok", true)
            put("result", result)
        })
    }
}

private class SocialLogTool(private val platform: SocialPlatform, private val port: SocialPort) : AgentTool {
    override val name = "${platform.id}_publish_log"
    override val verb = Verb.Query
    override val label = "看${platform.label}发布记录"
    override val risk = Risk.Read
    override val offScreen = true
    override val capability = SOCIAL
    override val def = ToolDef(name, "查${platform.label}最近的自媒体发布记录(平台、标题、媒体、状态),复盘用。", emptyMap(), emptyList())

    override suspend fun execute(a: Args, ctx: ToolContext): ToolExecution =
        ToolExecution(content = buildJsonObject { put("summary", port.recent(platform.id)) })
}

private class SocialPhoneMediaTool(private val port: SocialPort) : AgentTool {
    override val name = "social_phone_media"
    override val verb = Verb.Query
    override val label = "看手机媒体"
    override val risk = Risk.Read
    override val offScreen = true
    override val capability = SOCIAL
    override val def = ToolDef(name, "列出手机里可发布的图片和视频(名称、大小、路径),给自媒体发布工具选媒体。", emptyMap(), emptyList())

    override suspend fun execute(a: Args, ctx: ToolContext): ToolExecution =
        ToolExecution(content = buildJsonObject { put("summary", port.phoneMedia()) })
}
