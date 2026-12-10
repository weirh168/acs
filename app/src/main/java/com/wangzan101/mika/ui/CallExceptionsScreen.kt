package com.wangzan101.mika.ui

import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.wangzan101.mika.R
import com.wangzan101.mika.calls.CallConfig
import com.wangzan101.mika.ui.theme.MikaTheme
import com.wangzan101.mika.ui.theme.MikaIcons
import com.wangzan101.mika.ui.components.*

/**
 * 例外名单:哪些号码「我自己接」、哪些「必须 AI 接」。
 * 原来这两组挂在接听页上各占一行、多半是 0 个,现在收进这一页,接听页只留一个入口。
 */
@Composable
internal fun CallExceptionsScreen(
    config: CallConfig,
    onSave: (CallConfig) -> Unit,
    onBack: () -> Unit,
) {
    var mine by rememberSaveable { mutableStateOf(true) }
    var adding by rememberSaveable { mutableStateOf("") }
    val current = if (mine) config.bypassIncomingNumbers else config.allowedIncomingNumbers

    fun add(number: String) {
        val parsed = parseCallNumberList(number)
        if (parsed.isNullOrEmpty() || incompleteCallNumbers(number).isNotEmpty()) return
        onSave(
            if (mine) config.copy(bypassIncomingNumbers = config.bypassIncomingNumbers + parsed)
            else config.copy(allowedIncomingNumbers = config.allowedIncomingNumbers + parsed),
        )
        adding = ""
    }

    fun remove(number: String) {
        onSave(
            if (mine) config.copy(bypassIncomingNumbers = config.bypassIncomingNumbers - number)
            else config.copy(allowedIncomingNumbers = config.allowedIncomingNumbers - number),
        )
    }

    PageScaffold(stringResource(R.string.call_ui_exceptions_title), onBack, Modifier.testTag("call-exceptions")) {
        Column(Modifier.fillMaxSize().padding(horizontal = 16.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
            // 两段切换
            Row(Modifier.fillMaxWidth().padding(top = 8.dp), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                SegmentButton(stringResource(R.string.call_ui_tab_mine), mine, Modifier.weight(1f).testTag("exceptions-mine")) { mine = true }
                SegmentButton(stringResource(R.string.call_ui_tab_ai), !mine, Modifier.weight(1f).testTag("exceptions-ai")) { mine = false }
            }
            Text(
                if (mine) stringResource(R.string.call_ui_note_mine) else stringResource(R.string.call_ui_note_ai),
                style = MaterialTheme.typography.bodySmall, color = MikaTheme.colors.ink3,
            )
            // 加号码
            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp), verticalAlignment = Alignment.CenterVertically) {
                OutlinedTextField(
                    value = adding, onValueChange = { adding = it }, singleLine = true,
                    placeholder = { Text(stringResource(R.string.call_ui_add_number_hint)) },
                    modifier = Modifier.weight(1f).testTag("exceptions-input"),
                )
                CallPrimaryButton(stringResource(R.string.call_ui_add), adding.isNotBlank(), { add(adding) }, Modifier.testTag("exceptions-add"))
            }
            GroupLabel(if (mine) stringResource(R.string.call_ui_tab_mine) else stringResource(R.string.call_ui_tab_ai))
            if (current.isEmpty()) {
                GroupCard {
                    ListRow(MikaIcons.Phone, stringResource(R.string.call_ui_empty_title),
                        stringResource(R.string.call_ui_empty_note), first = true) {}
                }
            } else {
                LazyColumn(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    items(current.toList()) { number ->
                        GroupCard {
                            ListRow(
                                MikaIcons.Phone, number,
                                if (mine) stringResource(R.string.call_ui_row_note_mine) else stringResource(R.string.call_ui_row_note_ai),
                                first = true, onClick = { remove(number) },
                            ) { Text(stringResource(R.string.call_ui_remove), color = MikaTheme.colors.warn, style = MaterialTheme.typography.bodyMedium) }
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun SegmentButton(text: String, selected: Boolean, modifier: Modifier = Modifier, onClick: () -> Unit) {
    if (selected) {
        Button(onClick = onClick, modifier = modifier.heightIn(min = 44.dp)) {
            Text(text, maxLines = 1, overflow = TextOverflow.Ellipsis)
        }
    } else {
        OutlinedButton(onClick = onClick, modifier = modifier.heightIn(min = 44.dp)) {
            Text(text, maxLines = 1, overflow = TextOverflow.Ellipsis)
        }
    }
}