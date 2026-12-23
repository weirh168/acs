package com.wangzan101.mika.ui

import android.content.Intent
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import com.wangzan101.mika.R
import com.wangzan101.mika.cap.phone.a11y.ScreenAccessibility
import com.wangzan101.mika.cap.phone.a11y.launchableApps
import com.wangzan101.mika.core.macro.Macro
import com.wangzan101.mika.i18n.tr
import com.wangzan101.mika.i18n.trPlural
import com.wangzan101.mika.macro.MacroRecorder
import com.wangzan101.mika.macro.MacroReplayer
import com.wangzan101.mika.macro.MacroStore
import com.wangzan101.mika.ui.components.GroupCard
import com.wangzan101.mika.ui.components.GroupLabel
import com.wangzan101.mika.ui.components.ListRow
import com.wangzan101.mika.ui.components.MikaDialog
import com.wangzan101.mika.ui.components.PageScaffold
import com.wangzan101.mika.ui.components.RowChevron
import com.wangzan101.mika.ui.theme.MikaIcons
import com.wangzan101.mika.ui.components.MikaSwitch
import com.wangzan101.mika.ui.theme.MikaTheme
import com.wangzan101.mika.ui.theme.MikaType
import kotlinx.coroutines.launch

/**
 * 设置 › 手动录制:选一个 App,人自己操作一遍,记成可原样重放的宏。
 *
 * 为什么不走模型:被限流的 App 对无障碍只暴露空节点,模型看不懂;人手的坐标和节奏才是
 * 唯一能复制的信息。录制期间只旁听,不弹任何覆盖层,不干预用户操作。
 */
