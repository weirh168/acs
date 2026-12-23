package com.wangzan101.mika.ui
import android.media.RingtoneManager
import android.net.Uri
import androidx.compose.foundation.layout.heightIn
import com.wangzan101.mika.ui.components.RowChevron
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.foundation.layout.size
import com.wangzan101.mika.ui.theme.MikaSize
import com.wangzan101.mika.task.RingtonePreview
import com.wangzan101.mika.R
import com.wangzan101.mika.i18n.tr
import com.wangzan101.mika.i18n.trPlural
import android.content.Context
import androidx.activity.compose.BackHandler
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import com.wangzan101.mika.chat.ConversationStore
import com.wangzan101.mika.ui.components.MikaDialog
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.LifecycleResumeEffect
import com.wangzan101.mika.core.trigger.CONDITION_COOLDOWN
import com.wangzan101.mika.core.trigger.CONDITION_NOT_MET
import com.wangzan101.mika.core.trigger.CONDITION_PLAN_EDITED
import com.wangzan101.mika.core.trigger.ConditionNotify
import com.wangzan101.mika.core.trigger.TriggerDefinition
import com.wangzan101.mika.core.trigger.TriggerSource
import com.wangzan101.mika.core.trigger.TriggerSnapshot
import com.wangzan101.mika.core.trigger.TriggerWindow
import com.wangzan101.mika.core.trigger.TriggerWindowState
import com.wangzan101.mika.core.trigger.toCopyPlanDraft
import com.wangzan101.mika.task.ExactAlarmGuide
import com.wangzan101.mika.task.TriggerRuntime
import com.wangzan101.mika.ui.components.ActionSheet
import com.wangzan101.mika.ui.components.BarIconButton
import com.wangzan101.mika.ui.components.ButtonKind
import com.wangzan101.mika.ui.components.ButtonSize
import com.wangzan101.mika.ui.components.EmptyNote
import com.wangzan101.mika.ui.components.FooterNote
import com.wangzan101.mika.task.ReminderRun
import com.wangzan101.mika.task.ReminderVoice
import com.wangzan101.mika.ui.components.GroupCard
import com.wangzan101.mika.ui.components.GroupLabel
import com.wangzan101.mika.ui.components.ListRow
import com.wangzan101.mika.ui.components.MikaButton
import com.wangzan101.mika.ui.components.MikaSwitch
import com.wangzan101.mika.ui.components.SegmentedControl
import com.wangzan101.mika.ui.components.SheetAction
import com.wangzan101.mika.ui.components.StateCard
import com.wangzan101.mika.ui.components.SubPage
import com.wangzan101.mika.ui.components.TileTone
import com.wangzan101.mika.ui.theme.MikaIcons
import com.wangzan101.mika.ui.theme.MikaTheme
import com.wangzan101.mika.ui.theme.MikaType
import java.time.Instant
import com.wangzan101.mika.i18n.uiLocale
import java.time.ZoneId
import java.time.format.DateTimeFormatter

/**
 * 已保存的定时任务:分「进行中」「已停用」两段,每条三行(做什么、什么时候与下次、上次结果),右边开关。
 * 点一行升起操作面板，可查看执行记录。右上角可手动新建；保存后让调度器重新布置系统闹钟。
 */
