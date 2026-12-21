package com.wangzan101.mika.core.run

import com.wangzan101.mika.core.action.ConfirmChoice
import com.wangzan101.mika.core.agent.Turn
import kotlinx.serialization.json.JsonObject

/** 插件 manifest 声明的自定义工具；实际执行仍走受控的 Python 插件运行时。 */
data class PluginToolSpec(
    val name: String,
    val description: String,
    val properties: Map<String, JsonObject> = emptyMap(),
    val required: List<String> = emptyList(),
    val pluginId: String,
    val toolName: String,
    val timeoutSec: Int = 10,
    /** Host Protocol 服务调用；为空时走插件自定义 tool。 */
    val service: String? = null,
    val method: String? = null,
    val permissions: List<String> = emptyList(),
    val risk: String = "write",
)

@JvmInline value class RunId(val value: String) {
    init { require(value.isNotBlank()) }
    override fun toString(): String = value
}

/** 一次运行的不可变开局信息。后续步骤会补能力、资源预算与审批快照。 */
data class RunSpec(
    val id: RunId,
    val goal: String,
    val threadId: String,
    val priorTurns: List<Turn> = emptyList(),
    val provenance: RunProvenance = RunProvenance(),
    /** null 表示默认能力；子 Run 可给严格子集。 */
    val capabilities: Set<String>? = null,
    /** 条件检查 Run 只允许读取；网页导航作为取得读取对象的准备动作例外。 */
    val readOnly: Boolean = false,
    val parent: RunId? = null,
    val stepBudget: Int? = null,
    /** 主循环、旁路调用和子任务共享的已报告 Token 预算；null 不限制。 */
    val tokenBudget: Long? = null,
    /** 语音短任务:只下发手机操作与基础工具,省掉网页/沙箱/知识类的大段描述(首 token 更快)。 */
    val slimTools: Boolean = false,
    /** 自定义预设的工具白名单；null 表示不额外收窄。只做交集，不能放大已有能力。 */
    val allowedTools: Set<String>? = null,
    /** Creator Runtime 插件声明的自定义工具。 */
    val pluginTools: List<PluginToolSpec> = emptyList(),
    /** 受控 Agent Loop 扩展点：每次工具调用前/后派发；不向插件暴露工具对象或执行句柄。 */
    val beforeTool: (suspend (String, String) -> Unit)? = null,
    val afterTool: (suspend (String, String) -> Unit)? = null,
) {
    init {
        require(goal.isNotBlank() && threadId.isNotBlank())
        require(tokenBudget == null || tokenBudget > 0)
    }
}

/** 从本次对话送给运行的输入。取消走控制通道,不会等在插话队列里。 */
sealed interface RunInput {
    /**
     * 插话是补充:撤掉还在等的模型请求,接在已有历史后面重问(做过的一概保留);正在执行的工具照常做完、结果照记,
     * 撤掉也不丢东西的等待提前结束(见 [waitOrSteer])。
     */
    data class Steer(val messageId: String, val text: String) : RunInput
    /** 和 [Steer] 走同一条路(旧入口的名字)。 */
    data class Redirect(val messageId: String, val text: String) : RunInput
    data class Answer(val text: String, val askId: String? = null) : RunInput
    data class Confirm(val choice: ConfirmChoice, val askId: String? = null) : RunInput
    data class HandBack(val result: com.wangzan101.mika.core.tool.HandBack, val askId: String? = null) : RunInput
    data object Cancel : RunInput
}

enum class InputReceipt { Accepted, NoPendingInteraction, NextTask, Closed }

sealed interface RunPhase {
    data object Queued : RunPhase
    data object Preparing : RunPhase
    data object Running : RunPhase
    data class WaitingUser(val askId: String? = null) : RunPhase
    data class Parked(val askId: String) : RunPhase
    data class Paused(val reason: String) : RunPhase
    data object Finishing : RunPhase
    data object Aftercare : RunPhase
    data object Ended : RunPhase
    data object Interrupted : RunPhase
}
