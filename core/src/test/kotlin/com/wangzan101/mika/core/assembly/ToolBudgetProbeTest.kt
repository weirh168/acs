package com.wangzan101.mika.core.assembly

import com.wangzan101.mika.core.tool.FakeScreen
import org.junit.Test

/** 只为看清发给模型的工具体积(不被 assert 挡着),跑 :core:test --tests ToolBudgetProbeTest 看输出。 */
class ToolBudgetProbeTest {
    @Test fun printBudget() {
        val tools = toolDispatcher(FakeScreen())
        val all = tools.definitions()
        val rows = all.map { it.name to (it.name.length + it.description.length + it.parametersJsonSchema.length) }
            .sortedByDescending { it.second }
        var total = 0
        rows.forEach { (n, s) -> total += s; println("TOOL " + s + " " + n) }
        println("TOOLS_TOTAL " + rows.size + " " + total)
        tools.preload("open calculator", emptyList())
        tools.expand("phone")
        val now = tools.offeredNow()
        println("OFFERED " + now.size + " " + now.sumOf { it.name.length + it.description.length + it.parametersJsonSchema.length })
        println("OFFERED_NAMES " + now.joinToString(",") { it.name })
    }
}
