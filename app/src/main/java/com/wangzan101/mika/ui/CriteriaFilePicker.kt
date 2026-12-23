package com.wangzan101.mika.ui

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import android.os.Environment
import com.wangzan101.mika.R
import com.wangzan101.mika.i18n.tr
import java.io.File
import java.security.MessageDigest

/**
 * 「选文件 → 自动算指纹 → 填进判据」的小选择器。
 *
 * 为什么不走系统文件选择器：系统选择器给的是 content:// URI，拿不到真实路径，
 * 而判据必须是**探针以后读得到的路径**。所以这里直接列常见目录里的文件，
 * 选中的就是一个真路径，判据能立刻用、以后也能复查。
 *
 * 只列文本类文件：判据通常针对自己产出的报表/笔记，列整个相册没意义。
 */
@Composable
internal fun CriteriaFilePicker(onPick: (path: String, sha256: String) -> Unit, onDismiss: () -> Unit) {
    val files = remember { listCriteriaFiles() }
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(tr(R.string.plans_criteria_pick_title)) },
        text = {
            if (files.isEmpty()) {
                Text(tr(R.string.plans_criteria_pick_empty), style = MaterialTheme.typography.bodyMedium)
            } else {
                Column(Modifier.heightIn(max = 360.dp).verticalScroll(rememberScrollState())) {
                    files.forEach { f ->
                        Row(
                            Modifier.fillMaxWidth()
                                .clickable {
                                    val hash = sha256Of(f)
                                    if (hash != null) {
                                        onPick(f.absolutePath, hash)
                                    }
                                }
                                .padding(vertical = 10.dp),
                            horizontalArrangement = Arrangement.SpaceBetween,
                        ) {
                            Text(
                                f.name,
                                style = MaterialTheme.typography.bodyMedium,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis,
                                modifier = Modifier.weight(1f),
                            )
                            Text(
                                "${f.length()} B",
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                            )
                        }
                    }
                }
            }
        },
        confirmButton = {
            TextButton(onClick = onDismiss) { Text(tr(R.string.plans_criteria_pick_cancel)) }
        },
    )
}

/** 判据常用的几个目录；只收文本类文件，按修改时间新的在前。 */
private fun listCriteriaFiles(limit: Int = 30): List<File> {
    val dirs = listOf(
        File(Environment.getExternalStorageDirectory(), "Download"),
        File(Environment.getExternalStorageDirectory(), "Documents"),
        File(Environment.getExternalStorageDirectory(), "Documents/ACS"),
    )
    val exts = setOf("md", "txt", "csv", "json", "log")
    return dirs.asSequence()
        .filter { it.isDirectory }
        .flatMap { d -> (d.listFiles() ?: emptyArray()).asSequence() }
        .filter { it.isFile && it.length() > 0 && it.extension.lowercase() in exts }
        .sortedByDescending { it.lastModified() }
        .take(limit)
        .toList()
}

internal fun sha256Of(file: File): String? = runCatching {
    val md = MessageDigest.getInstance("SHA-256")
    file.inputStream().use { input ->
        val buf = ByteArray(8192)
        while (true) {
            val n = input.read(buf)
            if (n <= 0) break
            md.update(buf, 0, n)
        }
    }
    md.digest().joinToString("") { "%02x".format(it) }
}.getOrNull()
