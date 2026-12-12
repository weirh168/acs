package com.wangzan101.mika.macro

import android.content.Context
import android.util.Log
import java.io.File
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

/**
 * 回放失败的样本库。
 *
 * 认知循环里最容易被忽略的一条：**被证伪的尝试也是结果**。
 * 现在录像失败只弹一句提示，下次遇到同一个坑照样踩——
 * 比如某 App 把「发送」改成了「发 送」，找字符永远匹配不上，但没人记得这件事。
 *
 * 这里把每次"没做成/没到预期"落成一行 jsonl，字段只留能指导下次的：
 * 哪个 App、哪段录像、卡在第几步、期望什么、实际看到什么。
 *
 * 写只写不读（这一版）——先攒样本，等有足够的量再决定怎么反哺回放策略，
 * 不急着自动改行为，免得把偶发噪声学成规则。
 */
internal object MacroFailureLog {

    private const val TAG = "MIKA-MACRO"
    private const val FILE = "macro-failures.jsonl"

    /** 一条失败样本。字段名短，方便以后用 shell/python 直接聚合。 */
    fun record(
        context: Context,
        macroId: String,
        macroName: String,
        packageName: String,
        step: Int?,
        kind: String,
        expected: String?,
        seen: String?,
        note: String,
    ) {
        runCatching {
            // 优先外部目录：filesDir 非 debuggable 时 adb 拉不到，等于没证据
            val base = context.getExternalFilesDir(null) ?: context.filesDir
            val dir = File(base, "macro").apply { mkdirs() }
            val stamp = SimpleDateFormat("yyyy-MM-dd'T'HH:mm:ss", Locale.US).format(Date())
            val line = buildString {
                append("{")
                append("\"at\":\"").append(stamp).append("\",")
                append("\"app\":").append(quote(packageName)).append(",")
                append("\"macro\":").append(quote(macroName)).append(",")
                append("\"id\":").append(quote(macroId)).append(",")
                append("\"step\":").append(step ?: -1).append(",")
                append("\"kind\":").append(quote(kind)).append(",")
                append("\"expected\":").append(quote(expected.orEmpty())).append(",")
                append("\"seen\":").append(quote(seen.orEmpty())).append(",")
                append("\"note\":").append(quote(note))
                append("}")
            }
            File(dir, FILE).appendText(line + "\n")
            Log.i(TAG, "失败样本已记：$note")
        }.onFailure { Log.w(TAG, "失败样本写不进去：${it.message}") }
    }

    /** 最小的 JSON 字符串转义：这些字段都是我们自己拼的，不引序列化库。 */
    private fun quote(s: String): String {
        val sb = StringBuilder(s.length + 2)
        sb.append('"')
        for (c in s) {
            when (c) {
                '"' -> sb.append("\\\"")
                '\\' -> sb.append("\\\\")
                '\n' -> sb.append("\\n")
                '\r' -> sb.append("\\r")
                '\t' -> sb.append("\\t")
                else -> if (c < ' ') sb.append(' ') else sb.append(c)
            }
        }
        sb.append('"')
        return sb.toString()
    }
}
