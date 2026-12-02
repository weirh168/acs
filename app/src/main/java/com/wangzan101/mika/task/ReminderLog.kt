package com.wangzan101.mika.task

import android.content.Context
import java.io.File
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

/**
 * 提醒链路的常开日志。
 *
 * 以前只有「测试钩子 armed」时才写 voice-probe.txt,所以正常的 22:00 提醒响没响、念没念、
 * 有没有点「已收到」——事后**一点痕迹都没有**,用户只能说「没响」,我们只能猜。
 *
 * 这里每次触发都留一行(带时间),文件固定在 files/reminder.log,超过 128 KB 只留最近 400 行。
 * 它同时服务于两件事:用户/开发者排障,以及设置页「上次提醒」那行摘要素。
 */
object ReminderLog {
    private const val FILE = "reminder.log"
    private const val MAX_BYTES = 128 * 1024
    private const val KEEP_LINES = 400

    private val stamp = SimpleDateFormat("MM-dd HH:mm:ss", Locale.US)

    @Synchronized
    fun append(context: Context, line: String) {
        runCatching {
            val dir = context.getExternalFilesDir(null) ?: context.filesDir
            val file = File(dir, FILE)
            file.appendText(stamp.format(Date()) + " " + line + "\n")
            if (file.length() > MAX_BYTES) trim(file)
        }
    }

    /** 只留最近的若干行,避免长期使用把文件撑大。 */
    private fun trim(file: File) {
        val lines = file.readLines()
        file.writeText(lines.takeLast(KEEP_LINES).joinToString("\n", postfix = "\n"))
    }

    /** 最近 n 行,设置页/诊断用。 */
    @Synchronized
    fun tail(context: Context, n: Int = 20): List<String> = runCatching {
        val dir = context.getExternalFilesDir(null) ?: context.filesDir
        val file = File(dir, FILE)
        if (!file.exists()) emptyList() else file.readLines().takeLast(n)
    }.getOrDefault(emptyList())
}
