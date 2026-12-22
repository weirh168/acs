package com.wangzan101.mika.ui

import com.wangzan101.mika.compat.AndroidCompat

import androidx.compose.foundation.lazy.items

import androidx.compose.foundation.lazy.LazyColumn

import androidx.compose.ui.platform.LocalContext

import androidx.compose.ui.text.font.FontWeight

import androidx.compose.ui.unit.sp

import android.net.Uri

import android.content.Intent

import androidx.compose.foundation.layout.RowScope

import androidx.compose.foundation.clickable

import androidx.compose.ui.graphics.Color

import androidx.compose.foundation.shape.RoundedCornerShape

import androidx.compose.foundation.background

import androidx.compose.foundation.layout.*
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.*
import androidx.compose.runtime.*
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import androidx.compose.runtime.saveable.listSaver
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.style.TextDirection
import androidx.compose.ui.unit.dp
import com.wangzan101.mika.R
import com.wangzan101.mika.calls.CallActionResult
import com.wangzan101.mika.calls.CallConfig
import com.wangzan101.mika.calls.CallPolicy
import com.wangzan101.mika.calls.CallRuntimeState
import com.wangzan101.mika.calls.CallSim
import com.wangzan101.mika.calls.CallTaskBrief
import com.wangzan101.mika.i18n.tr
import com.wangzan101.mika.ui.components.*
import com.wangzan101.mika.ui.theme.MikaIcons
import com.wangzan101.mika.ui.theme.MikaTheme

/** A private draft in the workspace, never a saved call profile or background request. */
@Stable
internal class CallTaskDraft {
    var number by mutableStateOf("")
    var goal by mutableStateOf("")
    var questions by mutableStateOf("")
    var context by mutableStateOf("")
    var constraints by mutableStateOf("")
    var simOverride by mutableStateOf<String?>(null)

    val hasContent: Boolean
        get() = number.isNotBlank() || goal.isNotBlank() || questions.isNotBlank() ||
            context.isNotBlank() || constraints.isNotBlank()

    fun fill(number: String, brief: CallTaskBrief) {
        this.number = number
        goal = brief.goal
        questions = brief.questions.joinToString("\n")
        context = brief.context
        constraints = brief.constraints
        simOverride = null
    }

    companion object {
        val Saver = listSaver<CallTaskDraft, String>(
            save = { draft -> listOf(draft.number, draft.goal, draft.questions, draft.context,
                draft.constraints, draft.simOverride.orEmpty()) },
            restore = { fields ->
                fields.takeIf { it.size == 6 }?.let {
                    CallTaskDraft().apply {
                        number = it[0]
                        goal = it[1]
                        questions = it[2]
                        context = it[3]
                        constraints = it[4]
                        simOverride = it[5].takeIf(String::isNotEmpty)
                    }
                }
            },
        )
    }
}

internal data class CallTaskSubmission(
    val number: String, val simId: String?, val simLabel: String, val voiceName: String, val brief: CallTaskBrief,
) {
    override fun toString(): String = "CallTaskSubmission(redacted)"
}

