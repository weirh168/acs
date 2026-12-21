package com.wangzan101.mika.core.cap.phone

import com.wangzan101.mika.core.tool.AgentTool
import com.wangzan101.mika.core.tool.Args
import com.wangzan101.mika.core.tool.Risk
import com.wangzan101.mika.core.tool.ToolContext
import com.wangzan101.mika.core.tool.ToolDef
import com.wangzan101.mika.core.tool.ToolExecution
import com.wangzan101.mika.core.tool.Verb
import com.wangzan101.mika.core.tool.fail
import com.wangzan101.mika.core.tool.str
import com.wangzan101.mika.core.prompt.Prompts
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put

/**
 * 语义 App 动作入口。把 package/action 映射到一个受 AppProtocolGate 保护的
 * 底层手机工具；参数与确认仍由底层工具统一校验，避免模型直接组合屏幕动作绕过协议。
 */
internal class PhoneAppAction(
    private val inner: List<AgentTool>,
) : AgentTool {
    override val capability: String = PHONE
    override val def = ToolDef(
        "phone_app_action",
        Prompts.tool("phone_app_action"),
        mapOf(
            "package" to str("Exact Android package name."),
            "action" to str("Semantic action.", listOf(
                "open", "read", "scroll", "send", "search", "play", "pay", "input",
            )),
            "target" to str("Optional target text or direction."),
            "text" to str("Optional text for send/search/input."),
        ),
    )
    override val risk: Risk = Risk.Write
    override val verb: Verb = Verb.LaunchApp
    override val showsScreenAfter: Boolean = true

    override suspend fun execute(a: Args, ctx: ToolContext): ToolExecution {
        val pkg = a.str("package", max = 200) ?: return fail("app_action_invalid", "package is required")
        val action = a.str("action", max = 40) ?: return fail("app_action_invalid", "action is required")
        val target = a.str("target", max = 200) ?: ""
        val text = a.str("text", max = 1000) ?: ""
        val (toolName, values) = when (action) {
            "open" -> "phone_launch_app" to buildJsonObject { put("package", pkg) }
            "read" -> "phone_observe" to JsonObject(emptyMap())
            "scroll" -> "phone_scroll" to buildJsonObject { put("direction", target.ifBlank { "down" }) }
            "send" -> "phone_share_text" to buildJsonObject { put("package", pkg); put("text", text) }
            "search", "input" -> "phone_type_text" to buildJsonObject { put("text", text) }
            "play", "pay" -> "phone_tap_ocr" to buildJsonObject { put("text", target) }
            else -> return fail("app_action_not_allowed", "不支持的 App 语义动作：$action。")
        }
        val tool = inner.firstOrNull { it.name == toolName }
            ?: return fail("app_action_not_allowed", "底层工具不可用：$toolName。")
        return tool.execute(Args(tool.def, values), ctx)
    }
}
