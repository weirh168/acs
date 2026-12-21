package com.wangzan101.mika.core.cap.interpret

import com.wangzan101.mika.core.prompt.Prompts
import com.wangzan101.mika.core.tool.AgentTool
import com.wangzan101.mika.core.tool.Args
import com.wangzan101.mika.core.tool.Risk
import com.wangzan101.mika.core.tool.ToolContext
import com.wangzan101.mika.core.tool.ToolDef
import com.wangzan101.mika.core.tool.ToolExecution
import com.wangzan101.mika.core.tool.Verb
import com.wangzan101.mika.core.tool.int
import com.wangzan101.mika.core.tool.str
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.booleanOrNull
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.put

/**
 * 面对面同传：开、停、取稿。
 *
 * 三个都**不动屏幕**（`offScreen = true`）：对话板是 Mika 自己的界面，
 * 开它不等于替用户操作别的 App，所以不过锁屏关卡、不进动作清单。
 * 真正的风险是计费（同传按音频时长算），这由用户在设置里自己开，工具只负责开关。
 */
internal object TranslateStart : AgentTool {
    override val capability: String get() = INTERPRET
    override val verb = Verb.TranslateStart
    override val label = "开语音同传"
    override val risk = Risk.Write
    override val offScreen = true
    /** 这组收着时只发它；它被调用后整组展开（stop/transcript 才看得见）。 */
    override val entry = com.wangzan101.mika.core.tool.Entry.Opens

    override val def = ToolDef(
        "translate_start",
        Prompts.tool("translate_start"),
        mapOf(
            "targetLang" to str("对方说的语言代码，如 en / ja / ko；不给就用设置里选的那个。"),
            "ui" to str("board=全屏对话板（面对面，默认）；overlay=只叠一条悬浮字幕（看外语视频/开会）。", listOf("board", "overlay")),
        ),
        emptyList(),
    )

    override fun available(ctx: ToolContext) = ctx.interpretPort != null

    override suspend fun execute(a: Args, ctx: ToolContext): ToolExecution {
        val port = ctx.interpretPort ?: return fail("translate_unavailable", "这台手机没装同传端口")
        val lang = a.str("targetLang", max = 16)?.trim()?.lowercase()?.takeIf { it.isNotEmpty() }
        val ui = a.str("ui", max = 16) ?: "board"
        val overlay = ui == "overlay"
        val err = port.start(lang, overlay)
        return if (err.isEmpty()) {
            ToolExecution(buildJsonObject {
                put("ok", true)
                put("ui", ui)
                put("note", if (overlay) "悬浮字幕已开，字幕贴在屏幕下方" else "对话板已打开")
            })
        } else {
            fail("translate_start_failed", err)
        }
    }

    private fun fail(error: String, message: String) = ToolExecution(buildJsonObject {
        put("ok", false); put("error", error); put("message", message); put("recoverable", false)
    })
}

internal object TranslateStop : AgentTool {
    override val capability: String get() = INTERPRET
    override val verb = Verb.TranslateStop
    override val label = "停语音同传"
    override val risk = Risk.Write
    override val offScreen = true

    override val def = ToolDef("translate_stop", Prompts.tool("translate_stop"), emptyMap(), emptyList())

    override fun available(ctx: ToolContext) = ctx.interpretPort?.isRunning() == true

    override suspend fun execute(a: Args, ctx: ToolContext): ToolExecution {
        ctx.interpretPort?.stop()
        return ToolExecution(buildJsonObject { put("ok", true) })
    }
}

internal object TranslateTranscript : AgentTool {
    override val capability: String get() = INTERPRET
    override val verb = Verb.TranslateRead
    override val label = "读同传记录"
    override val risk = Risk.Read
    override val offScreen = true

    override val def = ToolDef(
        "translate_transcript",
        Prompts.tool("translate_transcript"),
        mapOf("last" to int("取最近几段，默认 10。", 1, 200)),
        emptyList(),
    )

    override fun available(ctx: ToolContext) = ctx.interpretPort != null

    override suspend fun execute(a: Args, ctx: ToolContext): ToolExecution {
        val port = ctx.interpretPort ?: return ToolExecution(buildJsonObject {
            put("ok", false); put("error", "translate_unavailable")
        })
        val last = a.int("last", 1, 200) ?: 10
        val lines = port.transcript(last)
        return ToolExecution(buildJsonObject {
            put("ok", true)
            put("count", lines.size)
            put("running", port.isRunning())
            put("segments", kotlinx.serialization.json.buildJsonArray {
                lines.forEach { l ->
                    add(buildJsonObject {
                        put("seq", l.seq)
                        put("source", l.source)
                        put("target", l.target)
                    })
                }
            })
        })
    }
}

internal object InterpretGroup {
    val tools: List<AgentTool> = listOf(TranslateStart, TranslateStop, TranslateTranscript)
}
