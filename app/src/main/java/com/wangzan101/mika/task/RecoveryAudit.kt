package com.wangzan101.mika.task

import android.content.Context
import java.io.File
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

/** Small local audit trail for startup recovery; shown in Settings › 恢复与修复. */
object RecoveryAudit {
    private fun file(context: Context) = File(context.filesDir, "recovery-audit.log")

    @Synchronized
    fun append(context: Context, message: String) {
        runCatching {
            val stamp = SimpleDateFormat("MM-dd HH:mm:ss", Locale.US).format(Date())
            file(context).appendText("$stamp $message\n")
        }
    }

    fun recent(context: Context, limit: Int = 12): List<String> =
        runCatching {
            file(context).readLines().filter { it.isNotBlank() }.takeLast(limit)
        }.getOrDefault(emptyList())
}