@Composable
fun PlansScreen(context: Context, onBack: () -> Unit, onOpenConversation: (String) -> Unit) {
    BackHandler(onBack = onBack)
    var snapshot by remember { mutableStateOf(TriggerRuntime.snapshot(context)) }
    var creating by remember { mutableStateOf<String?>(null) }
    var editing by remember { mutableStateOf<TriggerDefinition?>(null) }
    var copying by remember { mutableStateOf<TriggerDefinition?>(null) }
    var deleting by remember { mutableStateOf<TriggerDefinition?>(null) }
    var acting by remember { mutableStateOf<TriggerDefinition?>(null) }
    var viewingHistory by remember { mutableStateOf<String?>(null) }
    var error by remember { mutableStateOf<String?>(null) }
    var segment by rememberSaveable { mutableIntStateOf(0) }
    // 从系统设置回来时重读:刚开了权限,提示就该消失
    var exact by remember { mutableStateOf(TriggerRuntime.canScheduleExactly(context)) }
    LifecycleResumeEffect(Unit) {
        exact = TriggerRuntime.canScheduleExactly(context)
        onPauseOrDispose {}
    }
    fun refresh() { snapshot = TriggerRuntime.snapshot(context) }
    fun act(block: () -> Unit = {}): Boolean =
        runCatching { block(); refresh(); error = null }
            .onFailure { error = it.message ?: tr(R.string.op_failed) }
            .isSuccess

    val (running, stopped) = snapshot.triggers.sortedBy { it.nextAtMs }.partition { it.enabled }
    val shown = if (segment == 0) running else stopped

    SubPage(
        tr(R.string.drawer_plans), onBack,
        right = {
            BarIconButton(MikaIcons.Plus, tr(R.string.plans_add), {
                creating = ConversationStore.shared(context).newConversation()
            })
        },
    ) {
        if (!exact) {
            StateCard(
                MikaIcons.Alarm, ExactAlarmGuide.TITLE, tr(R.string.plans_alarm_body),
                tone = TileTone.Warn,
            ) { MikaButton(tr(R.string.turn_on_go), { act { context.startActivity(TriggerRuntime.exactAlarmSettings(context)) } }, kind = ButtonKind.Primary, size = ButtonSize.Small) }
        }
        // 仅提醒的语音播报开关:默认开,和 AI 通话用同一个音色
        var ringtone by remember { mutableStateOf(ReminderVoice.ringtoneUri(context)) }
        var pickingRingtone by remember { mutableStateOf(false) }
        // 提醒参数:响多久、隔多久、响几轮
        var tuning by remember { mutableStateOf<String?>(null) }
        var chimeSeconds by remember { mutableIntStateOf(ReminderVoice.chimeSeconds(context)) }
        var gapSeconds by remember { mutableIntStateOf(ReminderVoice.gapSeconds(context)) }
        var rounds by remember { mutableIntStateOf(ReminderVoice.rounds(context)) }
        var followUpMinutes by remember { mutableIntStateOf(ReminderVoice.followUpMinutes(context)) }
        var showingHistory by remember { mutableStateOf(false) }
        val ringtoneLabel = remember(ringtone) {
            when (ringtone) {
                null -> tr(R.string.plans_ringtone_follow)
                ReminderVoice.SILENT -> tr(R.string.plans_ringtone_silent)
                else -> runCatching {
                    RingtoneManager.getRingtone(context, Uri.parse(ringtone))?.getTitle(context)
                }.getOrNull() ?: tr(R.string.plans_ringtone_follow)
            }
        }
        // 上次提醒的摘要:没有记录就说没有,不要留空白让人以为坏了
        val lastReminderText = remember {
            val last = ReminderRun.last(context)
            when {
                last == null -> tr(R.string.plans_last_none)
                last.acked -> trPlural(R.plurals.plans_last_acked, last.rounds, formatTime(last.at), last.rounds)
                else -> trPlural(R.plurals.plans_last_unacked, last.rounds, formatTime(last.at), last.rounds)
            }
        }
        var voiceEnabled by remember { mutableStateOf(ReminderVoice.enabled(context)) }
        GroupCard {
            ListRow(
                null, tr(R.string.plans_voice_title), tr(R.string.plans_voice_sub),
                first = true,
                onClick = { voiceEnabled = !voiceEnabled; ReminderVoice.setEnabled(context, voiceEnabled) },
            ) {
                MikaSwitch(
                    voiceEnabled,
                    { on -> voiceEnabled = on; ReminderVoice.setEnabled(context, on) },
                    Modifier.testTag("plans-voice-switch"),
                )
            }
            ListRow(
                null, tr(R.string.plans_ringtone_title), ringtoneLabel,
                onClick = { pickingRingtone = true },
            ) { RowChevron() }
            // 提醒参数:响多久、隔多久、响几轮,都能按自己的作息调
            ListRow(
                null, tr(R.string.plans_tuning_chime),
                tr(R.string.plans_seconds, chimeSeconds),
                onClick = { tuning = "chime" },
            ) { RowChevron() }
            ListRow(
                null, tr(R.string.plans_tuning_gap),
                tr(R.string.plans_seconds, gapSeconds),
                onClick = { tuning = "gap" },
            ) { RowChevron() }
            ListRow(
                null, tr(R.string.plans_tuning_rounds),
                trPlural(R.plurals.plans_rounds, rounds, rounds),
                onClick = { tuning = "rounds" },
            ) { RowChevron() }
            // 解锁即确认:闹钟式提醒里,拿起手机解锁就不用再去点通知
            var ackOnUnlock by remember { mutableStateOf(ReminderVoice.ackOnUnlock(context)) }
            ListRow(
                null, tr(R.string.plans_ack_unlock_title), tr(R.string.plans_ack_unlock_sub),
                onClick = {
                    ackOnUnlock = !ackOnUnlock
                    ReminderVoice.setAckOnUnlock(context, ackOnUnlock)
                },
            ) {
                MikaSwitch(
                    ackOnUnlock,
                    { on -> ackOnUnlock = on; ReminderVoice.setAckOnUnlock(context, on) },
                    Modifier.testTag("plans-ack-unlock"),
                )
            }
            // 没确认就再提醒一次:0 表示不补;点进去选几分钟
            ListRow(
                null, tr(R.string.plans_followup_title),
                if (followUpMinutes <= 0) tr(R.string.plans_followup_off) else tr(R.string.plans_minutes, followUpMinutes),
                onClick = { tuning = "followup" },
            ) { RowChevron() }
            // 上次提醒:响没响、几轮、有没有被确认;点进去看最近 20 次
            ListRow(
                null, tr(R.string.plans_last_title), lastReminderText,
                onClick = { showingHistory = true },
            ) { RowChevron() }
        }
        // 关掉选择器后别让试听继续响
        DisposableEffect(pickingRingtone) {
            onDispose { RingtonePreview.stop() }
        }
        // 参数选择:三行共用一个对话框,按 tuning 区分
        // 提醒历史:最近 20 次的「几轮 / 有没有确认」,出问题先看这里
        if (showingHistory) {
            val items = ReminderRun.history(context, limit = 20)
            MikaDialog(
                onDismissRequest = { showingHistory = false },
                title = { Text(tr(R.string.plans_history_title)) },
                text = {
                    Column(Modifier.heightIn(max = 420.dp).verticalScroll(rememberScrollState())) {
                        if (items.isEmpty()) {
                            Text(tr(R.string.plans_last_none))
                        }
                        items.forEachIndexed { i, item ->
                            ListRow(
                                null,
                                formatTime(item.at) + "  " +
                                    if (item.acked) {
                    trPlural(R.plurals.plans_history_acked, item.rounds, item.rounds)
                                    } else {
                    trPlural(R.plurals.plans_history_unacked, item.rounds, item.rounds)
                                    },
                                item.text,
                                first = i == 0,
                            ) {}
                        }
                    }
                },
            )
        }
        tuning?.let { which ->
            val options = when (which) {
                "chime" -> listOf(5, 10, 15, 30)
                "gap" -> listOf(20, 30, 60, 120)
                "followup" -> listOf(0, 5, 10, 15, 30)
                else -> listOf(1, 2, 3, 5)
            }
            val current = when (which) {
                "chime" -> chimeSeconds
                "gap" -> gapSeconds
                "followup" -> followUpMinutes
                else -> rounds
            }
            MikaDialog(
                onDismissRequest = { tuning = null },
                title = {
                    Text(
                        when (which) {
                            "chime" -> tr(R.string.plans_tuning_chime)
                            "gap" -> tr(R.string.plans_tuning_gap)
                            "followup" -> tr(R.string.plans_followup_title)
                            else -> tr(R.string.plans_tuning_rounds)
                        },
                    )
                },
                text = {
                    Column(Modifier.verticalScroll(rememberScrollState())) {
                        options.forEachIndexed { i, value ->
                            val label = when (which) {
                                "rounds" -> trPlural(R.plurals.plans_rounds, value, value)
                                "followup" -> if (value == 0) tr(R.string.plans_followup_off) else tr(R.string.plans_minutes, value)
                                else -> tr(R.string.plans_seconds, value)
                            }
                            ListRow(
                                null,
                                if (value == current) "✓ " + label else label,
                                first = i == 0,
                                onClick = {
                                    when (which) {
                                        "chime" -> { chimeSeconds = value; ReminderVoice.setChimeSeconds(context, value) }
                                        "gap" -> { gapSeconds = value; ReminderVoice.setGapSeconds(context, value) }
                                        "followup" -> { followUpMinutes = value; ReminderVoice.setFollowUpMinutes(context, value) }
                                        else -> { rounds = value; ReminderVoice.setRounds(context, value) }
                                    }
                                    tuning = null
                                },
                            ) {}
                        }
                    }
                },
            )
        }
        if (pickingRingtone) {
            val options = remember {
                val list = mutableListOf<Pair<String, String?>>(
                    tr(R.string.plans_ringtone_follow) to null,
                    tr(R.string.plans_ringtone_silent) to ReminderVoice.SILENT,
                )
                val seen = mutableSetOf<String>()
                for (type in intArrayOf(RingtoneManager.TYPE_ALARM, RingtoneManager.TYPE_RINGTONE)) {
                    val manager = RingtoneManager(context).apply { setType(type) }
                    val cursor = manager.cursor
                    while (cursor.moveToNext()) {
                        val uri = manager.getRingtoneUri(cursor.position)?.toString() ?: continue
                        if (!seen.add(uri)) continue
                        val title = cursor.getString(RingtoneManager.TITLE_COLUMN_INDEX) ?: continue
                        list += title to uri
                    }
                    cursor.close()
                }
                list.take(24)
            }
            MikaDialog(
                onDismissRequest = { pickingRingtone = false },
                title = { Text(tr(R.string.plans_ringtone_pick)) },
                text = {
                    Column(Modifier.heightIn(max = 420.dp).verticalScroll(rememberScrollState())) {
                        options.forEachIndexed { i, option ->
                            val uri = option.second
                            ListRow(null, option.first, first = i == 0, onClick = {
                                ReminderVoice.setRingtoneUri(context, uri)
                                ringtone = uri
                                pickingRingtone = false
                            }) {
                                // 试听:只在有具体铃声文件时给按钮(「跟随系统」和「不响铃」没有)
                                if (uri != null && uri != ReminderVoice.SILENT) {
                                    IconButton(onClick = { RingtonePreview.play(context, Uri.parse(uri)) }) {
                                        Icon(
                                            MikaIcons.Sound,
                                            contentDescription = tr(R.string.plans_ringtone_preview),
                                            tint = MikaTheme.colors.accent,
                                            modifier = Modifier.size(MikaSize.Icon),
                                        )
                                    }
                                }
                            }
                        }
                    }
                },
            )
        }
        SegmentedControl(
            listOf(tr(R.string.plans_running_n, running.size), tr(R.string.plans_stopped_n, stopped.size)), segment, { segment = it },
            tags = listOf("plans-segment-running", "plans-segment-stopped"),
        )
        error?.let { Text(it, Modifier.padding(top = 8.dp), style = MikaType.Caption, color = MikaTheme.colors.bad) }
        if (shown.isEmpty()) {
            GroupLabel("")
            EmptyNote(
                if (snapshot.triggers.isEmpty()) tr(R.string.plans_empty)
                else if (segment == 0) tr(R.string.plans_none_running) else tr(R.string.plans_none_stopped),
            )
        } else {
            GroupLabel(trPlural(R.plurals.settings_count_tasks, shown.size))
            GroupCard {
                shown.forEachIndexed { i, plan ->
                    val last = snapshot.windows.filter { it.triggerId == plan.id }.maxByOrNull { it.dueAtMs }
                    PlanRow(plan, last, first = i == 0, onClick = { acting = plan }, onToggle = { on -> act { TriggerRuntime.setEnabled(context, plan.id, on) } })
                }
            }
        }
        FooterNote(tr(R.string.plans_footer))
    }

    acting?.let { plan ->
        ActionSheet(
            plan.reminderText ?: plan.goal,
            listOf(
                SheetAction(tr(R.string.plans_open_chat)) { onOpenConversation(plan.threadId) },
                SheetAction(tr(R.string.plans_run_history)) {
                    if (act()) viewingHistory = plan.id
                },
            // 跳过下一次:今天不想让它响,不用整个关掉
            SheetAction(tr(R.string.plans_skip_next)) {
                act {
                    val next = TriggerRuntime.skipNext(context, plan.id)
                    if (next != null) {
                        val msg = if (next < 0) {
                            tr(R.string.plans_skip_once_off)
                        } else {
                            tr(R.string.plans_skip_done, formatPlanTime(next))
                        }
                        android.widget.Toast.makeText(context, msg, android.widget.Toast.LENGTH_SHORT).show()
                    }
                }
            },
                SheetAction(tr(R.string.plans_run_now)) { act { TriggerRuntime.runNow(context, plan.id) } },
            // 试跑:真走一遍铃声 → 播报 → 通知,只念一轮,20 秒内确认明早会不会响
            SheetAction(tr(R.string.plans_preview_reminder)) {
                act { ReminderVoice.speak(context, plan.reminderText ?: plan.goal, preview = true) }
            },
                SheetAction(tr(R.string.plans_edit_time)) { editing = plan },
                SheetAction(tr(R.string.plans_copy)) { copying = plan },
                SheetAction(tr(R.string.confirm_delete), destructive = true) { deleting = plan },
            ),
            onDismiss = { acting = null },
        )
    }

    viewingHistory?.let { id ->
        PlanRunHistoryDialog(snapshot, id, onDismiss = { viewingHistory = null })
    }

    creating?.let { threadId ->
        PlanEditorDialog(
            original = null,
            newThreadId = threadId,
            onDismiss = { creating = null },
            onSave = { plan ->
                if (act { TriggerRuntime.schedule(context, plan) }) creating = null
            },
        )
    }

    copying?.let { plan ->
        val draft = remember(plan.id) { plan.toCopyPlanDraft(System.currentTimeMillis()) }
        PlanEditorDialog(
            original = null,
            newThreadId = plan.threadId,
            onDismiss = { copying = null },
            onSave = { copy ->
                if (act { TriggerRuntime.schedule(context, copy) }) {
                    segment = if (copy.enabled) 0 else 1
                    copying = null
                }
            },
            initialDraft = draft,
        )
    }

    editing?.let { plan ->
        PlanEditorDialog(
            original = plan,
            newThreadId = plan.threadId,
            onDismiss = { editing = null },
            onSave = { updated ->
                if (act { TriggerRuntime.schedule(context, updated, replaceExisting = true) }) editing = null
            },
        )
    }
    deleting?.let { plan ->
        MikaDialog(onDismissRequest = { deleting = null }, title = { Text(tr(R.string.plans_delete_title)) },
            text = { Text(plan.goal) },
            confirmButton = { TextButton(onClick = { act { TriggerRuntime.remove(context, plan.id) }; deleting = null }) {
                Text(tr(R.string.confirm_delete), color = MikaTheme.colors.bad)
            } }, dismissButton = { TextButton(onClick = { deleting = null }) { Text(tr(R.string.cancel)) } })
    }
}

