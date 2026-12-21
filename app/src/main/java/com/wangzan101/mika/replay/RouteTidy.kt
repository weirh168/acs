package com.wangzan101.mika.replay

import com.wangzan101.mika.core.replay.Route
import com.wangzan101.mika.core.replay.RouteStep

/**
 * 路线整理:把「连续两次打开同一个应用」这类冗余步骤并掉。
 *
 * 为什么会出现:回放把应用打开了,模型交还后仍然又调了一次「打开」,于是新录的路线
 * 里就有两步一模一样。合并只在**相邻两步是同一动作、同一参数、且是打开/启动类工具**
 * 时进行——同一个按钮连点两下是合理的(例如 + +),不能并。
 */
object RouteTidy {

    private fun opening(tool: String): Boolean {
        val t = tool.lowercase()
        return t.contains("open") || t.contains("launch") || t.contains("start_app") ||
            t.contains("app_launch") || t.contains("open_app")
    }

    fun tidy(route: Route): Route {
        if (route.steps.size < 2) return route
        val kept = ArrayList<RouteStep>(route.steps.size)
        for (step in route.steps) {
            val prev = kept.lastOrNull()
            val redundant = prev != null &&
                opening(step.tool) && opening(prev.tool) &&
                step.tool == prev.tool && key(step) == key(prev)
            if (!redundant) kept += step
        }
        return if (kept.size == route.steps.size) route else route.copy(steps = kept)
    }

    /**
     * 判重只看「打开了谁」,不比整段参数:同样的一次打开,记下来的 JSON 可能多带
     * reason、note 之类的字段,逐字比较会漏掉。
     */
    private fun key(step: RouteStep): String {
        val json = step.argsJson
        for (k in listOf("package", "app", "target", "text", "name")) {
            val m = Regex("\"" + k + "\"\\s*:\\s*\"([^\"]{1,120})\"").find(json)
            if (m != null) return m.groupValues[1]
        }
        return step.target?.name?.takeIf { it.isNotBlank() } ?: json.take(80)
    }
}