@Composable
fun MacroScreen(onBack: () -> Unit) {
    val context = LocalContext.current
    val store = remember { MacroStore.of(context) }
    val scope = androidx.compose.runtime.rememberCoroutineScope()
    var macros by remember { mutableStateOf(store.all()) }
    var recording by remember { mutableStateOf(MacroRecorder.isRecording()) }
    var recordingPkg by remember { mutableStateOf(MacroRecorder.state.value?.packageName) }
    var picking by remember { mutableStateOf(false) }
    var naming by remember { mutableStateOf<String?>(null) }
    var nameText by remember { mutableStateOf("") }
    var expanded by remember { mutableStateOf<String?>(null) }
    var message by remember { mutableStateOf<String?>(null) }

    fun reload() { macros = store.all() }

    PageScaffold(tr(R.string.macro_title), onBack) {
        GroupCard {
            Column(Modifier.fillMaxWidth().padding(14.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                Text(tr(R.string.macro_intro), style = MikaType.Body)
                Text(tr(R.string.macro_intro_sub), style = MikaType.Caption, color = MikaTheme.colors.ink3)
            }
        }
        if (!recording) {
            GroupCard {
                ListRow(
                    MikaIcons.Spark, tr(R.string.macro_start), tr(R.string.macro_start_sub), first = true,
                    onClick = { picking = true },
                ) { RowChevron() }
            }
        } else {
            GroupCard {
                ListRow(
                    MikaIcons.Clock, tr(R.string.macro_recording), recordingPkg ?: "",
                    first = true,
                    onClick = {
                        naming = recordingPkg ?: ""
                        nameText = ""
                    },
                ) {
                    Text(tr(R.string.macro_stop), style = MikaType.Value, color = MikaTheme.colors.bad)
                }
            }
        }
        message?.let {
            Text(it, Modifier.padding(horizontal = 16.dp, vertical = 6.dp), style = MikaType.Caption, color = MikaTheme.colors.warn)
        }
        if (macros.isNotEmpty()) {
            GroupLabel(tr(R.string.macro_saved))
            GroupCard {
                macros.forEachIndexed { i, m ->
                    val open = expanded == m.id
                    Column {
                        ListRow(
                            MikaIcons.Route, m.name,
                            stringResource(R.string.rest_ui_macro_stats, m.actions.size, m.runs) +
                                (m.misses.takeIf { it > 0 }?.let { " · " + stringResource(R.string.rest_ui_macro_misses, it) } ?: ""),
                            first = i == 0,
                            onClick = { expanded = if (open) null else m.id },
                        ) { Text(if (open) "▾" else "▸", color = MikaTheme.colors.ink3) }
                        if (open) {
                            Column(Modifier.fillMaxWidth().padding(start = 16.dp, end = 16.dp, bottom = 10.dp)) {
                                m.actions.forEachIndexed { si, a ->
                                    // 每一步都能单独删掉:录错一步不必重录整条
                                    androidx.compose.foundation.layout.Row(
                                        Modifier.fillMaxWidth(),
                                        verticalAlignment = androidx.compose.ui.Alignment.CenterVertically,
                                    ) {
                                        val stepText = if (a.delayMs > 0) {
                                            stringResource(R.string.rest_ui_macro_step, m.describe(a), a.delayMs)
                                        } else m.describe(a)
                                        Text(
                                            "${si + 1}. $stepText",
                                            style = MikaType.Caption, color = MikaTheme.colors.ink3,
                                            modifier = Modifier.weight(1f),
                                        )
                                        Text(
                                            stringResource(R.string.rest_ui_macro_step_delete),
                                            Modifier
                                                .clickable {
                                                    val kept = m.actions.filterIndexed { idx, _ -> idx != si }
                                                    if (kept.isEmpty()) {
                                                        message = tr(R.string.rest_ui_macro_last_step)
                                                    } else {
                                                        store.put(m.copy(actions = kept))
                                                        reload()
                                                        message = tr(R.string.rest_ui_macro_step_deleted, si + 1)
                                                    }
                                                }
                                                .padding(horizontal = 10.dp, vertical = 4.dp),
                                            style = MikaType.Caption,
                                            color = MikaTheme.colors.bad,
                                        )
                                    }
                                }
                                androidx.compose.foundation.layout.Row {
                                    TextButton({
                                        scope.launch {
                                            val a11y = ScreenAccessibility.instance.value
                                            if (a11y == null) {
                                                message = tr(R.string.rest_ui_macro_no_a11y)
                                                return@launch
                                            }
                                            message = null
                                            val dm = context.resources.displayMetrics
                                            val r = MacroReplayer.run(a11y, m, dm.widthPixels, dm.heightPixels)
                                            // 被守卫拦下(前台不对/息屏)不算这条宏的错,只有真跑过步骤才算没成
                                            val attempted = r.done > 0
                                            store.put(
                                                m.copy(
                                                    lastUsedMs = System.currentTimeMillis(),
                                                    runs = m.runs + if (r.ok) 1 else 0,
                                                    misses = m.misses + if (!r.ok && attempted) 1 else 0,
                                                ),
                                            )
                                            reload()
                                            message = if (r.ok) tr(R.string.rest_ui_macro_replay_done, r.done, r.total) else r.failure
                                        }
                                    }) { Text(tr(R.string.macro_replay)) }
                                    TextButton({
                                        store.put(m.copy(runs = 0, misses = 0))
                                        reload()
                                        message = tr(R.string.rest_ui_macro_counts_cleared)
                                    }) { Text(stringResource(R.string.rest_ui_macro_clear_counts)) }
                                    TextButton({ store.remove(m.id); reload() }) { Text(tr(R.string.routes_delete)) }
                                }
                            }
                        }
                    }
                }
            }
        }
    }

    if (picking) {
        val apps = remember {
            runCatching {
                com.wangzan101.mika.cap.phone.a11y.launchableApps(context.packageManager, context.packageName)
            }.getOrDefault(emptyList())
        }
        MikaDialog(
            onDismissRequest = { picking = false },
            title = { Text(tr(R.string.macro_pick_app)) },
            text = {
                Column(Modifier.heightIn(max = 420.dp).verticalScroll(rememberScrollState())) {
                    apps.forEachIndexed { i, (pkg, label) ->
                        ListRow(
                            null, label, pkg, first = i == 0,
                            onClick = {
                                val dm0 = context.resources.displayMetrics
                                MacroRecorder.start(pkg, dm0.widthPixels, dm0.heightPixels)
                                recording = true
                                recordingPkg = pkg
                                picking = false
                                runCatching {
                                    context.packageManager.getLaunchIntentForPackage(pkg)?.let {
                                        it.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                                        context.startActivity(it)
                                    }
                                }
                            },
                        ) { RowChevron() }
                    }
                }
            },
        )
    }

    if (naming != null) {
        MikaDialog(
            onDismissRequest = { naming = null },
            title = { Text(tr(R.string.macro_name_title)) },
            text = {
                androidx.compose.foundation.text.BasicTextField(
                    value = nameText,
                    onValueChange = { nameText = it.take(20) },
                    modifier = Modifier.fillMaxWidth().padding(8.dp),
                    textStyle = MikaType.Body.copy(color = MikaTheme.colors.ink),
                    decorationBox = { inner ->
                        Text(
                            if (nameText.isEmpty()) tr(R.string.macro_name_hint) else nameText,
                            style = MikaType.Body,
                            color = if (nameText.isEmpty()) MikaTheme.colors.ink3 else MikaTheme.colors.ink,
                        )
                        inner()
                    },
                )
            },
            confirmButton = {
                TextButton({
                    val dm = context.resources.displayMetrics
                    val saved = MacroRecorder.stop(nameText.trim(), dm.widthPixels, dm.heightPixels)
                    naming = null
                    recording = false
                    if (saved == null) {
                        message = tr(R.string.macro_empty)
                    } else {
                        store.put(saved)
                        reload()
                        message = trPlural(R.plurals.macro_saved_ok, saved.actions.size, saved.actions.size)
                    }
                }) { Text(tr(R.string.save)) }
            },
            dismissButton = { TextButton({ naming = null }) { Text(tr(R.string.cancel)) } },
        )
    }
}