@Composable
internal fun CallTaskScreen(
    draft: CallTaskDraft, config: CallConfig, state: CallRuntimeState, ready: Boolean,
    editable: Boolean, canDial: Boolean, feedback: CallActionResult?,
    onSetup: () -> Unit, onConfirm: (CallTaskSubmission) -> Unit,
    onConfirmLocked: (CallTaskSubmission) -> Unit,
    voiceProfile: com.wangzan101.mika.calls.CallVoiceProfile,
    onVoiceProfiles: () -> Unit,
    /** 手动拨号前打个标记,好让通话记录标成「你自己拨的」。 */
    onBeforeManualDial: (String) -> Unit = {},
) {
    var extrasOpen by rememberSaveable { mutableStateOf(false) }
    var showSims by rememberSaveable { mutableStateOf(false) }
    var review by remember { mutableStateOf<CallTaskSubmission?>(null) }
    // 谁说话:AI 代拨 / 我自己拨。记住上次选择,但每次进入都在分段控件上明确显示
    // 默认「我自己拨」:这个页签首先是个拨号盘,AI 代拨是附加能力
    var manual by rememberSaveable { mutableStateOf(true) }
    var transcribeAlso by rememberSaveable { mutableStateOf(false) }
    // 打开「通话后转成文字」后,通话一结束就自动把最近那条系统录音转成文字
    val autoCtx = LocalContext.current
    var autoText by remember { mutableStateOf<String?>(null) }
    var autoBusy by remember { mutableStateOf(false) }
    var lastPhase by remember { mutableStateOf(state.phase) }
    LaunchedEffect(state.phase, transcribeAlso) {
        val prev = lastPhase
        lastPhase = state.phase
        if (transcribeAlso && prev != com.wangzan101.mika.calls.CallPhase.IDLE && state.phase == com.wangzan101.mika.calls.CallPhase.IDLE) {
            autoBusy = true
            autoText = withContext(Dispatchers.IO) { transcribeLatestRecording(autoCtx) }
            autoBusy = false
        }
    }
    if (autoBusy) {
        AlertDialog(
            onDismissRequest = {},
            title = { Text(stringResource(R.string.call_ui_call_ended)) },
            text = { Text(stringResource(R.string.call_ui_transcribing_body)) },
            confirmButton = {},
        )
    }
    autoText?.let { text ->
        AlertDialog(
            onDismissRequest = { autoText = null },
            title = { Text(stringResource(R.string.call_ui_recording_dialog_title)) },
            text = { Text(text, maxLines = 20) },
            confirmButton = { TextButton(onClick = { autoText = null }) { Text(stringResource(R.string.call_ui_close)) } },
        )
    }
    var pickingContact by remember { mutableStateOf(false) }
    val number = CallPolicy.outgoingNumber(draft.number)
    val goalLength = draft.goal.trim().length
    val maxGoal = CallTaskBrief.MAX_GOAL_CHARS
    val questions = remember(draft.questions) { draft.questions.lineSequence().map(String::trim).filter(String::isNotEmpty).toList() }
    val badQuestions = questions.size > CallTaskBrief.MAX_QUESTIONS ||
        questions.any { it.length > CallTaskBrief.MAX_QUESTION_CHARS }
    val contextLength = draft.context.trim().length
    val constraintsLength = draft.constraints.trim().length
    val preferred = state.simOptions.firstOrNull { it.id == config.defaultOutgoingSimId }
    val sim = CallPolicy.chooseOutgoingSim(state.simOptions, draft.simOverride, config.defaultOutgoingSimId)
    val missingSim = stringResource(R.string.calls_task_pick_sim)
    val brief = remember(draft.goal, questions, draft.context, draft.constraints) {
        runCatching { CallTaskBrief(draft.goal, questions, draft.context, draft.constraints).validatedSnapshot() }.getOrNull()
    }

    CallDialModeSwitch(manual) { manual = it }
    if (pickingContact && !manual) {
        CallContactPickerDialog(onPick = { draft.number = it; pickingContact = false }, onDismiss = { pickingContact = false })
    }
    if (manual) {
        CallManualDialBody(
            number = draft.number, onNumber = { draft.number = it }, editable = editable,
            parsed = number,
            simLabel = sim?.label ?: preferred?.label ?: state.simOptions.firstOrNull()?.label,
            sims = state.simOptions, chosenSim = draft.simOverride,
            defaultSimId = config.defaultOutgoingSimId, onBeforeDial = onBeforeManualDial,
            onSim = { draft.simOverride = it },
            transcribe = transcribeAlso, onTranscribe = { transcribeAlso = it },
            pickingContact = pickingContact, onPickContact = { pickingContact = it },
        )
        return
    }

    feedback?.let { CallFeedback(it) }
    Column(Modifier.fillMaxWidth().testTag("call-task-fields"), verticalArrangement = Arrangement.spacedBy(6.dp)) {
        OutlinedTextField(
            draft.number, { draft.number = it }, enabled = editable,
            label = { Text(stringResource(R.string.calls_number)) },
            modifier = Modifier.fillMaxWidth().testTag("call-number"), singleLine = true,
            textStyle = TextStyle(textDirection = TextDirection.Ltr),
            keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Phone),
            isError = draft.number.isNotBlank() && number == null,
            trailingIcon = {
                TextButton(onClick = { pickingContact = true }, modifier = Modifier.testTag("call-pick-contact")) {
                    Text(stringResource(R.string.calls_pick_contact), fontSize = 13.sp)
                }
            },
            supportingText = if (draft.number.isNotBlank() && number == null) ({
                Text(stringResource(R.string.calls_task_number_hint))
            }) else null,
        )
        // 说话代替打字:点一下开始录,最长 10 秒自动结束,识别出来的文字接在已有内容后面
        val context = LocalContext.current
        val scope = rememberCoroutineScope()
        var listening by remember { mutableStateOf(false) }
        var transcribing by remember { mutableStateOf(false) }
        OutlinedTextField(
            draft.goal, { draft.goal = it }, enabled = editable,
            label = { Text(stringResource(R.string.calls_task_goal)) },
            placeholder = { Text(stringResource(R.string.calls_task_goal_example)) },
            modifier = Modifier.fillMaxWidth().testTag("call-task-goal"), minLines = 2, maxLines = 3,
            isError = goalLength > maxGoal,
            trailingIcon = {
                if (editable) {
                    IconButton(
                        enabled = !listening && !transcribing,
                        modifier = Modifier.testTag("call-task-dictate"),
                        onClick = {
                            listening = true
                            scope.launch {
                                val wav = withContext(Dispatchers.IO) {
                                    com.wangzan101.mika.voice.Dictation.record(context, maxMs = 10_000, stop = { false })
                                }
                                listening = false
                                if (wav == null) {
                                    android.widget.Toast
                                        .makeText(context, tr(R.string.call_ui_dictation_empty), android.widget.Toast.LENGTH_SHORT)
                                        .show()
                                    return@launch
                                }
                                transcribing = true
                                val text = transcribeWav(context, wav)
                                transcribing = false
                                val clean = text.trim()
                                when {
                                    clean.isEmpty() -> android.widget.Toast
                                        .makeText(context, tr(R.string.call_ui_dictation_empty), android.widget.Toast.LENGTH_SHORT).show()
                                    clean.startsWith(tr(R.string.call_ui_transcribe_failed_prefix)) -> android.widget.Toast
                                        .makeText(context, clean, android.widget.Toast.LENGTH_SHORT).show()
                                    else -> {
                                        val base = draft.goal.trimEnd()
                                        draft.goal = (if (base.isEmpty()) clean else base + "\n" + clean).take(maxGoal)
                                    }
                                }
                            }
                        },
                    ) {
                        Icon(
                            if (listening) MikaIcons.Stop else MikaIcons.Mic,
                            contentDescription = if (listening) stringResource(R.string.call_ui_recording_a11y)
                                else stringResource(R.string.call_ui_dictation_a11y),
                            tint = if (listening) MikaTheme.colors.warn else MikaTheme.colors.ink3,
                        )
                    }
                }
            },
            supportingText = {
                Text(
                    when {
                        listening -> stringResource(R.string.call_ui_dictation_listening)
                        transcribing -> stringResource(R.string.call_ui_dictation_transcribing)
                        goalLength > maxGoal -> stringResource(R.string.calls_task_limit, goalLength, maxGoal)
                        else -> stringResource(R.string.call_ui_goal_hint, goalLength, maxGoal)
                    },
                )
            },
        )
    }
    Spacer(Modifier.height(8.dp))
    GroupCard {
        ListRow(MikaIcons.Mic, stringResource(R.string.calls_voice_service), voiceProfile.name, first = true,
            onClick = onVoiceProfiles.takeIf { editable }) { RowChevron() }
        HorizontalDivider()
        val simSummary = when {
            sim != null && draft.simOverride == null && sim.id == config.defaultOutgoingSimId ->
                stringResource(R.string.calls_sim_preferred, sim.label)
            sim != null && preferred != null && sim.id != preferred.id ->
                stringResource(R.string.calls_task_sim_override_summary, sim.label, preferred.label)
            sim != null -> sim.label
            config.defaultOutgoingSimId != null && draft.simOverride == null -> stringResource(R.string.calls_sim_unavailable)
            else -> missingSim
        }
        ListRow(MikaIcons.Phone, stringResource(R.string.calls_sim), simSummary,
            onClick = if (editable) ({ showSims = true }) else null) { RowChevron() }
    }

    // 三个可选项合成一处:原来各占一行,页面上全是「可选」,真正必填的反而被淹没
    val extrasFilled = listOf(draft.questions, draft.context, draft.constraints).count { it.isNotBlank() }
    GroupCard {
        CallFoldRow(
            MikaIcons.Doc, stringResource(R.string.call_ui_extras_title), extrasOpen, "call-task-extras-fold",
            subtitle = if (extrasFilled == 0) stringResource(R.string.call_ui_extras_sub_empty)
            else stringResource(R.string.call_ui_extras_sub_filled, extrasFilled),
        ) { extrasOpen = !extrasOpen }
        if (extrasOpen) {
            Column(Modifier.fillMaxWidth().padding(horizontal = 16.dp).padding(bottom = 8.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                OutlinedTextField(
                    draft.questions, { draft.questions = it }, enabled = editable,
                    label = { Text(stringResource(R.string.calls_task_questions)) },
                    placeholder = { Text(stringResource(R.string.calls_task_questions_hint)) },
                    modifier = Modifier.fillMaxWidth().testTag("call-task-questions"),
                    minLines = 2, maxLines = 4,
                    isError = badQuestions,
                    supportingText = if (badQuestions) ({
                        Text(stringResource(R.string.calls_task_questions_limit, CallTaskBrief.MAX_QUESTIONS, CallTaskBrief.MAX_QUESTION_CHARS))
                    }) else null,
                )
                CallTaskLongField(
                    draft.context, { draft.context = it }, stringResource(R.string.calls_task_context),
                    editable, contextLength, CallTaskBrief.MAX_CONTEXT_CHARS, "call-task-context",
                )
                CallTaskLongField(
                    draft.constraints, { draft.constraints = it }, stringResource(R.string.calls_task_constraints),
                    editable, constraintsLength, CallTaskBrief.MAX_CONSTRAINT_CHARS, "call-task-constraints",
                )
            }
        }
    }

    if (!ready) {
        GroupCard {
            ListRow(MikaIcons.Gear, stringResource(R.string.calls_device_and_permissions),
                stringResource(R.string.call_ui_need_permission), first = true, onClick = onSetup) { RowChevron() }
        }
    }
    CallPrimaryButton(
        stringResource(R.string.calls_task_review), editable && number != null && brief != null,
        {
            if (number != null && brief != null) {
                review = CallTaskSubmission(number, sim?.id, sim?.label ?: missingSim, voiceProfile.name, brief)
            }
        },
        Modifier.testTag("call-task-review"),
    )
    Spacer(Modifier.height(8.dp))
    FooterNote(stringResource(R.string.calls_task_one_off))

    if (showSims) CallTaskSimDialog(
        state.simOptions, config.defaultOutgoingSimId, draft.simOverride,
        onChoose = { draft.simOverride = it; showSims = false }, onDismiss = { showSims = false },
    )
    review?.let { submission ->
        val allowed = ready && canDial && state.simOptions.any { it.id == submission.simId }
        CallTaskReviewDialog(
            submission, allowed,
            onDismiss = { review = null },
            onDial = { locked ->
                if (allowed) {
                    review = null
                    if (locked) onConfirmLocked(submission) else onConfirm(submission)
                }
            },
        )
    }
}

