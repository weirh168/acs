package com.wangzan101.mika.core.cap.phone

import com.wangzan101.mika.core.tool.AgentTool
import com.wangzan101.mika.core.tool.AppConfirmation
import com.wangzan101.mika.core.tool.Args
import com.wangzan101.mika.core.tool.ToolContext
import com.wangzan101.mika.core.tool.ToolExecution
import com.wangzan101.mika.core.tool.Verb
import com.wangzan101.mika.core.tool.fail
import com.wangzan101.mika.core.tool.str
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import java.util.UUID

/**
 * 统一 App 协议门禁：已知 App 的敏感屏幕动作必须 confirmed；
 * 批量/命令/打开链接等可绕过协议的工具在协议 App 内直接拒绝。
 */
internal class AppProtocolGate(
    private val inner: AgentTool,
    private val phone: PhoneCapability,
) : AgentTool by inner {
    override suspend fun execute(a: Args, ctx: ToolContext): ToolExecution {
        fun audit(message: String) = runCatching { ctx.config.audit?.invoke(message) }
        val pkg = when (inner.verb) {
            Verb.LaunchApp, Verb.ShareText -> a.str("package", max = 200)
            else -> runCatching { phone.screen.foregroundPackages() }.getOrNull()?.firstOrNull()
        }
        if (pkg != null && pkg in AppProtocolPolicy.PACKAGES) {
            if (inner.verb in BLOCKED) {
                audit("app_blocked: ${inner.verb} @ $pkg")
                return fail("app_action_not_allowed", "该工具会绕过 $pkg 的 App 协议，请使用协议允许的单步操作。")
            }
            val action = AppProtocolPolicy.actionOf(inner.verb, pkg)
                ?: return fail("app_action_not_allowed", "$pkg 不支持 ${inner.verb} 对应的 App 动作。")
            if (!AppProtocolPolicy.allows(pkg, action)) {
                audit("app_action_not_allowed: $action @ $pkg")
                return fail("app_action_not_allowed", "该动作不在 $pkg 的 App 协议 allowlist 中。")
            }
            val lowPower = ctx.config.mobileLowPowerNow?.invoke() ?: ctx.config.mobileLowPower
            if (lowPower && AppProtocolPolicy.isSensitive(action)) {
                audit("low_power_paused: app $action @ $pkg")
                return fail("low_power_paused", "手机低电，已暂停敏感 App 动作：$action @ $pkg。")
            }
            if (AppProtocolPolicy.isSensitive(action)) {
                val askedAtMs = System.currentTimeMillis()
                val answer = ctx.ask?.awaitAnswer(
                    "App 协议敏感动作：$action（${inner.verb}）@ $pkg。请确认是否仅允许这一次？",
                    listOf("允许一次", "拒绝"),
                )
                if (answer != "允许一次") {
                    audit("confirmation_denied: $action @ $pkg")
                    ctx.deniedSensitiveAction = "${inner.verb} @ $pkg"
                    return fail("confirmation_required", "用户未确认该 App 敏感动作，已拒绝。")
                }
                val token = UUID.randomUUID().toString()
                val argsJson = a.o.toString()
                val scope = ctx.config.conversationId ?: "task"
                ctx.appConfirmation = AppConfirmation(token, pkg, action, argsJson, scope, askedAtMs)
                return try {
                    val current = ctx.appConfirmation
                    if (current == null || current.nonce != token ||
                        !current.matches(pkg, action, argsJson, scope)) {
                        audit("confirmation_invalid_or_expired: $action @ $pkg")
                        return fail("confirmation_invalid", "App 确认令牌已失效或与本次动作不匹配。")
                    }
                    val approved = Args(
                        inner.def,
                        JsonObject(a.o + ("confirmed" to JsonPrimitive(true))),
                    )
                    audit("confirmation_allowed: $action @ $pkg")
                    inner.execute(approved, ctx)
                } finally {
                    ctx.appConfirmation = null
                }
            }
        }
        return inner.execute(a, ctx)
    }

    private companion object {
        val BLOCKED = setOf(Verb.OpenLink, Verb.PhoneRun, Verb.PhoneCommand, Verb.PhoneGesture)
    }
}
