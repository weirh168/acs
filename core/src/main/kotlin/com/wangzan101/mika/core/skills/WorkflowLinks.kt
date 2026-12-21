package com.wangzan101.mika.core.skills

import com.wangzan101.mika.core.knowledge.FrontMatter

/** Creator Runtime 预设把关联 Workflow 的名称解析成可读说明，供任务目标引用。 */
object WorkflowLinks {
    fun summary(store: PersonalSkills, names: List<String>): String =
        names.mapNotNull { name ->
            val skill = store.get(name) ?: return@mapNotNull null
            val meta = runCatching { FrontMatter.parse(skill.markdown).first }.getOrNull()
                ?: return@mapNotNull "• $name"
            val display = meta["display"]?.toString()?.takeIf { it.isNotBlank() } ?: name
            val description = meta["description"]?.toString()?.takeIf { it.isNotBlank() }.orEmpty()
            "• $display ($name)" + if (description.isNotEmpty()) ": $description" else ""
        }.joinToString("\n")
}