@Composable
private fun CallTaskLongField(
    value: String, onValue: (String) -> Unit, label: String, editable: Boolean, length: Int, max: Int, tag: String,
) {
    OutlinedTextField(
        value, onValue, enabled = editable, label = { Text(label) },
        modifier = Modifier.fillMaxWidth().padding(horizontal = 16.dp).padding(bottom = 8.dp).testTag(tag),
        minLines = 2, maxLines = 5, isError = length > max,
        supportingText = if (length > max) ({
            Text(stringResource(R.string.calls_task_limit, length, max))
        }) else null,
    )
}

@Composable
private fun CallTaskSimDialog(
    options: List<CallSim>, preferred: String?, selectedOverride: String?, onChoose: (String?) -> Unit, onDismiss: () -> Unit,
) {
    val remembered = options.firstOrNull { it.id == preferred }
    val platformDefault = options.singleOrNull { it.isDefault }
    AlertDialog(
        onDismissRequest = onDismiss, title = { Text(stringResource(R.string.calls_sim)) },
        text = {
            Column(Modifier.heightIn(max = 360.dp).verticalScroll(rememberScrollState())) {
                if (remembered != null) RadioRow(
                    stringResource(R.string.calls_sim_preferred, remembered.label), selectedOverride == null,
                    onClick = { onChoose(null) }, first = true,
                )
                if (platformDefault != null && options.size > 1) RadioRow(
                    stringResource(R.string.calls_default), selectedOverride == "default",
                    onClick = { onChoose("default") }, first = remembered == null, subtitle = platformDefault.label,
                )
                options.forEachIndexed { index, option ->
                    RadioRow(option.label, selectedOverride == option.id, onClick = { onChoose(option.id) },
                        first = index == 0 && remembered == null && platformDefault == null)
                }
                if (options.isEmpty()) Text(stringResource(R.string.calls_task_pick_sim))
            }
        },
        confirmButton = { TextButton(onClick = onDismiss) { Text(stringResource(R.string.calls_cancel)) } },
    )
}

