package com.wangzan101.mika.core.replay

/**
 * 1.61:把一条做法导出成 YAML(文字报告 + 步骤清单),方便拷到电脑做回归或用例分享。
 * 只读 [Route],不改任何东西;导出内容是给人/工具看的,不含用户原话里的槽值。
 */
object RouteYaml {
    fun of(r: Route): String = buildString {
        appendLine("# ACS 做法导出 v1")
        appendLine("acs:")
        appendLine("  id: " + q(r.id))
        appendLine("  template: " + q(r.template))
        appendLine("  slots: " + r.slots)
        appendLine("  packages: [" + r.packages.joinToString(", ") { q(it) } + "]")
        appendLine("  stats:")
        appendLine("    successes: " + r.successes)
        appendLine("    consecutiveMisses: " + r.consecutiveMisses)
        appendLine("    missStep: " + (r.missStep?.plus(1)?.toString() ?: "null"))
        r.missReason?.let { appendLine("    missReason: " + q(it)) }
        r.disabled.let { appendLine("  disabled: " + it) }
        appendLine("  steps:")
        r.steps.forEachIndexed { i, s ->
            appendLine("    - index: " + (i + 1))
            appendLine("      tool: " + q(s.tool))
            appendLine("      args: " + q(s.argsJson))
            s.target?.let { t ->
                appendLine("      target:")
                appendLine("        role: " + q(t.role))
                appendLine("        name: " + q(t.name))
                t.resourceId?.let { appendLine("        resourceId: " + q(it)) }
                appendLine("        bounds: [" + t.bounds.joinToString(", ") + "]")
                appendLine("        ordinal: " + t.ordinal)
            }
            if (s.before.texts.isNotEmpty()) appendLine("      before: [" + s.before.texts.joinToString(", ") { q(it) } + "]")
            if (s.after.texts.isNotEmpty()) appendLine("      after: [" + s.after.texts.joinToString(", ") { q(it) } + "]")
        }
    }

    private fun q(s: String): String = "\"" + s.replace("\\", "\\\\").replace("\"", "\\\"") + "\""
}
