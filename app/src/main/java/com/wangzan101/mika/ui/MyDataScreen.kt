package com.wangzan101.mika.ui

import com.wangzan101.mika.ui.components.PageScaffold
import com.wangzan101.mika.ui.components.RowValue
import com.wangzan101.mika.ui.components.RowChevron
import com.wangzan101.mika.ui.components.ListRow
import com.wangzan101.mika.ui.components.GroupCard

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import kotlinx.coroutines.launch
import androidx.compose.ui.platform.LocalContext
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.runtime.remember
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.getValue
import androidx.compose.material3.TextButton
import androidx.compose.material3.AlertDialog
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.wangzan101.mika.R
import com.wangzan101.mika.i18n.tr
import com.wangzan101.mika.ui.theme.MikaTheme

/**
 * 「它记得我什么」子页:先答四个问题——有多少、是什么、怎么导走、怎么删。
 * 数据由调用方传入,本页只负责摆位置和文案。
 */
@Composable
fun MyDataScreen(
    counts: MyDataCounts,
    onBack: () -> Unit,
    onManageMemories: () -> Unit = {},
    onManageLearned: () -> Unit = {},
    onManageLogins: () -> Unit = {},
    onManageConversations: () -> Unit = {},
    onExport: (() -> Unit)? = null,
    onClearAll: () -> Unit = {},
) {
    var confirmClear by remember { mutableStateOf(false) }
    PageScaffold(stringResource(R.string.misc_ui_my_data_title), onBack) {
        Text(
            MyDataSummary.headline(counts),
            style = MaterialTheme.typography.titleMedium,
            modifier = Modifier.padding(horizontal = 4.dp),
        )
        Text(
            stringResource(R.string.misc_ui_my_data_local_only),
            fontSize = 13.sp,
            color = MikaTheme.colors.ink3,
            modifier = Modifier.padding(start = 4.dp, bottom = 8.dp),
        )
        GroupCard {
            DataRow(stringResource(R.string.misc_ui_my_data_memories), stringResource(R.string.misc_ui_my_data_memories_note),
                MyDataSummary.count(counts.memories, stringResource(R.string.misc_ui_my_data_unit_items)),
                first = true, onClick = onManageMemories)
            DataRow(stringResource(R.string.misc_ui_my_data_learned), MyDataSummary.learnedNote(counts),
                MyDataSummary.count(counts.learned, stringResource(R.string.misc_ui_my_data_unit_items)),
                onClick = onManageLearned)
            DataRow(stringResource(R.string.misc_ui_my_data_logins), stringResource(R.string.misc_ui_my_data_logins_note),
                MyDataSummary.count(counts.logins, stringResource(R.string.misc_ui_my_data_unit_accounts)),
                onClick = onManageLogins)
            DataRow(stringResource(R.string.misc_ui_my_data_conversations), stringResource(R.string.misc_ui_my_data_conversations_note),
                MyDataSummary.count(counts.conversations, stringResource(R.string.misc_ui_my_data_unit_chats)),
                onClick = onManageConversations)
        }
        Column(Modifier.fillMaxWidth().padding(top = 12.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
            val scope = rememberCoroutineScope()
            val ctx = LocalContext.current
            var exportedPath by remember { mutableStateOf<String?>(null) }
            ListRow(null, stringResource(R.string.misc_ui_my_data_export), exportedPath ?: stringResource(R.string.misc_ui_my_data_export_note), first = true, onClick = {
                if (onExport != null) onExport() else scope.launch {
                    exportedPath = tr(R.string.misc_ui_my_data_exporting)
                    val file = com.wangzan101.mika.mydata.MyDataExporter.export(ctx)
                    exportedPath = file?.let { tr(R.string.misc_ui_my_data_exported, it.absolutePath) } ?: tr(R.string.misc_ui_my_data_export_failed)
                }
            }) { RowChevron() }
        }
        Column(Modifier.fillMaxWidth().padding(top = 12.dp)) {
            ListRow(
                null, stringResource(R.string.misc_ui_my_data_clear_all), stringResource(R.string.misc_ui_my_data_clear_note),
                first = true, titleColor = MikaTheme.colors.bad, onClick = { confirmClear = true },
            ) { RowChevron() }
        }
        if (confirmClear) {
            ClearMyDataDialog(
                onConfirm = { confirmClear = false; onClearAll() },
                onDismiss = { confirmClear = false },
            )
        }
        Text(
            stringResource(R.string.misc_ui_my_data_clear_footer),
            fontSize = 13.sp,
            color = MikaTheme.colors.ink3,
            modifier = Modifier.padding(horizontal = 4.dp, vertical = 8.dp),
        )
    }
}

@Composable
private fun DataRow(title: String, note: String, value: String, first: Boolean = false, onClick: () -> Unit) {
    ListRow(null, title, note, first = first, onClick = onClick) {
        RowValue(value)
        RowChevron()
    }
}

/** 清空不可逆:先问一句,再动手。 */
@Composable
private fun ClearMyDataDialog(onConfirm: () -> Unit, onDismiss: () -> Unit) {
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(stringResource(R.string.misc_ui_my_data_clear_confirm_title)) },
        text = { Text(stringResource(R.string.misc_ui_my_data_clear_footer)) },
        confirmButton = {
            TextButton(onClick = onConfirm, modifier = Modifier.testTag("my-data-clear-confirm")) {
                Text(stringResource(R.string.clear), color = MikaTheme.colors.bad)
            }
        },
        dismissButton = { TextButton(onClick = onDismiss) { Text(stringResource(R.string.cancel)) } },
    )
}