@Composable
private fun CallTaskReviewDialog(submission: CallTaskSubmission, canDial: Boolean, onDismiss: () -> Unit, onDial: (Boolean) -> Unit) {
    var locked by remember { mutableStateOf(false) }
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(stringResource(R.string.calls_task_review)) },
        modifier = Modifier.testTag("call-task-review-dialog"),
        text = {
            Column(Modifier.heightIn(max = 400.dp).verticalScroll(rememberScrollState()),
                verticalArrangement = Arrangement.spacedBy(9.dp)) {
                TaskReviewField(stringResource(R.string.calls_number), "\u2066${submission.number}\u2069")
                TaskReviewField(stringResource(R.string.calls_sim), submission.simLabel)
                TaskReviewField(stringResource(R.string.calls_voice_service), submission.voiceName)
                TaskReviewField(stringResource(R.string.calls_task_goal), submission.brief.goal)
                if (submission.brief.questions.isNotEmpty()) {
                    TaskReviewField(stringResource(R.string.calls_task_questions),
                        submission.brief.questions.mapIndexed { index, question -> "${index + 1}. $question" }.joinToString("\n"))
                }
                if (submission.brief.context.isNotBlank()) TaskReviewField(stringResource(R.string.calls_task_context), submission.brief.context)
                if (submission.brief.constraints.isNotBlank()) TaskReviewField(stringResource(R.string.calls_task_constraints), submission.brief.constraints)
                if (canDial) {
                    for (mode in listOf(false, true)) {
                        Row(Modifier.fillMaxWidth().heightIn(min = 48.dp)
                            .testTag(if (mode) "call-mode-lock" else "call-mode-now")
                            .selectable(selected = locked == mode, role = Role.RadioButton) { locked = mode },
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                            RadioButton(selected = locked == mode, onClick = null)
                            Text(stringResource(if (mode) R.string.calls_task_dial_locked else R.string.calls_task_dial_now))
                        }
                    }
                }
                Text(stringResource(when {
                    !canDial -> R.string.calls_task_review_blocked
                    locked -> R.string.calls_task_dial_locked_note
                    else -> R.string.calls_task_confirm_note
                }),
                    style = MaterialTheme.typography.bodySmall, color = MikaTheme.colors.ink3)
            }
        },
        confirmButton = {
            TextButton(onClick = { onDial(locked) }, enabled = canDial,
                modifier = Modifier.testTag(if (locked) "call-dial-locked" else "call-dial")) {
                Text(stringResource(if (locked) R.string.calls_task_dial_locked_confirm else R.string.calls_task_confirm_dial))
            }
        },
        dismissButton = {
            TextButton(onClick = onDismiss, modifier = Modifier.testTag("call-task-review-cancel")) {
                Text(stringResource(R.string.calls_task_back_to_edit))
            }
        },
    )
}