@Composable
private fun PlanRunHistoryDialog(snapshot: TriggerSnapshot, planId: String, onDismiss: () -> Unit) {
    val windows = remember(snapshot, planId) { snapshot.recentWindows(planId, 10) }
    MikaDialog(
        onDismissRequest = onDismiss,
        title = { Text(tr(R.string.plans_run_history)) },
        text = {
            if (windows.isEmpty()) {
                Text(tr(R.string.plans_never_run))
            } else {
                Column(Modifier.verticalScroll(rememberScrollState())) {
                    windows.forEachIndexed { index, window ->
                        ListRow(
                            icon = null,
                            title = formatPlanTime(window.claimedAtMs),
                            subtitle = windowLabel(window),
                            first = index == 0,
                        )
                    }
                }
            }
        },
        confirmButton = { TextButton(onDismiss) { Text(tr(R.string.ok_got_it)) } },
    )
}

@Composable
private fun PlanRow(plan: TriggerDefinition, last: TriggerWindow?, first: Boolean, onClick: () -> Unit, onToggle: (Boolean) -> Unit) {
    val status = when {
        plan.enabled -> tr(R.string.drawer_running)
        last?.state == TriggerWindowState.Delivered -> tr(R.string.plans_done)
        last?.state == TriggerWindowState.Skipped -> tr(R.string.plans_checked)
        last?.state == TriggerWindowState.Failed -> tr(R.string.step_failed)
        last?.state == TriggerWindowState.Unknown -> tr(R.string.plans_result_pending)
        else -> tr(R.string.chat_paused)
    }
    val repeat = when {
        plan.calendarTime != null -> {
            val days = if (plan.calendarDays.isEmpty()) tr(R.string.plans_every_day) else plan.calendarDays.joinToString(tr(R.string.list_sep)) {
                if (it in 1..7) java.time.DayOfWeek.of(it).getDisplayName(java.time.format.TextStyle.SHORT, uiLocale()) else "?"
            }
            "$days ${plan.calendarClocks().joinToString(tr(R.string.list_sep))} (${plan.calendarZone})"
        }
        plan.intervalMs != null -> trPlural(R.plurals.plans_every_minutes, (plan.intervalMs!! / 60_000).toInt())
        else -> tr(R.string.plans_once)
    }
    val when_ = if (plan.enabled) tr(R.string.plans_next, repeat, formatPlanTime(plan.nextAtMs)) else "$repeat · $status"
    val subtitle = plan.conditionGoal?.let {
        tr(if (plan.notifyWhen == ConditionNotify.EachTimeMet) R.string.plans_condition_each else R.string.plans_condition, it, when_)
    } ?: when_
    // 有判据就在列表上标出来：一眼能看出这条"不是听模型自述，而是读系统状态判的"
    val criteriaMark = plan.criteria?.takeIf { it.isNotBlank() }?.let { " · " + tr(R.string.plans_criteria_mark) }.orEmpty()
    val sourceSubtitle = "${planSourceLabel(plan.source)} · $subtitle$criteriaMark"
    val c = MikaTheme.colors
    val delivered = last?.state == TriggerWindowState.Delivered
    // 一次性的任务做完后不能再打开;循环的和从没跑过的可以
    val canToggle = plan.enabled || plan.intervalMs != null || plan.calendarTime != null || last == null
    ListRow(
        null, plan.reminderText ?: plan.goal, sourceSubtitle, first = first,
        detail = last?.let { lastResult(plan, it) } ?: tr(R.string.plans_never_run),
        detailColor = if (delivered) c.ok else c.ink3,
        onClick = onClick,
    ) { MikaSwitch(plan.enabled, onToggle, enabled = canToggle) }
}

