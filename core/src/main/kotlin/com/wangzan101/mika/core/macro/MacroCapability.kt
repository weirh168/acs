package com.wangzan101.mika.core.macro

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
import com.wangzan101.mika.core.tool.str
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put

const val MACRO = "macro"

/** 一条已录制宏的摘要(给模型看,不含坐标)。 */
class MacroBrief(val name: String, val packageName: String, val steps: Int, val runs: Int)

/** 回放结果。 */
/** 回放结果;[stoppedAt]/[expected]/[seen] 用于「对不上时问用户」。 */
class MacroRunResult(
    val ok: Boolean,
    val done: Int,
    val total: Int,
    val failure: String?,
    val stoppedAt: Int = 0,
    val expected: String? = null,
    val seen: String? = null,
    val blindSteps: List<Int> = emptyList(),
)

/**
 * 手动录制的宏:用户自己操作一遍、ACS 原样重放。
 *
 * 和「经验路线」不同,这里不经过模型——被限流的 App 只能靠人手坐标和节奏复制,
 * 模型看图也未必认得。真正的存储与手势在 app 侧,这里只转达。
 */
internal class MacroCapability(private val port: MacroPort?) : Capability {
    override val id = MACRO

    override fun status(): CapabilityStatus =
        if (port == null || port.list().isEmpty()) CapabilityStatus.Unavailable("没有可回放的录制") else CapabilityStatus.Available

    override fun tools(): List<AgentTool> =
        if (port == null) emptyList() else listOf(MacroList { port.list() }, MacroRun { name -> port.run(name) })

    override fun sections(env: PromptEnv): List<String> = listOf(SECTION)

    companion object {
        val KEY = CapabilityKey<MacroCapability>(MACRO)

        /** 只在用户明确要「照录制跑」时用;平时别乱跑别人的录制。 */
        private const val SECTION = "## 手动录制\n" +
            "用户说过「照录制跑」「按我录的来」「用那条宏」或直接点名某条录制时,调用宏工具:\n" +
            "- 先 macro_list 看有哪些录制(名字、哪种 App、几步、跑过几次);\n" +
            "- 再 macro_run 传 name 原样回放。\n" +
            "回放是照人手的坐标和节奏重演,不经过你的判断:不要为了「更准」去先读屏、先点几下,那样会打乱节奏。\n" +
            "工具返回 ok 与步数;没跑成时把 failure 原样告诉用户。"
    }
}

internal class MacroList(private val list: () -> List<MacroBrief>) : AgentTool {
    override val name = "macro_list"
    override val verb = Verb.Query
    override val label = "看录制"
    override val risk = Risk.Read
    override val offScreen = true
    override val def = ToolDef(
        name,
        "列出用户手动录制的操作(名字、目标 App、几步、回放过几次)。用户要「照录制跑」之前先看这个。",
        emptyMap(),
        emptyList(),
    )

    override suspend fun execute(a: Args, ctx: ToolContext): ToolExecution {
        val items = list()
        if (items.isEmpty()) return fail("no_macro", "还没有任何录制;让用户到设置 › 高级与其他 › 维护 › 手动录制 录一条")
        val text = items.joinToString("\n") { "${it.name}（${it.packageName},${it.steps} 步,跑过 ${it.runs} 次）" }
        val payload = buildJsonObject {
            put("count", items.size)
            put("summary", text)
            put(
                "macros",
                kotlinx.serialization.json.JsonArray(
                    items.map { m ->
                        buildJsonObject {
                            put("name", m.name)
                            put("package", m.packageName)
                            put("steps", m.steps)
                            put("runs", m.runs)
                        }
                    },
                ),
            )
        }
        return ToolExecution(content = payload)
    }
}

internal class MacroRun(private val run: suspend (String) -> MacroRunResult) : AgentTool {
    override val name = "macro_run"
    override val verb = Verb.Navigate
    override val label = "原样回放"
    override val risk = Risk.Write
    override val def = ToolDef(
        name,
        "原样回放用户手动录制的一段操作。name 用 macro_list 里的名字。只有用户明确要求照录制跑时才调用。",
        mapOf("name" to str("录制的名字,和 macro_list 返回的一致")),
        listOf("name"),
    )

    override suspend fun execute(a: Args, ctx: ToolContext): ToolExecution {
        val name = a.str("name", max = 40)?.trim().orEmpty()
        if (name.isEmpty()) return fail("missing_name", "name 不能为空")
        val result = run(name)
        if (!result.ok) {
            val why = result.failure ?: "未知原因"
            val detail = buildString {
                append(why)
                if (result.stoppedAt > 0) append("(停在第 ${result.stoppedAt} 步)")
                if (!result.expected.isNullOrBlank()) append(";录制时那里是『${result.expected}』")
                if (!result.seen.isNullOrBlank()) append(";现在屏上是:${result.seen}")
                append("。停下来问用户要不要按录制坐标硬点,不要自己继续点。")
            }
            return fail("macro_mismatch", detail)
        }
        val payload = buildJsonObject {
            put("ok", true)
            put("steps", result.total)
        }
        return ToolExecution(content = payload)
    }
}