@Composable
private fun TaskReviewField(label: String, value: String) {
    Column(verticalArrangement = Arrangement.spacedBy(2.dp)) {
        Text(label, style = MaterialTheme.typography.labelMedium, color = MikaTheme.colors.ink3)
        Text(value, style = MaterialTheme.typography.bodyMedium)
    }
}

/** AI 代拨 / 我自己拨:这是「谁说话」的决策,所以放最上面。 */
@Composable
private fun CallDialModeSwitch(manual: Boolean, onChange: (Boolean) -> Unit) {
    Row(
        Modifier.fillMaxWidth().background(MikaTheme.colors.fill, RoundedCornerShape(14.dp))
            .padding(4.dp).testTag("call-dial-mode"),
        horizontalArrangement = Arrangement.spacedBy(4.dp),
    ) {
        // 左边放「我自己拨」:和系统拨号盘一致,拨出是用户主动的动作
        ModeHalf(stringResource(R.string.calls_mode_manual), manual, "call-mode-manual") { onChange(true) }
        ModeHalf(stringResource(R.string.calls_mode_ai), !manual, "call-mode-ai") { onChange(false) }
    }
}

@Composable
private fun RowScope.ModeHalf(text: String, selected: Boolean, tag: String, onClick: () -> Unit) {
    Box(
        Modifier.weight(1f).heightIn(min = 44.dp)
            .background(if (selected) MikaTheme.colors.surface else Color.Transparent, RoundedCornerShape(11.dp))
            .clickable(onClick = onClick).testTag(tag),
        contentAlignment = Alignment.Center,
    ) {
        Text(text, fontSize = 15.sp,
            color = if (selected) MikaTheme.colors.ink else MikaTheme.colors.ink3,
            fontWeight = if (selected) FontWeight.SemiBold else FontWeight.Normal)
    }
}

/**
 * 我自己拨:只有号码、拨出卡、要不要事后转文字。
 * 这里用的是系统拨号,AI 全程不参与 —— 不连接实时语音、不播开场白。
 */
