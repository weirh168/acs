package com.wangzan101.mika.core.cap.sandbox

import com.wangzan101.mika.core.tool.AgentTool
import com.wangzan101.mika.core.tool.Args
import com.wangzan101.mika.core.tool.Risk
import com.wangzan101.mika.core.tool.ToolContext
import com.wangzan101.mika.core.tool.ToolDef
import com.wangzan101.mika.core.tool.ToolExecution
import com.wangzan101.mika.core.tool.Verb
import com.wangzan101.mika.core.run.PluginToolSpec
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject

/**
 * 插件自定义工具的宿主端代理。工具 schema 来自插件 manifest，
 * 执行时只调用沙箱里的 plugin_runtime.py，不把插件代码加载进 App 进程。
 */
internal class PluginTool(private val spec: PluginToolSpec) : AgentTool {
    override val def = ToolDef(spec.name, spec.description, spec.properties, spec.required)
    override val verb = Verb.RunBundledScript
    override val label: String? = null
    override val risk = if (spec.risk == "read") Risk.Read else Risk.Write
    override val logged = true

    override fun available(ctx: ToolContext): Boolean = ctx.sandboxRunner != null

    override suspend fun execute(a: Args, ctx: ToolContext): ToolExecution {
        val argv = if (spec.service != null && spec.method != null) {
            listOf(
                "host", "--name", spec.pluginId,
                "--service", spec.service,
                "--method", spec.method,
                "--args-json", a.o.toString(),
            )
        } else {
            listOf(
                "run", "--name", spec.pluginId,
                "--tool", spec.toolName,
                "--args-json", a.o.toString(),
            )
        }
        val call = Args(RunBundledScript.def, buildJsonObject {
            put("source", JsonPrimitive("skills/creator"))
            put("script", JsonPrimitive("scripts/plugin_runtime.py"))
            put("args", JsonArray(argv.map(::JsonPrimitive)))
            put("timeoutSec", JsonPrimitive(spec.timeoutSec))
        })
        return ctx.sandboxRunner!!.run { ws, ready ->
            runScript(call, ws, ready.network, ctx.callId, ctx.sub, ctx.tools)
        }
    }
}
