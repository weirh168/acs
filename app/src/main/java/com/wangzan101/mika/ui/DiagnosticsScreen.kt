package com.wangzan101.mika.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalClipboardManager
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.foundation.clickable
import androidx.compose.foundation.shape.RoundedCornerShape
import com.wangzan101.mika.R
import com.wangzan101.mika.i18n.tr
import com.wangzan101.mika.ui.components.GroupCard
import com.wangzan101.mika.ui.components.PageScaffold
import com.wangzan101.mika.ui.theme.MikaTheme
import java.io.File

/**
 * 诊断日志页:把 files/ 下几个探针文件直接摊在 App 里看。
 *
 * 以前「没响」「没接」只能连电脑 `adb shell tail`,用户自己看不到,也没法截图给客服。
 * 这里按文件分页,只读最后 200 行,可一键复制。
 */
private val LOG_FILES = listOf(
    "reminder.log" to R.string.chat_ui_log_reminder,
    "wechat-call.log" to R.string.chat_ui_log_wechat_call,
    "wechat-detect.log" to R.string.chat_ui_log_wechat_detect,
    "wechat-window.log" to R.string.chat_ui_log_wechat_window,
    "selfcheck.log" to R.string.chat_ui_log_selfcheck,
    "service.log" to R.string.chat_ui_log_service,
)

@Composable
fun DiagnosticsScreen(onBack: () -> Unit) {
    val context = LocalContext.current
    val clipboard = LocalClipboardManager.current
    var picked by remember { mutableStateOf(LOG_FILES.first().first) }
    var reload by remember { mutableStateOf(0) }
    val text = remember(picked, reload) { readTail(context, picked, 200) }

    PageScaffold(stringResource(R.string.chat_ui_diagnostics_title), onBack) {
        GroupCard {
            Column(
                Modifier.fillMaxWidth().padding(14.dp),
                verticalArrangement = Arrangement.spacedBy(2.dp),
            ) {
                Text(stringResource(R.string.chat_ui_diagnostics_note), style = MaterialTheme.typography.bodyMedium)
                Text(
                    stringResource(R.string.chat_ui_diagnostics_tail_note),
                    style = MaterialTheme.typography.bodySmall,
                    color = MikaTheme.colors.ink3,
                )
                Text(
                    stringResource(R.string.chat_ui_diagnostics_export),
                    style = MaterialTheme.typography.labelLarge,
                    color = MikaTheme.colors.accent,
                    modifier = Modifier
                        .clickable {
                            val file = com.wangzan101.mika.task.DiagnosticsExport.build(context)
                            if (file == null) {
                                android.widget.Toast.makeText(context, tr(R.string.chat_ui_diagnostics_export_failed), android.widget.Toast.LENGTH_LONG).show()
                            } else {
                                com.wangzan101.mika.task.DiagnosticsExport.share(context, file)
                            }
                        }
                        .padding(vertical = 6.dp),
                )
            }
        }
        GroupCard {
            Column(Modifier.fillMaxWidth().padding(12.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                androidx.compose.foundation.layout.Row(
                    Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()),
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    for ((file, labelRes) in LOG_FILES) {
                        val active = picked == file
                        Text(
                            stringResource(labelRes),
                            style = MaterialTheme.typography.labelLarge,
                            color = if (active) MikaTheme.colors.onAccent else MikaTheme.colors.ink2,
                            modifier = Modifier
                                .background(
                                    if (active) MikaTheme.colors.accent else MikaTheme.colors.fill,
                                    RoundedCornerShape(999.dp),
                                )
                                .padding(horizontal = 12.dp, vertical = 6.dp)
                                .then(
                                    Modifier.clickable {
                                        picked = file
                                    },
                                ),
                        )
                    }
                }
                androidx.compose.foundation.layout.Row(
                    Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(12.dp),
                ) {
                    Text(
                        stringResource(R.string.chat_ui_refresh),
                        style = MaterialTheme.typography.labelLarge,
                        color = MikaTheme.colors.accent,
                        modifier = Modifier.clickable { reload++ },
                    )
                    Text(
                        stringResource(R.string.chat_ui_copy),
                        style = MaterialTheme.typography.labelLarge,
                        color = MikaTheme.colors.accent,
                        modifier = Modifier.clickable {
                            if (text.isNotBlank()) clipboard.setText(AnnotatedString(text))
                        },
                    )
                }
            }
        }
        GroupCard {
            Column(
                Modifier
                    .fillMaxWidth()
                    .padding(12.dp)
                    .verticalScroll(rememberScrollState()),
            ) {
                Text(
                    if (text.isBlank()) stringResource(R.string.chat_ui_diagnostics_empty) else text,
                    style = MaterialTheme.typography.bodySmall.copy(
                        fontFamily = FontFamily.Monospace,
                        fontSize = 11.sp,
                        lineHeight = 15.sp,
                    ),
                    color = MikaTheme.colors.ink2,
                )
            }
        }
    }
}

/** 读某个探针文件最后 n 行。文件不存在时返回空串，界面上会说明还没内容。 */
private fun readTail(context: android.content.Context, name: String, n: Int): String {
    val dir = context.getExternalFilesDir(null) ?: context.filesDir
    val file = File(dir, name)
    if (!file.exists()) return ""
    return runCatching {
        file.useLines { lines -> lines.toList().takeLast(n).joinToString("\n") }
    }.getOrDefault("")
}