@Composable
private fun CallManualDialBody(
    number: String, onNumber: (String) -> Unit, editable: Boolean, parsed: String?,
    simLabel: String?, sims: List<CallSim>, chosenSim: String?, defaultSimId: String?,
    onSim: (String?) -> Unit, onBeforeDial: (String) -> Unit = {},
    transcribe: Boolean, onTranscribe: (Boolean) -> Unit,
    pickingContact: Boolean = false, onPickContact: (Boolean) -> Unit = {},
) {
    val context = LocalContext.current
    var pickingSim by remember { mutableStateOf(false) }
    // 人工拨号允许短号(10086/95588 这类客服号):只要求 3~20 位数字
    val manualDigits = remember(number) {
        // 手动输入/粘贴也归一化:只留开头的 + 和数字,避免带空格的号码拨不出去
        val normalised = normaliseDialNumber(number)
        normalised.takeIf { candidate -> candidate.count { it.isDigit() } in 3..20 }
    }
    Column(Modifier.fillMaxWidth().testTag("call-manual-body"), verticalArrangement = Arrangement.spacedBy(10.dp)) {
        OutlinedTextField(
            number, onNumber, enabled = editable,
            label = { Text(stringResource(R.string.calls_number)) },
            modifier = Modifier.fillMaxWidth().testTag("call-number"),
            singleLine = true,
            textStyle = TextStyle(textDirection = TextDirection.Ltr),
            keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Phone),
            isError = number.isNotBlank() && manualDigits == null,
            trailingIcon = {
                TextButton(onClick = { onPickContact(true) }, modifier = Modifier.testTag("call-pick-contact")) {
                    Text(stringResource(R.string.calls_pick_contact), fontSize = 13.sp)
                }
            },
        )
        GroupCard {
            // 拨出卡:和 AI 代拨共用同一份选择,人工拨号也走这张卡
            Row(
                Modifier.fillMaxWidth().clickable { pickingSim = true }.heightIn(min = 52.dp)
                    .padding(horizontal = 16.dp).testTag("call-manual-sim"),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Text(stringResource(R.string.calls_outgoing_sim), fontSize = 15.sp, color = MikaTheme.colors.ink)
                Spacer(Modifier.weight(1f))
                Text(
                    simLabel ?: if (sims.isEmpty()) stringResource(R.string.call_ui_follow_default_sim) else stringResource(R.string.calls_task_pick_sim),
                    fontSize = 14.sp,
                    color = MikaTheme.colors.ink3)
                Spacer(Modifier.size(6.dp))
                Icon(MikaIcons.Chevron, null, tint = MikaTheme.colors.ink3, modifier = Modifier.size(18.dp))
            }
        }
        if (pickingContact) {
            CallContactPickerDialog(onPick = { onNumber(it); onPickContact(false) }, onDismiss = { onPickContact(false) })
        }
        if (pickingSim) {
            CallTaskSimDialog(options = sims, preferred = defaultSimId, selectedOverride = chosenSim,
                onChoose = { pickingSim = false; onSim(it) }, onDismiss = { pickingSim = false })
        }
        // 通话后转成文字:系统不允许第三方 App 录通话声音,只有 ACS 作为「默认电话应用」
        // 时才拿得到通话音频通路。这里按实际能否录音来决定开不开,不能开就给一键去开通。
        val telecom = context.getSystemService(android.telecom.TelecomManager::class.java)
        val isDefaultDialer = telecom?.defaultDialerPackage == context.packageName
        val canTranscribe = isDefaultDialer && AndroidCompat.supportsDefaultDialerCallAudio()
        GroupCard {
            Row(
                Modifier.fillMaxWidth().padding(16.dp).clickable(enabled = !canTranscribe) {
                    runCatching {
                        context.startActivity(Intent(android.provider.Settings.ACTION_MANAGE_DEFAULT_APPS_SETTINGS)
                            .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
                    }
                },
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Column(Modifier.weight(1f)) {
                    Text(stringResource(R.string.calls_manual_transcribe), fontSize = 15.sp, color = MikaTheme.colors.ink)
                    Text(
                        if (transcribe) stringResource(R.string.call_ui_transcribe_on_note)
                        else if (canTranscribe) stringResource(R.string.call_ui_transcribe_ready_note)
                        else stringResource(R.string.call_ui_transcribe_blocked_note),
                        fontSize = 13.sp, color = MikaTheme.colors.ink3,
                    )
                }
                Switch(
                    transcribe, { onTranscribe(it) },
                    enabled = editable,
                    modifier = Modifier.testTag("call-manual-transcribe"),
                )
            }
            HorizontalDivider()
            Column(Modifier.fillMaxWidth().padding(horizontal = 12.dp, vertical = 2.dp)) { CallRecordingTranscribe() }
        }
        FooterNote(stringResource(R.string.calls_manual_note))
        Spacer(Modifier.size(8.dp))
        CallPrimaryButton(stringResource(R.string.calls_manual_dial), manualDigits != null && editable, {
            val target = manualDigits
            if (target == null) return@CallPrimaryButton
            onBeforeDial(target)
            val canCall = context.checkSelfPermission(android.Manifest.permission.CALL_PHONE) ==
                android.content.pm.PackageManager.PERMISSION_GRANTED
            val uri = Uri.fromParts("tel", target, null)
            val wantedSim = chosenSim ?: sims.firstOrNull { it.isDefault }?.id ?: defaultSimId
            val telecom = context.getSystemService(android.telecom.TelecomManager::class.java)
            // 有拨号权限就自己拨,并**沿用同一张卡**,避免 AI 用卡 1、人工用卡 2 的资费意外
            val placed = if (canCall && telecom != null) {
                runCatching {
                    val handle = telecom.callCapablePhoneAccounts.firstOrNull { wantedSim == null || it.id == wantedSim }
                    if (handle == null) false else {
                        val extras = android.os.Bundle().apply {
                            putParcelable(android.telecom.TelecomManager.EXTRA_PHONE_ACCOUNT_HANDLE, handle)
                        }
                        telecom.placeCall(uri, extras)
                        true
                    }
                }.getOrDefault(false)
            } else false
            if (!placed) {
                // 退回系统:有权限用 ACTION_CALL,没有就用拨号盘(号码已填好,按一下即可)
                val call = Intent(if (canCall) Intent.ACTION_CALL else Intent.ACTION_DIAL, uri)
                call.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                runCatching { context.startActivity(call) }
            }
        }, Modifier.fillMaxWidth().testTag("call-manual-dial"))
        if (manualDigits == null) FooterNote(stringResource(R.string.calls_manual_need_number))
    }
}

