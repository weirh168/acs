package com.wangzan101.mika.core.macro

/**
 * app 侧给核心的那一头:列出现有录制、按名字原样回放。
 *
 * 核心不知道坐标、屏幕尺寸和无障碍怎么点,只知道「有这么几条录制」和「跑哪一条、成没成」。
 */
interface MacroPort {
    fun list(): List<MacroBrief>
    suspend fun run(name: String): MacroRunResult
}
