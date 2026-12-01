package com.wangzan101.mika.core.action

/** P0:风控信号词。命中就停任务、不重试、交回人工——手册里"没触发限流≠合规"。 */
object RiskWatch {
    private val words = listOf(
        "验证码", "获取验证码", "滑动验证", "拖动滑块", "请完成验证", "安全验证",
        "操作频繁", "操作太频繁", "稍后再试", "请稍后重试", "访问过于频繁",
        "安全提醒", "账号异常", "环境异常", "限制登录", "存在风险", "风险操作",
        "账号被限制", "该功能暂不可用",
    )

    /** 返回命中的词,没命中返回 null。 */
    fun hit(screenText: String): String? = words.firstOrNull { it in screenText }
}