/** 从通讯录选号码:搜索 + 点一下回填。两个模式共用。 */
@Composable
private fun CallContactPickerDialog(onPick: (String) -> Unit, onDismiss: () -> Unit) {
    val context = LocalContext.current
    // 没授权时能在这里直接补;授权后重新读一次通讯录
    var reload by remember { mutableIntStateOf(0) }
    val contacts = remember(reload) { ContactsList.load(context) }
    val contactPermission = androidx.activity.compose.rememberLauncherForActivityResult(
        androidx.activity.result.contract.ActivityResultContracts.RequestPermission(),
    ) { reload++ }
    var query by rememberSaveable { mutableStateOf("") }
    val shown = remember(query, contacts) {
        if (query.isBlank()) contacts
        else {
            val digits = query.filter(Char::isDigit)
            contacts.filter { (number, name) ->
                name.contains(query, true) ||
                    (digits.isNotEmpty() && normaliseDialNumber(number).filter(Char::isDigit).contains(digits))
            }
        }
    }
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(stringResource(R.string.calls_pick_contact)) },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                OutlinedTextField(query, { query = it }, modifier = Modifier.fillMaxWidth(),
                    label = { Text(stringResource(R.string.calls_list_search)) }, singleLine = true)
                Text(stringResource(R.string.call_ui_contacts_total, contacts.size) +
                    if (query.isBlank()) "" else stringResource(R.string.call_ui_contacts_match, shown.size),
                    fontSize = 12.sp, color = MikaTheme.colors.ink3)
                if (contacts.isEmpty()) {
                    val missing = androidx.core.content.ContextCompat.checkSelfPermission(
                        context, android.Manifest.permission.READ_CONTACTS,
                    ) != android.content.pm.PackageManager.PERMISSION_GRANTED
                    Text(
                        if (missing) stringResource(R.string.call_ui_contacts_no_permission)
                        else stringResource(R.string.calls_list_no_contacts),
                        fontSize = 13.sp, color = MikaTheme.colors.ink3,
                    )
                    if (missing) {
                        TextButton(
                            onClick = { contactPermission.launch(android.Manifest.permission.READ_CONTACTS) },
                            modifier = Modifier.testTag("contacts-grant"),
                        ) { Text(stringResource(R.string.call_ui_contacts_grant), fontSize = 13.sp) }
                    }
                }
                LazyColumn(Modifier.heightIn(max = 380.dp).fillMaxWidth()) {
                    items(shown) { entry ->
                        val number = normaliseDialNumber(entry.first)
                        val unnamed = stringResource(R.string.call_ui_contact_unnamed)
                        val name = entry.second.ifBlank { unnamed }
                        Row(
                            Modifier.fillMaxWidth().clickable { onPick(number) }.heightIn(min = 52.dp),
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            Column(Modifier.weight(1f)) {
                                Text(number, fontSize = 16.sp, color = MikaTheme.colors.ink,
                                    style = TextStyle(textDirection = TextDirection.Ltr))
                                Text(name, fontSize = 13.sp, color = MikaTheme.colors.ink3)
                            }
                            Text(stringResource(R.string.calls_pick_use), fontSize = 13.sp,
                                color = MikaTheme.colors.accent)
                        }
                    }
                }
            }
        },
        confirmButton = { TextButton(onClick = onDismiss) { Text(stringResource(R.string.calls_cancel)) } },
    )
}

/** 填入前归一化:只留开头的 + 和数字,再去掉中国区号(+86 / 0086),留下完整号码。 */
private fun normaliseDialNumber(raw: String): String {
    val text = raw.trim()
    val digits = text.filter { it.isDigit() }
    val stripped = when {
        digits.startsWith("0086") -> digits.drop(4)
        digits.startsWith("86") && digits.length >= 13 -> digits.drop(2)
        else -> null
    }
    if (stripped != null) return stripped
    return if (text.startsWith("+")) "+$digits" else digits
}






