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

    /** 一条被读出来的样本（只解我们写进去的那几个字段）。 */
    data class Sample(val macroId: String, val app: String, val note: String, val at: String)

    /**
     * 同一条录像最近是不是反复倒在同一件事上。
     *
     * 认知循环里"负结果要能指导下一次"：如果同一个坑踩了三次，
     * 就不该再装作能自动跑通——直接告诉用户"这条该重录了"，比反复失败有用。
     */
    fun repeatAdvice(context: Context, macroId: String, misses: Int, threshold: Int = 3): String? {
        if (misses < threshold) return null
        val recent = read(context).filter { it.macroId == macroId }.takeLast(5)
        if (recent.size < threshold) return null
        val notes = recent.map { it.note }.distinct()
        val sameReason = notes.size == 1 && notes.first().isNotBlank()
        return if (sameReason) {
            "这条录像已经连续 $misses 次没成，都是同一个原因「${notes.first().take(60)}」——建议重新录一遍"
        } else {
            "这条录像已经连续 $misses 次没成（原因不同），建议重新录一遍"
        }
    }

    /** 读回样本（最新的在最后）。读不到就当空的，不影响主流程。 */
    fun read(context: Context): List<Sample> = runCatching {
        val base = context.getExternalFilesDir(null) ?: context.filesDir
        val file = File(File(base, "macro"), FILE)
        if (!file.exists()) return emptyList()
        file.readLines()
            .mapNotNull { line -> parse(line) }
    }.getOrDefault(emptyList())

    /** 极简解析：只按我们自己的写法规整地取字段，够用即可。 */
    private fun parse(line: String): Sample? {
        fun field(name: String): String {
            val key = "\"$name\":\""
            val i = line.indexOf(key)
            if (i < 0) return ""
            val start = i + key.length
            val end = line.indexOf('"', start)
            return if (end > start) line.substring(start, end) else ""
        }
        val id = field("id")
        if (id.isEmpty()) return null
        return Sample(id, field("app"), field("note"), field("at"))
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
