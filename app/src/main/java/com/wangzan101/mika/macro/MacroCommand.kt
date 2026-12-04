package com.wangzan101.mika.macro

/**
 * 认「照录制跑 X」这类整句命令。
 *
 * 只认**明确的**说法:句子里必须同时有「录制」这个意思和要跑的名字,
 * 而且那条录制真的存在。宁可漏认(退回模型)也不要把普通请求截胡。
 */
object MacroCommand {

    private val PATTERNS = listOf(
        // 照录制跑 头条三滑 / 按录制执行 X / 用录制来 X / 照着我录的 X 跑
        Regex("^(?:照|按|用)(?:着)?(?:我)?(?:录制的?|录的|录制)(?:的)?(?:跑|执行|来|走)[:：\\s]*(.+)$"),
        // 跑一下录制 X / 跑录制 X
        Regex("^跑(?:一下)?(?:那条)?录制[:：\\s]+(.+)$"),
        // 回放录制 X / 回放一下 X
        Regex("^回放(?:一下)?(?:录制|宏)?[:：\\s]+(.+)$"),
    )

    /** 从整句里取出要跑的录制名;不是这种命令就是 null。 */
    fun parse(goal: String): String? {
        val text = goal.trim().replace("。", "").replace("!", "").replace("！", "").trim()
        if (text.isEmpty() || text.length > 60) return null
        for (p in PATTERNS) {
            val m = p.find(text) ?: continue
            val name = m.groupValues[1].trim().trim('「', '」', '\'', '"', '“', '”').trim()
            if (name.isNotEmpty()) return name
        }
        return null
    }
}