private val PLAN_TIME: DateTimeFormatter = DateTimeFormatter.ofPattern("yyyy-MM-dd HH:mm")
private fun formatPlanTime(ms: Long): String = PLAN_TIME.format(Instant.ofEpochMilli(ms).atZone(ZoneId.systemDefault()))

/** 计划是谁建的,列表里标出来源好追溯。 */
private fun planSourceLabel(source: TriggerSource): String = when (source) {
    TriggerSource.User -> tr(R.string.plans_source_user)
    TriggerSource.Model -> tr(R.string.plans_source_model)
    TriggerSource.External -> tr(R.string.plans_source_external)
}
/** 上次结果:时间、结果;那次检查记下了值时一起显示(检查失败、结果未知的那一次没有值,不拿更早的充数)。 */
private fun lastResult(plan: TriggerDefinition, w: TriggerWindow): String {
    val value = plan.lastValue?.takeIf { w.state in setOf(TriggerWindowState.Skipped, TriggerWindowState.ActionDispatched, TriggerWindowState.Delivered) }
    return if (value != null) tr(R.string.plans_last_value, formatPlanTime(w.dueAtMs), windowLabel(w), value)
    else tr(R.string.plans_last, formatPlanTime(w.dueAtMs), windowLabel(w))
}

private fun windowLabel(w: TriggerWindow): String = when (w.state) {
    TriggerWindowState.Delivered -> tr(R.string.plans_delivered)
    TriggerWindowState.Skipped -> when (w.reason) {
        CONDITION_NOT_MET -> tr(R.string.plans_not_met)
        CONDITION_COOLDOWN -> tr(R.string.plans_cooldown)
        CONDITION_PLAN_EDITED -> tr(R.string.trace_cancelled)
        else -> tr(R.string.plans_unchanged)
    }
    TriggerWindowState.Failed -> tr(R.string.step_failed)
    TriggerWindowState.Unknown -> tr(R.string.plans_result_pending)
    TriggerWindowState.Claimed, TriggerWindowState.Dispatched, TriggerWindowState.ActionDispatched -> tr(R.string.plans_running_now)
}

/** 「上次提醒」里用的短时间:今天只显示时分,更早显示月日时分。 */
private fun formatTime(at: Long): String {
    val then = java.util.Calendar.getInstance().apply { timeInMillis = at }
    val now = java.util.Calendar.getInstance()
    val sameDay = then.get(java.util.Calendar.YEAR) == now.get(java.util.Calendar.YEAR) &&
        then.get(java.util.Calendar.DAY_OF_YEAR) == now.get(java.util.Calendar.DAY_OF_YEAR)
    val pattern = if (sameDay) "HH:mm" else "M月d日 HH:mm"
    return java.text.SimpleDateFormat(pattern, java.util.Locale.getDefault()).format(java.util.Date(at))
}
