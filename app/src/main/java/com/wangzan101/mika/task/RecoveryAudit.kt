package com.wangzan101.mika.task

import android.content.Context
import java.io.File
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

/** Small local audit trail for startup recovery; shown in Settings › 恢复与修复. */
object RecoveryAudit {
    private const val MAX_LINES = 1000
    private const val KEEP_LINES = 800

    private fun file(context: Context) = File(context.filesDir, "recovery-audit.log")

    @Synchronized
    fun append(context: Context, message: String) {
        runCatching {
            val stamp = SimpleDateFormat("MM-dd HH:mm:ss", Locale.US).format(Date())
            val log = file(context)
            log.appendText("$stamp $message\n")
            val lines = log.readLines().filter { it.isNotBlank() }
            if (lines.size > MAX_LINES) {
                log.writeText(lines.takeLast(KEEP_LINES).joinToString("\n", postfix = "\n"))
            }
        }
    }

    @Synchronized
    fun all(context: Context): List<String> =
        runCatching { file(context).readLines().filter { it.isNotBlank() } }.getOrDefault(emptyList())

    fun recent(context: Context, limit: Int = 12): List<String> =
        all(context).takeLast(limit)

    /** Writes the complete audit trail to an app-external file and returns it. */
    @Synchronized
    fun exportToFile(context: Context): File? = runCatching {
        val dir = context.getExternalFilesDir(null) ?: context.filesDir
        val out = File(dir, "recovery-audit.txt")
        out.writeText(all(context).joinToString("\n", postfix = "\n"))
        out
    }.getOrNull()

    @Synchronized
    fun clear(context: Context): Boolean = runCatching { file(context).delete() || !file(context).exists() }.getOrDefault(false)
}
