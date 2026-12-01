package com.wangzan101.mika.core.action

/** P4:调用指纹。同一工具、同一组参数(忽略空白与大小写)得到同一个 opId,用于幂等。 */
object OpIds {
    fun of(tool: String, argsJson: String): String {
        val norm = argsJson.replace(Regex("\\s+"), "").lowercase()
        return tool + "#" + norm.hashCode().toString(16)
    }
}
