package com.wangzan101.mika.core.cap.interpret

import com.wangzan101.mika.core.capability.Capability
import com.wangzan101.mika.core.capability.CapabilityKey
import com.wangzan101.mika.core.capability.CapabilityStatus
import com.wangzan101.mika.core.capability.PromptEnv
import com.wangzan101.mika.core.prompt.Prompts
import com.wangzan101.mika.core.tool.AgentTool
import com.wangzan101.mika.core.tool.ToolContext

internal const val INTERPRET = "interpret"

/** 同传里翻好的一段。 */
class InterpretLine(val seq: Int, val source: String, val target: String)

/**
 * 面对面同传的端口。
 *
 * 引擎在 app 侧（`voice/LiveTranslate`：麦克风 + 百炼实时同传 + 译文语音），
 * core 只声明"agent 能拿它做什么"。没配置 Key、没给端口时工具不登记——
 * 和 root 一样：能力不具备就不该出现在工具表里。
 */
interface InterpretPort {
    /** 开同传。返回空串表示成功。[targetLang] 为空时用设置里的；[overlay] 为真只叠悬浮字幕、不开全屏界面。 */
    suspend fun start(targetLang: String?, overlay: Boolean): String

    /** 停同传（顺带撤掉悬浮字幕）。 */
    suspend fun stop()

    /** 最近 [last] 段。会话已关掉时返回最后一场的落盘文本。 */
    fun transcript(last: Int): List<InterpretLine>

    fun isRunning(): Boolean
}

/**
 * 端口由 App 在启动时装进来。
 *
 * 为什么用这个静态入口而不是往 [com.wangzan101.mika.core.assembly.TaskTools.toolDispatcher] 再加一个参数：
 * 那个函数已经有四十多个参数，加一个只为一组工具服务的端口会让每个调用点都要跟着改，
 * 而端口本身是"有没有装进来"的事实——装进来就登记工具，没装就不登记，语义上本来就是全局的。
 */
object InterpretPorts {
    @Volatile
    var port: InterpretPort? = null

    fun installed(): Boolean = port != null
}

internal class InterpretCapability(val port: InterpretPort) : Capability {
    override val id = INTERPRET

    override fun status(): CapabilityStatus = CapabilityStatus.Available

    override fun tools(): List<AgentTool> = InterpretGroup.tools

    override fun sections(env: PromptEnv): List<String> =
        if (InterpretGroup.tools.any { it.name in env.offered }) listOf(env.gate(Prompts.capability(INTERPRET)))
        else emptyList()

    override fun onTaskStart(ctx: ToolContext) {
        ctx[KEY] = this
    }

    companion object {
        val KEY = CapabilityKey<InterpretCapability>(INTERPRET)
    }
}

internal val ToolContext.interpretPort: InterpretPort? get() = this[InterpretCapability.KEY]?.port
