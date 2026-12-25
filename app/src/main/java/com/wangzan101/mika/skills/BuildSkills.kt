package com.wangzan101.mika.skills

import com.wangzan101.mika.BuildConfig
import com.wangzan101.mika.core.knowledge.GuideCatalog

/**
 * 随包技能的构建期视图。
 * 普通 ACS-6/8/9/10 不展示从 ACS-3 删掉的七个技能；
 * ACS-3 与管理员全权限版（ADMIN_ALL_ACCESS=true，如 ACS-10 管理员版）保留全部技能——
 * 管理员版即使同时带有 ACS_MEMBER=true，也不走 memberRemoved（2026-12-25 修正：
 * 此前 ACS-10管理员版因 ACS_MEMBER=true 优先命中 memberRemoved，会隐藏六个技能）。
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
        // 管理员全权限版（ACS-10管理员版、ACS-8管理员版）保留全部原有技能，不清除任何内置技能。
        BuildConfig.ADMIN_ALL_ACCESS -> emptySet()
        BuildConfig.ACS_MEMBER -> memberRemoved
        BuildConfig.BUILTIN_SKILLS_PRUNED -> allRemoved
        else -> emptySet()
    }

    fun catalog(): GuideCatalog = GuideCatalog.loadBundled().withoutSkills(hidden)

    fun sandboxFiles(): Map<String, ByteArray> = catalog().sandboxFiles()
}