/** 把一段刚录的 WAV 交给当前选定的语音识别模型,返回文字。 */
private suspend fun transcribeWav(context: android.content.Context, wav: ByteArray): String = runCatching {
    val app = context.applicationContext as com.wangzan101.mika.MikaApp
    val spec = com.wangzan101.mika.voice.SpeechResolver.resolve(
        app.speech.choice.value,
        com.wangzan101.mika.voice.SystemSpeech.capability(context, app.speech.systemSilent.value),
        app.providers.providers.value,
    )
    if (spec !is com.wangzan101.mika.voice.SpeechEngineSpec.Provider) {
        return@runCatching tr(R.string.call_ui_transcribe_need_provider)
    }
    com.wangzan101.mika.voice.Transcriber(okhttp3.OkHttpClient())
        .transcribe(spec.provider, app.providers.providerKey(spec.provider.id), spec.model, spec.method, wav, "zh")
}.getOrElse { e -> tr(R.string.call_ui_transcribe_failed, e.message ?: e.javaClass.simpleName) }

/** 取最新一条系统通话录音,解码后交给语音识别,返回要显示的文字。 */
private suspend fun transcribeLatestRecording(context: android.content.Context): String = runCatching {
    val app = context.applicationContext as com.wangzan101.mika.MikaApp
    val item = com.wangzan101.mika.voice.CallRecordings.latest(context)
        ?: return@runCatching tr(R.string.call_ui_recording_missing)
    val wav = com.wangzan101.mika.voice.CallRecordings.toWav(context, item.uri)
        ?: return@runCatching tr(R.string.call_ui_recording_undecodable, item.name)
    val choice = app.speech.choice.value
    val spec = com.wangzan101.mika.voice.SpeechResolver.resolve(
        choice,
        com.wangzan101.mika.voice.SystemSpeech.capability(context, app.speech.systemSilent.value),
        app.providers.providers.value,
    )
    if (spec !is com.wangzan101.mika.voice.SpeechEngineSpec.Provider) {
        return@runCatching tr(R.string.call_ui_transcribe_need_provider)
    }
    val text = com.wangzan101.mika.voice.Transcriber(okhttp3.OkHttpClient())
        .transcribe(spec.provider, app.providers.providerKey(spec.provider.id), spec.model, spec.method, wav, "zh")
    if (text.isBlank()) tr(R.string.call_ui_recording_silent) else text
}.getOrElse { e -> tr(R.string.call_ui_transcribe_error, e.message ?: e.javaClass.simpleName) }

/**
 * 「通话后转成文字」的可执行版本：系统不让第三方录通话声音,但系统自己录的通话录音在
 * /sdcard/Sounds/CallRecord 里,这里取最新一条,解码成 WAV,交给语音识别服务转文字。
 */
@Composable
private fun CallRecordingTranscribe() {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    var busy by remember { mutableStateOf(false) }
    var result by remember { mutableStateOf<String?>(null) }
    var message by remember { mutableStateOf<String?>(null) }

    Column(Modifier.fillMaxWidth()) {
    TextButton(
        onClick = {
            if (busy) return@TextButton
            busy = true
            message = null
            scope.launch {
                val outcome = withContext(Dispatchers.IO) { transcribeLatestRecording(context) }
                busy = false
                result = outcome
            }
        },
        enabled = !busy,
        modifier = Modifier.testTag("call-transcribe-latest"),
    ) {
        Text(if (busy) stringResource(R.string.call_ui_transcribing_short)
            else stringResource(R.string.call_ui_transcribe_latest), fontSize = 13.sp)
    }
    message?.let { Text(it, fontSize = 12.sp, color = MikaTheme.colors.ink3) }
    TextButton(
        onClick = {
            runCatching {
                context.startActivity(
                    Intent(android.provider.Settings.ACTION_MANAGE_APP_ALL_FILES_ACCESS_PERMISSION,
                        android.net.Uri.parse("package:" + context.packageName))
                        .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                )
            }
        },
        modifier = Modifier.testTag("call-transcribe-grant"),
    ) { Text(stringResource(R.string.call_ui_grant_files), fontSize = 13.sp) }
    }
    result?.let { text ->
        AlertDialog(
            onDismissRequest = { result = null },
            title = { Text(stringResource(R.string.call_ui_recording_dialog_title)) },
            text = { Text(text, maxLines = 20) },
            confirmButton = { TextButton(onClick = { result = null }) { Text(stringResource(R.string.call_ui_close)) } },
        )
    }
}
