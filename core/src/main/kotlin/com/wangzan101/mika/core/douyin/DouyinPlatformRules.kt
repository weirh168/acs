package com.wangzan101.mika.core.douyin

/**
 * 一稿多平台:各平台的硬约束和写法差异。
 *
 * 为什么放在代码里而不是让模型记:标题字数、话题数量这些是硬限制,记错了就是白改；
 * 复盘时也要靠同一张表对齐口径。这是平台公开的规则摘要,真发之前仍要以 App 里的提示为准。
 */
object DouyinPlatformRules {

    data class Rule(
        val id: String,
        val name: String,
        val titleMax: Int,
        val topicMax: Int,
        val topicMin: Int,
        val form: String,
        val tone: String,
        val notes: String,
    )

    val all = listOf(
        Rule(
            "douyin", "抖音", 55, 5, 3,
            "竖屏视频",
            "开头 3 秒必须给信息,口语、短句",
            "话题 3-5 个:3 个垂直 + 2 个泛流量;标题别堆叹号;正文可再加一句钩子",
        ),
        Rule(
            "xiaohongshu", "小红书", 20, 10, 3,
            "竖屏图文或视频",
            "第一人称、像朋友分享、可用「我」和具体细节",
            "标题 20 字内且要带情绪/结论;正文分点写,每点一句;话题 3-10 个,结尾放",
        ),
        Rule(
            "shipinhao", "视频号", 16, 0, 0,
            "竖屏视频",
            "平实、口语,像跟熟人讲话",
            "标题很短,话题基本不用;描述里可加一句引导「点个关注」",
        ),
        Rule(
            "bilibili", "B站", 80, 8, 3,
            "横屏视频",
            "信息密度高、可玩梗,标题允许长一点",
            "标题 80 字内,前置关键词;简介写清讲什么、多长;话题 3-8 个",
        ),
        Rule(
            "kuaishou", "快手", 30, 4, 2,
            "竖屏视频",
            "直接、实在,少修饰",
            "标题 30 字内;话题 2-4 个,口语化",
        ),
        Rule(
            "toutiao", "今日头条", 30, 0, 0,
            "视频或文章",
            "信息型,标题把结论说清",
            "标题 30 字内不带话题;正文首段交代背景",
        ),
        Rule(
            "gongzhonghao", "公众号", 64, 0, 0,
            "文章",
            "可展开讲,结构清晰",
            "标题 64 字内;正文要有小标题和结论;不带话题标签",
        ),
    )

    fun format(platforms: List<String>?): String {
        val want = platforms?.map { it.lowercase().trim() }?.filter { it.isNotEmpty() }?.toSet()
        val picked = if (want.isNullOrEmpty()) all else all.filter { it.id in want || it.name in want }
        if (picked.isEmpty()) return "没有匹配的平台;可用:" + all.joinToString(" / ") { it.name }
        val sb = StringBuilder()
        picked.forEach { r ->
            sb.append("【").append(r.name).append("】(").append(r.form).append(")\n")
            sb.append("  标题上限 ").append(r.titleMax).append(" 字")
            if (r.topicMax > 0) sb.append(";话题 ").append(r.topicMin).append('-').append(r.topicMax).append(" 个")
            else sb.append(";不用话题")
            sb.append('\n').append("  语气:").append(r.tone).append('\n')
            sb.append("  要点:").append(r.notes).append('\n')
        }
        return sb.toString()
    }
}
