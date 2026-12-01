package com.wangzan101.mika.core.agent

/**
 * 1.89:每次运行开局的提示词体积(系统提示 / 工具描述),写文件给真机看。
 * 手机上没法读 logcat,不清这两项就不知道 token 花在哪。
 */
object PromptMetrics {
    /** 宿主接一个出口(写文件);没接就没有开销。 */
    var sink: ((String) -> Unit)? = null

    /** 1.96:每次模型调用的用量(含缓存命中),用来判断服务端有没有缓存前缀。 */
    /** 2.3:记下每一步实际执行了哪个工具,用来数轮次、找冗余观察。 */
    fun tool(step: Int, name: String) {
        val fn = sink ?: return
        runCatching { fn("tool step=" + step + " name=" + name) }
    }

    /** 2.5:记工具结果(ok/error + 首段内容),用来定位“动作失败但没人知道”。 */
    fun toolResult(step: Int, name: String, isError: Boolean, content: String) {
        val fn = sink ?: return
        runCatching {
            fn("result step=" + step + " name=" + name + (if (isError) " error=1" else " ok=1") + " " +
                content.replace('\n', ' ').take(160))
        }
    }

    fun call(step: Int, input: Int, output: Int, cached: Int, ms: Long, specs: Int = -1, sysChars: Int = -1) {
        val fn = sink ?: return
        runCatching { fn("call step=" + step + " specs=" + specs + " sys=" + sysChars + " in=" + input + " out=" + output + " cached=" + cached + " ms=" + ms) }
    }

    /** 1.98:任务正常结束时记一行步数,用来统计「一个任务要几轮」。 */
    fun done(steps: Int, ms: Long) {
        val fn = sink ?: return
        runCatching { fn("done steps=" + steps + " ms=" + ms) }
    }

    fun report(system: String, tools: List<com.wangzan101.mika.core.model.ToolSpec>, offered: List<com.wangzan101.mika.core.model.ToolSpec> = tools) {
        val fn = sink ?: return
        val toolChars = tools.sumOf { it.name.length + it.description.length + it.parametersJsonSchema.length }
        val offeredChars = offered.sumOf { it.name.length + it.description.length + it.parametersJsonSchema.length }
        val biggest = offered.map { it.name to (it.name.length + it.description.length + it.parametersJsonSchema.length) }
            .sortedByDescending { it.second }.take(8).joinToString(",") { it.first + ":" + it.second }
        runCatching { fn("note=1 system=" + system.length + " allTools=" + tools.size + " allChars=" + toolChars + " offered=" + offered.size + " offeredChars=" + offeredChars + " top=" + biggest) }
    }
}
