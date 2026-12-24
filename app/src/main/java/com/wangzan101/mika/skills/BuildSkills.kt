package com.wangzan101.mika.skills

import com.wangzan101.mika.BuildConfig
import com.wangzan101.mika.core.knowledge.GuideCatalog

/**
 * 随包技能的构建期视图。
 * 普通 ACS-6/8/9/10 不展示从 ACS-3 删掉的七个技能；
 * ACS-3 与管理员全权限版（BUILTIN_SKILLS_PRUNED=false）保留全部技能。
 */
object BuildSkills {
    private val allRemoved = setOf(
        "construction-scheme",
        "fuyuntang-bazi",
        "jinbiao-fengshui",
        "mark-six-m23",
        "mark-six-zodiac",
        "sanliao-fengshui",
        "xingqi-fengshui",
    )
    private val memberRemoved = setOf(
        "fuyuntang-bazi",
        "jinbiao-fengshui",
        "mark-six-m23",
        "mark-six-zodiac",
        "sanliao-fengshui",
        "xingqi-fengshui",
    )
    val hidden: Set<String> = when {
        BuildConfig.ACS_MEMBER -> memberRemoved
        BuildConfig.BUILTIN_SKILLS_PRUNED -> allRemoved
        else -> emptySet()
    }

    fun catalog(): GuideCatalog = GuideCatalog.loadBundled().withoutSkills(hidden)

    fun sandboxFiles(): Map<String, ByteArray> = catalog().sandboxFiles()
}
