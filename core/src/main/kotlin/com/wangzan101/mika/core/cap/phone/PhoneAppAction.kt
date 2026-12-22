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
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.booleanOrNull
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.put
import kotlinx.coroutines.delay

/**
 * 语义 App 动作入口。把 package/action 映射到一个受 AppProtocolGate 保护的
 * 底层手机工具；参数与确认仍由底层工具统一校验，避免模型直接组合屏幕动作绕过协议。
 */
internal class PhoneAppAction(
    private val inner: List<AgentTool>,
) : AgentTool {
    private companion object {
        /** One semantic phone action at a time across concurrent tasks. */
        val deviceGate = Mutex()
    }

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

    override suspend fun execute(a: Args, ctx: ToolContext): ToolExecution =
        deviceGate.withLock { executeOnce(a, ctx) }

    private suspend fun executeOnce(a: Args, ctx: ToolContext): ToolExecution {
        val pkg = a.str("package", max = 200) ?: return fail("app_action_invalid", "package is required")
        val action = a.str("action", max = 40) ?: return fail("app_action_invalid", "action is required")
        val target = a.str("target", max = 200) ?: ""
        val text = a.str("text", max = 1000) ?: ""
        if (action == "search" || action == "input") {
            // Text actions need a focused field. For search, tap the visible search
            // entry first; for input, target can name the field to focus.
            val focusText = if (action == "search") target.ifBlank { "搜索" } else target
            var focusFailure: ToolExecution? = null
            if (focusText.isNotBlank()) {
                val tap = inner.firstOrNull { it.name == "phone_tap_ocr" }
                    ?: return fail("app_action_not_allowed", "底层工具不可用：phone_tap_ocr。")
                val focus = tap.execute(
                    Args(tap.def, buildJsonObject { put("text", focusText) }),
                    ctx,
                )
                if (focus.content["ok"]?.jsonPrimitive?.booleanOrNull == false) {
                    focusFailure = focus
                }
            }
            if (focusFailure != null || action == "input" && focusText.isBlank()) {
                // OCR misses self-drawn / icon-only search entries and some fields.
                // Fall back to the accessibility tree; only return the original
                // OCR failure if no focusable node exists.
                val fallback = focusFromAccessibility(ctx, action == "search", pkg)
                if (fallback != null) {
                    if (fallback.content["ok"]?.jsonPrimitive?.booleanOrNull == false) {
                        return focusFailure ?: fallback
                    }
                } else if (focusFailure != null) {
                    if (action == "search" && pkg == "com.tencent.mm" &&
                        tryWechatSearchEntry(ctx)
                    ) {
                        // The search page is open and "搜索" is visible; it is
                        // safe to type. Never type on an unconfirmed page.
                    } else {
                        return focusFailure
                    }
                }
            }
            val type = inner.firstOrNull { it.name == "phone_type_text" }
                ?: return fail("app_action_not_allowed", "底层工具不可用：phone_type_text。")
            val values = buildJsonObject {
                put("text", text)
                if (action == "search") put("pressEnter", true)
            }
            return type.execute(Args(type.def, values), ctx)
        }
        val (toolName, values) = when (action) {
            "open" -> "phone_launch_app" to buildJsonObject { put("package", pkg) }
            "read" -> "phone_observe" to JsonObject(emptyMap())
            "scroll" -> "phone_scroll" to buildJsonObject { put("direction", target.ifBlank { "down" }) }
            "send" -> "phone_share_text" to buildJsonObject { put("package", pkg); put("text", text) }
            "play", "pay" -> "phone_tap_ocr" to buildJsonObject { put("text", target) }
            else -> return fail("app_action_not_allowed", "不支持的 App 语义动作：$action。")
        }
        val tool = inner.firstOrNull { it.name == toolName }
            ?: return fail("app_action_not_allowed", "底层工具不可用：$toolName。")
        return tool.execute(Args(tool.def, values), ctx)
    }

    private suspend fun focusFromAccessibility(ctx: ToolContext, search: Boolean, pkg: String): ToolExecution? {
        val observe = inner.firstOrNull { it.name == "phone_observe" } ?: return null
        val seen = observe.execute(Args(observe.def, JsonObject(emptyMap())), ctx)
        val content = seen.content
        val screen = (content["screen"] as? JsonObject) ?: content
        fun flatten(nodes: JsonArray?): List<JsonObject> {
            val out = ArrayList<JsonObject>()
            nodes?.forEach { raw ->
                val e = raw as? JsonObject ?: return@forEach
                out += e
                out += flatten(e["children"] as? JsonArray)
            }
            return out
        }
        val nodes = flatten(screen["elements"] as? JsonArray) +
            flatten(screen["tree"] as? JsonArray).flatMap { window ->
                flatten(window["nodes"] as? JsonArray)
            }
        fun text(e: JsonObject, key: String): String =
            e[key]?.jsonPrimitive?.contentOrNull
                ?: e["description"]?.jsonPrimitive?.contentOrNull
                ?: e["hintText"]?.jsonPrimitive?.contentOrNull
                ?: e["text"]?.jsonPrimitive?.contentOrNull
                ?: ""
        val editable = nodes.firstOrNull { e ->
            val role = text(e, "role")
            val name = text(e, "name")
            e["editable"]?.jsonPrimitive?.booleanOrNull == true ||
                role.contains("EditText", ignoreCase = true) ||
                role.contains("TextField", ignoreCase = true) ||
                name.contains("输入框") || name.contains("输入")
        }
        val searchEntry = if (search) nodes.firstOrNull { e ->
            val name = text(e, "name")
            name.contains("搜索") || name.contains("Search", ignoreCase = true) ||
                e["description"]?.jsonPrimitive?.contentOrNull?.contains("搜索") == true
        } else null
        val chosen = editable ?: searchEntry ?: return null
        val snapshotId = (screen["snapshotId"]?.jsonPrimitive?.contentOrNull)
            ?: (content["snapshotId"]?.jsonPrimitive?.contentOrNull)
        val tap = inner.firstOrNull { it.name == "phone_tap" } ?: return null
        val ref = text(chosen, "ref").ifEmpty { text(chosen, "id") }
        val args = if (ref.isNotEmpty() && snapshotId != null) {
            buildJsonObject { put("ref", ref); put("snapshotId", snapshotId) }
        } else {
            val bounds = (chosen["bounds"] as? JsonArray)
                ?.mapNotNull { it.jsonPrimitive.contentOrNull?.toIntOrNull() }
                ?: return null
            if (bounds.size < 4) return null
            buildJsonObject {
                put("x", (bounds[0] + bounds[2]) / 2)
                put("y", (bounds[1] + bounds[3]) / 2)
            }
        }
        return tap.execute(Args(tap.def, args), ctx)
    }

    /**
     * Tap the WeChat top-right search entry, then require the observed page to
     * contain "搜索". This is deliberately a two-step confirmation: a wrong
     * coordinate must fail closed instead of typing into a chat input.
     */
    private suspend fun tryWechatSearchEntry(ctx: ToolContext): Boolean {
        val observe = inner.firstOrNull { it.name == "phone_observe" } ?: return false
        val tap = inner.firstOrNull { it.name == "phone_tap" } ?: return false
        val before = observe.execute(Args(observe.def, JsonObject(emptyMap())), ctx).content
        val viewport = (before["viewport"] as? JsonObject)
        val width = viewport?.get("width")?.jsonPrimitive?.contentOrNull?.toIntOrNull() ?: 1080
        val height = viewport?.get("height")?.jsonPrimitive?.contentOrNull?.toIntOrNull() ?: 2400
        tap.execute(
            Args(tap.def, buildJsonObject {
                put("x", (width * 0.835).toInt())
                put("y", (height * 0.065).toInt())
            }),
            ctx,
        )
        delay(800)
        val after = observe.execute(
            Args(observe.def, buildJsonObject { put("includeOcr", true) }),
            ctx,
        ).content
        return after.toString().contains("搜索")
    }
}
