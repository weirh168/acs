package com.wangzan101.mika.ui

import com.wangzan101.mika.compat.AndroidCompat

import com.wangzan101.mika.ui.theme.LocalSkinBackdrop
import androidx.compose.ui.graphics.Color
import androidx.compose.foundation.background
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.ui.unit.sp
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.toggleable
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.saveable.rememberSaveableStateHolder
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.rotate
import androidx.compose.ui.platform.LocalContext
import android.content.Context
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.text.style.TextDirection
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.wangzan101.mika.R
import com.wangzan101.mika.calls.*
import com.wangzan101.mika.i18n.tr
import com.wangzan101.mika.ui.components.*
import com.wangzan101.mika.ui.theme.MikaIcons
import com.wangzan101.mika.ui.theme.MikaShapes
import com.wangzan101.mika.ui.theme.MikaSpace
import com.wangzan101.mika.ui.theme.MikaTheme
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.text.DateFormat
import java.util.Date

/** The current call and receiving controls come first; the rest expands without changing pages. */
@Composable
fun CallSettingsScreen(runtime: CallRuntime, onInstructions: (() -> Unit)? = null, onBack: () -> Unit,
    standalone: Boolean = false, onHelperSetup: () -> Unit = {}, onAbout: () -> Unit = {},
    initialHistoryCallId: String? = null,
    updateAvailable: Boolean = false, focusRequest: Int = 0) {
    var instructionsOpen by rememberSaveable { mutableStateOf(false) }
    var voiceProfilesOpen by rememberSaveable { mutableStateOf(false) }
    var handledFocusRequest by rememberSaveable { mutableIntStateOf(0) }
    val workspaceState = rememberSaveableStateHolder()
    val taskDraft = rememberSaveable(saver = CallTaskDraft.Saver) { CallTaskDraft() }
    LaunchedEffect(focusRequest) {
        if (focusRequest > 0 && focusRequest != handledFocusRequest) {
            instructionsOpen = false
            voiceProfilesOpen = false
            handledFocusRequest = focusRequest
        }
    }
    when {
        voiceProfilesOpen -> CallVoiceProfilesScreen(runtime) { voiceProfilesOpen = false }
        instructionsOpen -> CallInstructionsScreen(runtime) { instructionsOpen = false }
        else -> workspaceState.SaveableStateProvider("call-workspace") {
            CallSettingsWorkspace(runtime, taskDraft, onBack, onInstructions ?: { instructionsOpen = true },
                { voiceProfilesOpen = true }, standalone, onHelperSetup, onAbout, updateAvailable, focusRequest, initialHistoryCallId)
        }
    }
}

@Composable
private fun CallSettingsWorkspace(
    runtime: CallRuntime, taskDraft: CallTaskDraft,
    onBack: () -> Unit, onInstructions: () -> Unit, onVoiceProfiles: () -> Unit,
    standalone: Boolean, onHelperSetup: () -> Unit, onAbout: () -> Unit, updateAvailable: Boolean,
    focusRequest: Int,
    initialHistoryCallId: String?,
) {
    val config by runtime.settings.state.collectAsState()
    val state by runtime.state.collectAsState()
    val history by runtime.history.collectAsState()
    val scope = rememberCoroutineScope()
    var busy by remember { mutableStateOf(false) }
    var controlBusy by remember { mutableStateOf(false) }
    var settingsBusy by remember { mutableStateOf(false) }
    var lastAction by remember { mutableIntStateOf(0) }
    var lastActionWasLockedDial by remember { mutableStateOf(false) }
    var feedback by remember { mutableStateOf<CallActionResult?>(null) }
    var tab by rememberSaveable { mutableStateOf(if (initialHistoryCallId != null) CallWorkspaceTab.History else CallWorkspaceTab.Receive) }
    LaunchedEffect(initialHistoryCallId) {
        if (initialHistoryCallId != null) tab = CallWorkspaceTab.History
    }
    val tabStates = rememberSaveableStateHolder()
    var liveNavigation by remember { mutableIntStateOf(0) }
    var handledLiveNavigation by remember { mutableIntStateOf(0) }
    var handledFocusRequest by rememberSaveable { mutableIntStateOf(0) }
    var taskNavigation by rememberSaveable { mutableIntStateOf(0) }
    var handledTaskNavigation by rememberSaveable { mutableIntStateOf(0) }
    var deviceNavigation by rememberSaveable { mutableIntStateOf(0) }
    var handledDeviceNavigation by rememberSaveable { mutableIntStateOf(0) }
    var pendingReuse by remember { mutableStateOf<Pair<String, CallTaskBrief>?>(null) }
    var dialog by rememberSaveable { mutableStateOf<CallDialog?>(null) }
    val idle = state.phase == CallPhase.IDLE
    val pendingLockedDial = state.lockedDialRequestId
    val failureText = stringResource(R.string.calls_action_failed)
    val settingsErrorText = stringResource(R.string.calls_device_system_settings_failed)
    val device = rememberCallDeviceControls(runtime) { feedback = CallActionResult(false, settingsErrorText) }
    val ready = state.manualReady && device.readiness.phoneAllowed && device.readiness.callNotificationsAllowed
    val canStartStandby = state.autoAnswerReady && config.autoAnswer && idle && pendingLockedDial == null &&
        device.readiness.standbyNotificationsAllowed && !busy && !controlBusy && !settingsBusy

    LaunchedEffect(focusRequest) {
        if (focusRequest > 0 && focusRequest != handledFocusRequest) {
            tab = CallWorkspaceTab.Receive
            liveNavigation++
            handledFocusRequest = focusRequest
        }
    }

    fun perform(priority: Boolean = false, lockedDial: Boolean = false, action: suspend () -> CallActionResult) {
        if (if (priority) controlBusy else busy || controlBusy) return
        if (priority) controlBusy = true else busy = true
        val sequence = ++lastAction
        lastActionWasLockedDial = lockedDial
        feedback = null
        scope.launch {
            try {
                val result = action()
                if (sequence == lastAction) feedback = result
            } catch (e: CancellationException) {
                throw e
            } catch (_: Exception) {
                if (sequence == lastAction) feedback = CallActionResult(false, failureText)
            } finally {
                if (priority) controlBusy = false else busy = false
            }
        }
    }

    suspend fun save(change: (CallConfig) -> CallConfig): Boolean {
        if (settingsBusy) return false
        settingsBusy = true
        return try {
            withContext(Dispatchers.IO) {
                synchronized(runtime.settings) { runtime.settings.save(change(runtime.settings.state.value)) }
            }
            true
        } catch (e: CancellationException) {
            throw e
        } catch (_: Exception) {
            feedback = CallActionResult(false, failureText)
            false
        } finally {
            settingsBusy = false
        }
    }

    val prepare: () -> Unit = {
        perform {
            if (!runtime.settings.state.value.enabled && !save { it.copy(enabled = true) }) {
                CallActionResult(false, failureText)
            } else runtime.prepare()
        }
    }
    val startStandby: () -> Unit = { perform { runtime.startBackgroundStandby() } }
    fun reuse(number: String, brief: CallTaskBrief) {
        taskDraft.fill(number, brief)
        tab = CallWorkspaceTab.Task
        taskNavigation++
    }

    fun openDeviceSettings() {
        tab = CallWorkspaceTab.Settings
        deviceNavigation++
    }

    PageBackground(Modifier.testTag("call-settings")) {
        Column(Modifier.fillMaxSize().navigationBarsPadding().imePadding()) {
            if (standalone) TopBar(stringResource(R.string.app_name), MikaIcons.Gear, ::openDeviceSettings,
                stringResource(R.string.calls_tab_settings), right = {
                    BarIconButton(MikaIcons.Info, stringResource(R.string.about_check), onAbout, badge = updateAvailable)
                })
            else TopBar(stringResource(R.string.calls_title), MikaIcons.Back, onBack, stringResource(R.string.back))
            if (!idle) {
                val callId = state.callId
                CurrentCallCard(
                    state = state, feedback = feedback,
                    canAnswer = ready && !busy && !controlBusy && callId != null && state.canAnswer,
                    canControl = !controlBusy && callId != null,
                    modifier = Modifier.padding(horizontal = MikaSpace.Page),
                    onAnswer = { callId?.let { perform { runtime.answer(it) } } },
                    onHangup = { callId?.let { perform(priority = true) { runtime.hangup(it) } } },
                    onTakeover = {
                        if (callId != null) perform(priority = true) {
                            withContext(Dispatchers.Main.immediate) {
                                val current = runtime.state.value
                                if (current.callId == callId && current.canTakeOver) runtime.takeover()
                                else CallActionResult(false, failureText)
                            }
                        }
                    },
                    onCancelAuto = { callId?.let { perform(priority = true) { runtime.cancelAutoAnswer(it) } } },
                    onTranscript = {
                        tab = CallWorkspaceTab.Receive
                        liveNavigation++
                    },
                )
            }
            if (pendingLockedDial != null) {
                CallLockedDialPendingRow(state, enabled = !controlBusy) {
                    perform(priority = true, lockedDial = true) { runtime.cancelLockedDial(pendingLockedDial) }
                }
            }
            CallWorkspaceTabs(tab) { tab = it }
            tabStates.SaveableStateProvider(tab.name) {
                val scroll = rememberScrollState()
                LaunchedEffect(tab, liveNavigation, taskNavigation, deviceNavigation) {
                    when (tab) {
                        CallWorkspaceTab.Receive -> if (liveNavigation != handledLiveNavigation) {
                            scroll.scrollTo(0)
                            handledLiveNavigation = liveNavigation
                        }
                        CallWorkspaceTab.Task -> if (taskNavigation != handledTaskNavigation) {
                            scroll.scrollTo(0)
                            handledTaskNavigation = taskNavigation
                        }
                        CallWorkspaceTab.Settings -> if (deviceNavigation != handledDeviceNavigation) {
                            scroll.scrollTo(0)
                            handledDeviceNavigation = deviceNavigation
                        }
                        CallWorkspaceTab.History -> Unit
                    }
                }
                Column(
                    Modifier.weight(1f).fillMaxWidth().verticalScroll(scroll)
                        .padding(horizontal = MikaSpace.Page).padding(top = 8.dp, bottom = 24.dp)
                        .testTag("call-page-" + tab.name.lowercase()),
                ) {
                    val visibleFeedback = feedback?.takeIf {
                        idle && !(lastActionWasLockedDial && it.ok && state.lockedDialDetail != null)
                    }
                    if (tab == CallWorkspaceTab.Task && idle && pendingLockedDial == null && visibleFeedback == null) {
                        state.lockedDialDetail?.let { FooterNote(it) }
                    }
                    if (tab != CallWorkspaceTab.Task) visibleFeedback?.let { CallFeedback(it) }
                    when (tab) {
                        CallWorkspaceTab.Receive -> CallReceivePage(
                            config, state, ready,
                            controlsEnabled = !settingsBusy && !controlBusy && (!busy || config.autoAnswer),
                            canStartStandby = canStartStandby,
                            standbyNeedsSetup = ready && !device.readiness.standbyNotificationsAllowed,
                            onSetup = ::openDeviceSettings,
                            onToggle = { checked ->
                                scope.launch {
                                    // 不再有观察期:开关一开就按规则接听
                                    if (save { it.copy(autoAnswer = checked) } && checked) {
                                        // 权限被系统收走过之后,先把伴侣补回来再起待命
                                        if (!state.manualReady) prepare()
                                        if (device.readiness.standbyNotificationsAllowed) startStandby()
                                    }
                                }
                            },
                            onReprepare = { scope.launch { prepare() } },
                            onStartStandby = startStandby,
                            onRules = { dialog = CallDialog.Rules },
                            onBypass = { dialog = CallDialog.Bypass },
                            onPause = { minutes -> perform(priority = true) { runtime.pauseAutoAnswer(minutes) } },
                            onResume = { perform(priority = true) { runtime.resumeAutoAnswer() } },
                            onInstructions = onInstructions,

                            history = history,

                            onHistory = { tab = CallWorkspaceTab.History },
                            onDelay = { seconds -> scope.launch { save { it.copy(autoAnswerDelaySeconds = seconds) } } },
                            onEditConfig = { change -> scope.launch { save(change) } },
                            onToggleEnabled = { on -> scope.launch { if (on) prepare() else runtime.stop(byUser = true) } },
                        )
                        CallWorkspaceTab.Task -> CallTaskScreen(
                            taskDraft, config, state, ready,
                            editable = pendingLockedDial == null && !busy && !controlBusy,
                            canDial = idle && pendingLockedDial == null && !busy && !controlBusy,
                            feedback = visibleFeedback, onSetup = ::openDeviceSettings,
                            voiceProfile = runtime.activeVoiceProfile(), onVoiceProfiles = onVoiceProfiles,
                            onConfirm = { submission ->
                                perform {
                                    runtime.dial(submission.number, simId = submission.simId, task = submission.brief)
                                }
                            },
                            onConfirmLocked = { submission ->
                                perform(lockedDial = true) {
                                    runtime.queueLockedDial(submission.number, simId = submission.simId, task = submission.brief)
                                }
                            },
                        )
                        CallWorkspaceTab.History -> {
                            TextButton(onClick = { tab = CallWorkspaceTab.Settings }, modifier = Modifier.fillMaxWidth()) {
                                Text(stringResource(R.string.calls_back_settings))
                            }
                            CallHistorySection(
                                history, state.historyWriteFailed, onMark = runtime::setHistoryHandled, onDelete = runtime::deleteHistory,
                                onRetrySummary = runtime::retrySummary,
                                focusRecordId = initialHistoryCallId,
                                onClear = runtime::clearHistory,
                                onReuseTask = if (pendingLockedDial != null || busy || controlBusy) null else { number, brief ->
                                    if (taskDraft.hasContent) pendingReuse = number to brief else reuse(number, brief)
                                },
                            )
                        }
                        CallWorkspaceTab.Settings -> CallPreferencesPage(
                            config, state, ready, deviceNavigation,
                            profile = runtime.activeVoiceProfile(),
                            canConfigure = idle && pendingLockedDial == null && !busy && !controlBusy && !settingsBusy,
                            stopBusy = controlBusy || settingsBusy, device = device, canStartStandby = canStartStandby,
                            onPrepare = prepare, onStop = { perform(priority = true) { runtime.stop(byUser = true) } },
                            onHelperSetup = onHelperSetup, onStartStandby = startStandby,
                            onCredentials = onVoiceProfiles, onProfile = { dialog = CallDialog.Profile },
                            onVoiceProfiles = onVoiceProfiles,
                            onRecords = { tab = CallWorkspaceTab.History },
                            onVerifyAudio = { verified -> perform { runtime.setAudioVerified(verified) } },
                            onDefaultSim = { id -> scope.launch { save { it.copy(defaultOutgoingSimId = id) } } },
                            onSummaryEnabled = { enabled -> scope.launch { save { it.copy(summaryEnabled = enabled) } } },
                        onClearHistory = { scope.launch { runtime.clearHistory() } },
                        )
                    }
                }
            }
        }
    }

    pendingReuse?.let { (number, brief) ->
        AlertDialog(
            onDismissRequest = { pendingReuse = null },
            title = { Text(stringResource(R.string.calls_task_replace_title)) },
            text = { Text(stringResource(R.string.calls_task_replace_note)) },
            confirmButton = {
                TextButton(enabled = !busy && !controlBusy, onClick = { pendingReuse = null; reuse(number, brief) }) {
                    Text(stringResource(R.string.calls_task_replace_action))
                }
            },
            dismissButton = { TextButton(onClick = { pendingReuse = null }) { Text(stringResource(R.string.calls_cancel)) } },
        )
    }

    when (dialog) {
        CallDialog.Rules -> CallAutoAnswerRulesDialog(
            config,
            permissionIssue = if (ready) null else stringResource(readinessSummary(config, ready)),
            onFixPermissions = { dialog = null },
            onDismiss = { dialog = null },
            onSave = { draft ->
                save {
                    it.copy(
                        preset = draft.preset,
                        answerContacts = draft.answerContacts,
                        answerStrangers = draft.answerStrangers,
                        answerHidden = draft.answerHidden,
                        answerSpam = draft.answerSpam,
                        answerRepeat = draft.answerRepeat,
                        answerInternational = draft.answerInternational,
                        answerInstitution = draft.answerInstitution,
                        // 旧的「转给本人」字段跟着反着写，避免别处读到过期开关
                        institutionTransfer = !draft.answerInstitution,
                        allowedIncomingNumbers = draft.allowed,
                        blockedIncomingNumbers = draft.blocked,
                        allowedPrefixes = draft.allowPrefixes,
                        blockedPrefixes = draft.blockPrefixes,
                        activeStartMinute = draft.activeStartMinute,
                        activeEndMinute = draft.activeEndMinute,
                        fallback = draft.fallback,
                        autoAnswerDelaySeconds = draft.delaySeconds,
                    )
                }
            },
        )
        CallDialog.Bypass -> CallBypassDialog(config.bypassIncomingNumbers, onDismiss = { dialog = null }) { numbers ->
            save { it.copy(bypassIncomingNumbers = numbers) }
        }
        CallDialog.Credentials -> CallCredentialsDialog(runtime, onDismiss = { dialog = null }) {
            lastActionWasLockedDial = false
            feedback = CallActionResult(true, it)
        }
        CallDialog.Profile -> CallProfileDialog(config, onDismiss = { dialog = null }, onSave = { edits ->
            val saved = save { latest ->
                require(canEditCallSpeaker(edits.speaker, latest.speaker))
                latest.copy(greeting = edits.greeting, systemPrompt = edits.systemPrompt,
                    speaker = edits.speaker, audioMode = edits.audioMode, maxCallSeconds = edits.maxCallSeconds)
            }
            if (saved) runtime.saveVoiceProfile(runtime.activeVoiceProfile().copy(speaker = edits.speaker)).ok else false
        })
        null -> Unit
    }
}

private enum class CallDialog { Rules, Bypass, Credentials, Profile }

private enum class CallWorkspaceTab(val label: Int) {
    Receive(R.string.calls_nav_receive), Task(R.string.calls_nav_task),
    Settings(R.string.calls_tab_settings), History(R.string.calls_tab_history),
}

@Composable
private fun CallWorkspaceTabs(selected: CallWorkspaceTab, onSelect: (CallWorkspaceTab) -> Unit) {
    // 页面底有背景图片时标签栏透出它,不留一条纯色
    val tabBg = if (LocalSkinBackdrop.current != null) Color.Transparent else MikaTheme.colors.bg
    val visibleTabs = CallWorkspaceTab.entries.filterNot { it == CallWorkspaceTab.History }
    TabRow(selectedTabIndex = if (selected == CallWorkspaceTab.History) visibleTabs.indexOf(CallWorkspaceTab.Settings) else selected.ordinal,
        containerColor = tabBg, contentColor = MikaTheme.colors.accent) {
        visibleTabs.forEach { tab ->
            Tab(
                selected = tab == selected || selected == CallWorkspaceTab.History && tab == CallWorkspaceTab.Settings,
                onClick = { onSelect(tab) },
                modifier = Modifier.heightIn(min = 48.dp).testTag("call-tab-" + tab.name.lowercase()),
            ) {
                Text(stringResource(tab.label), Modifier.padding(horizontal = 3.dp, vertical = 6.dp),
                    textAlign = TextAlign.Center, style = MaterialTheme.typography.labelLarge,
                    maxLines = 2, overflow = TextOverflow.Ellipsis)
            }
        }
    }
}

@Composable
internal fun CallFeedback(result: CallActionResult) {
    FooterNote(result.message, Modifier.semantics { liveRegion = LiveRegionMode.Polite },
        color = if (result.ok) MikaTheme.colors.ink3 else MaterialTheme.colorScheme.error)
}

@Composable
private fun CurrentCallCard(
    state: CallRuntimeState,
    feedback: CallActionResult?,
    canAnswer: Boolean,
    canControl: Boolean,
    modifier: Modifier = Modifier,
    onAnswer: () -> Unit,
    onHangup: () -> Unit,
    onTakeover: () -> Unit,
    onCancelAuto: () -> Unit,
    onTranscript: () -> Unit,
) {
    val cancelAuto = state.autoAnswerStage == CallAutoAnswerStage.COUNTDOWN ||
        state.autoAnswerStage == CallAutoAnswerStage.PREPARING
    val ringing = state.phase == CallPhase.RINGING && state.autoAnswerStage != CallAutoAnswerStage.ANSWERING
    val cancelManual = ringing && state.canTakeOver && !cancelAuto
    val showTakeover = state.canTakeOver && !cancelAuto && !ringing
    val phase = when (state.autoAnswerStage) {
        CallAutoAnswerStage.COUNTDOWN -> state.autoAnswerRemainingSeconds?.let {
            stringResource(R.string.calls_auto_countdown, it)
        } ?: stringResource(R.string.calls_answer_pending)
        CallAutoAnswerStage.PREPARING -> stringResource(R.string.calls_auto_preparing)
        CallAutoAnswerStage.ANSWERING -> stringResource(R.string.calls_auto_answering)
        else -> if (state.aiActive) stringResource(R.string.calls_ai_active) else phaseLabel(state.phase)
    }
    MikaCard(modifier.padding(bottom = 6.dp).testTag("call-current")) {
        Column(Modifier.fillMaxWidth().padding(horizontal = 12.dp, vertical = 8.dp),
            verticalArrangement = Arrangement.spacedBy(4.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                IconTile(MikaIcons.Phone, if (state.aiActive || cancelAuto) TileTone.Accent else TileTone.Neutral)
                Column(Modifier.weight(1f)) {
                    Text(phase, style = MaterialTheme.typography.titleSmall, maxLines = 2, overflow = TextOverflow.Ellipsis)
                    val party = state.number?.let { "\u2066$it\u2069" }
                        ?: stringResource(R.string.calls_unknown_number).takeIf { state.direction == CallDirection.INCOMING }
                    val direction = state.direction?.let { directionLabel(it) }
                    val subtitle = listOfNotNull(direction, party).joinToString(" · ")
                    if (subtitle.isNotBlank()) Text(subtitle, style = MaterialTheme.typography.bodySmall,
                        color = MikaTheme.colors.ink3, maxLines = 1, overflow = TextOverflow.Ellipsis)
                }
                if (state.aiActive || state.liveTranscript.isNotEmpty()) {
                    IconButton(onClick = onTranscript, modifier = Modifier.testTag("call-current-transcript")) {
                        Icon(MikaIcons.Message, contentDescription = stringResource(R.string.calls_live_transcript),
                            tint = MikaTheme.colors.accent)
                    }
                }
            }
            if (ringing || showTakeover || cancelAuto || state.canHangUp) {
                Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(5.dp),
                    verticalAlignment = Alignment.CenterVertically) {
                    if (ringing || showTakeover) {
                        val action = when {
                            cancelManual -> Triple(R.string.calls_cancel_ai_answer, onTakeover, "call-cancel-ai-answer")
                            showTakeover -> Triple(R.string.calls_takeover, onTakeover, "call-takeover")
                            else -> Triple(R.string.calls_answer, onAnswer, "call-answer")
                        }
                        Button(onClick = action.second, enabled = if (cancelManual || showTakeover) canControl else canAnswer,
                            modifier = Modifier.weight(1.25f).heightIn(min = 48.dp).testTag(action.third),
                            shape = MikaShapes.Button, contentPadding = PaddingValues(horizontal = 7.dp, vertical = 6.dp),
                            colors = ButtonDefaults.buttonColors(containerColor = MikaTheme.colors.accent, contentColor = MikaTheme.colors.onAccent),
                        ) { Text(stringResource(action.first), textAlign = TextAlign.Center) }
                    }
                    if (cancelAuto) OutlinedButton(onClick = onCancelAuto, enabled = canControl,
                        modifier = Modifier.weight(1.25f).heightIn(min = 48.dp).testTag("call-cancel-auto"),
                        contentPadding = PaddingValues(horizontal = 6.dp, vertical = 6.dp),
                    ) { Text(stringResource(R.string.calls_auto_cancel), textAlign = TextAlign.Center) }
                    if (state.canHangUp) TextButton(onClick = onHangup, enabled = canControl,
                        modifier = Modifier.weight(.85f).heightIn(min = 48.dp).testTag("call-hangup"),
                        contentPadding = PaddingValues(horizontal = 4.dp, vertical = 6.dp),
                    ) { Text(stringResource(R.string.calls_hangup), textAlign = TextAlign.Center,
                        color = if (canControl) MaterialTheme.colorScheme.error else MikaTheme.colors.ink3) }
                }
            }
            feedback?.let {
                Text(it.message, Modifier.semantics { liveRegion = LiveRegionMode.Polite },
                    style = MaterialTheme.typography.bodySmall, maxLines = 2, overflow = TextOverflow.Ellipsis,
                    color = if (it.ok) MikaTheme.colors.ink3 else MaterialTheme.colorScheme.error)
            }
        }
    }
}

@Composable
private fun LiveCallTranscript(callId: String?, lines: List<CallTranscriptLine>) {
    var expanded by rememberSaveable(callId) { mutableStateOf(false) }
    Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
        Text(stringResource(R.string.calls_live_transcript), Modifier.weight(1f), style = MaterialTheme.typography.titleSmall)
        if (lines.size > 3) TextButton(onClick = { expanded = !expanded }) {
            Text(stringResource(if (expanded) R.string.calls_collapse else R.string.calls_expand))
        }
    }
    if (lines.isEmpty()) {
        Text(stringResource(R.string.calls_live_waiting), style = MaterialTheme.typography.bodySmall, color = MikaTheme.colors.ink3)
    } else Column(Modifier.testTag("call-live-transcript"), verticalArrangement = Arrangement.spacedBy(6.dp)) {
        (if (expanded) lines else lines.takeLast(3)).forEach { line ->
            CallTranscriptText(line)
        }
    }
}

@Composable
private fun CallReceivePage(
    config: CallConfig, state: CallRuntimeState, ready: Boolean, controlsEnabled: Boolean,
    canStartStandby: Boolean, standbyNeedsSetup: Boolean,
    onSetup: () -> Unit, onToggle: (Boolean) -> Unit, onRules: () -> Unit, onBypass: () -> Unit,
    onPause: (Int) -> Unit, onResume: () -> Unit, onInstructions: () -> Unit, onStartStandby: () -> Unit,
    history: List<CallRecord> = emptyList(), onHistory: () -> Unit = {},
    onDelay: (Int) -> Unit = {},
    onEditConfig: ((CallConfig) -> CallConfig) -> Unit = {},
    onToggleEnabled: (Boolean) -> Unit = {},
    onReprepare: () -> Unit = {},
) {
    var scopeOpen by rememberSaveable { mutableStateOf(false) }
    var importantOpen by rememberSaveable { mutableStateOf(false) }
    var pauseOpen by rememberSaveable { mutableStateOf(false) }
    val liveContext = LocalContext.current
    // 总开关(AI 电话)在接听页;设置页只负责它能不能正常工作
    GroupCard {
        ListRow(MikaIcons.Phone, stringResource(R.string.calls_enable),
            stringResource(if (config.enabled) R.string.calls_enabled_summary else R.string.calls_system_default),
            first = true) {
            MikaSwitch(config.enabled, onToggleEnabled, enabled = controlsEnabled || config.enabled,
                modifier = Modifier.testTag("call-enabled"))
        }
    }
    // 第一道红条:总开关和自动接听都开着,但某道门没过时,先说清"现在不会接"。
    // 以前只在伴侣权限被收回时提示,助手断开/音频没过时页面照样显示待命,来电一个都不接。
    run {
        val gates = com.wangzan101.mika.calls.CallAutoAnswerGate
        val readiness = com.wangzan101.mika.calls.CallAutoAnswerGate.Readiness(
            manualReady = state.manualReady,
            shellConnected = state.shellConnected,
            audioReady = state.audioReady,
            notificationsAvailable = state.notificationsAvailable,
            standbyRunning = state.backgroundStandbyRunning,
            autoAnswerReady = state.autoAnswerReady,
        )
        if (gates.shouldWarn(config, readiness) && state.manualReady) {
            Spacer(Modifier.size(12.dp))
            CallAnswerBlockedBanner(
                block = gates.blockOf(config, readiness),
                reason = state.autoAnswerBlockedReason ?: state.backgroundStandbyBlockedReason,
                enabled = controlsEnabled,
                onReprepare = onReprepare,
                onStartStandby = onStartStandby,
                onOpenSettings = onSetup,
            )
        }
    }
    // 开关开着、自动接听也开着,但伴侣权限被系统收回:当场给一条带按钮的提示,别让它在后台静默失效
    if (config.enabled && config.autoAnswer && !state.manualReady) {
        Spacer(Modifier.size(12.dp))
        ReArmBanner(
            reason = state.autoAnswerBlockedReason ?: stringResource(R.string.calls_needs_setup),
            onReprepare = onReprepare,
            enabled = controlsEnabled,
            shellConnected = state.shellConnected,
        )
    }
    Spacer(Modifier.size(12.dp))
    // 接听范围提到最上面:普通人最想改的就是「AI 接谁的电话」
    GroupCard(Modifier.testTag("call-scope-card")) {
        ListRow(
            MikaIcons.Phone,
            stringResource(R.string.call_ui_scope),
            rulesSummary(config),
            first = true,
            onClick = onRules,
        ) { RowChevron() }
        HorizontalDivider()
        Row(
            Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 12.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Text(stringResource(R.string.call_ui_ring_delay_label), Modifier.weight(1f), fontSize = 15.sp, color = MikaTheme.colors.ink)
            RingDelayChip(config.autoAnswerDelaySeconds, onDelay)
        }
    }
    // 精确掉线急救闹钟：没授权时系统会把 30 秒急救往后拖（实测 +22 秒窗口）。
    // 只陈述事实 + 给一个去授权的入口，不自动跳系统设置。
    if (config.enabled && config.autoAnswer) {
        val exactGranted = remember {
            runCatching {
                AndroidCompat.canScheduleExactAlarms(liveContext)
            }.getOrDefault(false)
        }
        if (!exactGranted) {
            Spacer(Modifier.size(12.dp))
            ExactAlarmHint(onGrant = {
                runCatching {
                    liveContext.startActivity(
                        android.content.Intent(android.provider.Settings.ACTION_REQUEST_SCHEDULE_EXACT_ALARM)
                            .setData(android.net.Uri.parse("package:${liveContext.packageName}"))
                            .addFlags(android.content.Intent.FLAG_ACTIVITY_NEW_TASK)
                    )
                }
            })
        }
    }
    Spacer(Modifier.size(12.dp))
    if (state.aiActive || state.liveTranscript.isNotEmpty()) {
        GroupCard {
            Column(Modifier.fillMaxWidth().padding(16.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                Text(
                    callerLabel(liveContext, state.number),
                    fontSize = 13.sp, color = MikaTheme.colors.ink3,
                )
                LiveCallTranscript(state.callId, state.liveTranscript)
                // 一键纠正:只给两个按钮,规则由个案累积,不用进设置页
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    val number = state.number
                    OutlinedButton(
                        onClick = {
                            if (number != null) onEditConfig { cfg ->
                                cfg.copy(bypassIncomingNumbers = cfg.bypassIncomingNumbers + number)
                            }
                        },
                        enabled = number != null,
                        modifier = Modifier.weight(1f).testTag("call-fix-person"),
                    ) { Text(stringResource(R.string.calls_fix_person), fontSize = 13.sp) }
                    OutlinedButton(
                        onClick = {
                            onEditConfig { cfg ->
                                val inContacts = number != null && ContactsLookup.inContacts(liveContext, number)
                                CallPolicy.quickFixAnswerCategory(cfg, number, inContacts)
                            }
                        },
                        modifier = Modifier.weight(1f).testTag("call-fix-category"),
                    ) { Text(stringResource(R.string.calls_fix_category), fontSize = 13.sp) }
                }
            }
        }
    }
    CallTodayCard(history, onHistory)
    Spacer(Modifier.size(12.dp))
    // 和「拨出卡」一个形态:一行标题 + 选中值 + 箭头,点开再勾
    if (state.simOptions.size > 1) {
        var simPicker by rememberSaveable { mutableStateOf(false) }
        val allSameCarrier = state.simOptions.map { it.label.substringBefore(" · ") }.distinct().size == 1
        val chosen = if (config.autoAnswerSimIds.isEmpty() || config.autoAnswerSimIds.size == state.simOptions.size)
            state.simOptions.map { it.id } else config.autoAnswerSimIds.toList()
        val separator = stringResource(R.string.call_ui_list_separator)
        val summary = when {
            chosen.isEmpty() -> stringResource(R.string.call_ui_sim_summary_none)
            chosen.size == state.simOptions.size -> if (allSameCarrier)
                state.simOptions.first().label.substringBefore(" · ") else
                state.simOptions.map { it.label.substringBefore(" · ") }.distinct().joinToString(separator)
            chosen.size == 1 -> state.simOptions.firstOrNull { it.id == chosen.first() }?.label
                ?: stringResource(R.string.call_ui_sim_one_card)
            else -> state.simOptions.filter { it.id in chosen }.joinToString(separator) { it.label }
        }
        GroupLabel(stringResource(R.string.calls_sims_title))
        GroupCard(Modifier.testTag("call-sims")) {
            ListRow(MikaIcons.Phone, stringResource(R.string.call_ui_answer_sim), summary, first = true,
                onClick = { simPicker = true }) { RowChevron() }
        }
        if (simPicker) {
            AlertDialog(
                onDismissRequest = { simPicker = false },
                title = { Text(stringResource(R.string.call_ui_answer_sim)) },
                text = {
                    Column {
                        state.simOptions.forEach { sim ->
                            val on = config.autoAnswerSimIds.isEmpty() ||
                                config.autoAnswerSimIds.size == state.simOptions.size ||
                                sim.id in config.autoAnswerSimIds
                            Row(
                                Modifier.fillMaxWidth().toggleable(on, role = Role.Checkbox) {
                                    val current = if (config.autoAnswerSimIds.isEmpty() ||
                                        config.autoAnswerSimIds.size == state.simOptions.size)
                                        state.simOptions.map { it.id }.toSet() else config.autoAnswerSimIds
                                    val next = if (on) current - sim.id else current + sim.id
                                    onEditConfig { cfg ->
                                        cfg.copy(autoAnswerSimIds = if (next.size == state.simOptions.size) emptySet() else next)
                                    }
                                }.padding(vertical = 6.dp),
                                verticalAlignment = Alignment.CenterVertically,
                            ) {
                                Checkbox(on, null)
                                Text(sim.label, fontSize = 15.sp, modifier = Modifier.padding(start = 8.dp))
                            }
                        }
                        Text(stringResource(R.string.call_ui_sim_pick_note), fontSize = 12.sp, color = MikaTheme.colors.ink3)
                    }
                },
                confirmButton = { TextButton(onClick = { simPicker = false }) { Text(stringResource(R.string.call_ui_done)) } },
            )
        }
        Spacer(Modifier.size(12.dp))
    }
    GroupLabel(stringResource(R.string.calls_exceptions))
    GroupCard(Modifier.testTag("call-exceptions")) {
        ExceptionRow(stringResource(R.string.calls_who_i_answer),
            stringResource(R.string.calls_who_i_answer_note, config.bypassIncomingNumbers.size),
            "call-exceptions-bypass", onBypass)
        HorizontalDivider()
        ExceptionRow(stringResource(R.string.calls_who_ai_answers),
            stringResource(R.string.calls_who_ai_answers_note, config.allowedIncomingNumbers.size),
            "call-exceptions-allow", onRules)
    }
    Spacer(Modifier.size(12.dp))
    val autoLabel = stringResource(R.string.calls_auto_answer)
    val canTurnOn = ready && config.audioVerified && state.phase == CallPhase.IDLE &&
        CallPolicy.answersSomeCallers(config)
    GroupCard {
        Row(
            Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 14.dp),
            horizontalArrangement = Arrangement.spacedBy(12.dp), verticalAlignment = Alignment.CenterVertically,
        ) {
            IconTile(MikaIcons.Bell, when (state.autoAnswerStage) {
                CallAutoAnswerStage.STANDBY -> TileTone.Ok
                CallAutoAnswerStage.PAUSED, CallAutoAnswerStage.BLOCKED -> TileTone.Warn
                else -> TileTone.Neutral
            })
            Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(3.dp)) {
                Text(autoLabel, style = MaterialTheme.typography.titleMedium)
                Text(autoAnswerSummary(config, state), style = MaterialTheme.typography.bodySmall, color = MikaTheme.colors.ink3)
            }
            MikaSwitch(
                config.autoAnswer, onToggle,
                modifier = Modifier.testTag("call-auto-answer").semantics { contentDescription = autoLabel },
                enabled = controlsEnabled && (config.autoAnswer || canTurnOn),
            )
        }
        if (!ready || !config.audioVerified) {
            HorizontalDivider()
            ListRow(MikaIcons.Gear, stringResource(R.string.calls_device_and_permissions),
                stringResource(if (!ready) R.string.calls_needs_setup else R.string.calls_verify_note),
                onClick = onSetup) { RowChevron() }
        }
        if (config.autoAnswer) {
            CallBackgroundStandbyRow(config, state, canStartStandby, onStartStandby, onSetup.takeIf { standbyNeedsSetup })
        }
    }

    GroupLabel(stringResource(R.string.call_ui_runtime_health))
    GroupCard(Modifier.testTag("call-runtime-health")) {
        RuntimeHealthSection()
    }

    GroupLabel(stringResource(R.string.calls_rules))
    GroupCard(Modifier.testTag("call-incoming-rules")) {
        val paused = state.autoAnswerStage == CallAutoAnswerStage.PAUSED
        CallFoldRow(MikaIcons.Clock, stringResource(R.string.calls_rule_pause), pauseOpen,
            "call-rules-pause", subtitle = if (paused) autoAnswerSummary(config, state) else null) { pauseOpen = !pauseOpen }
        if (pauseOpen) {
            if (!config.autoAnswer && !paused) {
                FooterNote(stringResource(R.string.calls_pause_enable_first))
            } else Row(Modifier.fillMaxWidth().padding(horizontal = 12.dp), horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                if (paused) {
                    TextButton(onClick = onResume, enabled = controlsEnabled,
                        modifier = Modifier.weight(1f).testTag("call-resume-auto")) {
                        Text(stringResource(R.string.calls_auto_resume))
                    }
                } else {
                    TextButton(onClick = { onPause(30) }, enabled = controlsEnabled,
                        modifier = Modifier.weight(1f).testTag("call-pause-30")) {
                        Text(stringResource(R.string.calls_auto_pause_30))
                    }
                    TextButton(onClick = { onPause(120) }, enabled = controlsEnabled,
                        modifier = Modifier.weight(1f).testTag("call-pause-120")) {
                        Text(stringResource(R.string.calls_auto_pause_120))
                    }
                }
            }
        }
    }
    GroupCard {
        ListRow(MikaIcons.Doc, stringResource(R.string.calls_instructions_entry), first = true, onClick = onInstructions) {
            RowChevron()
        }
    }
    FooterNote(stringResource(R.string.calls_privacy_note))
}

@Composable
private fun CallPreferencesPage(
    config: CallConfig, state: CallRuntimeState, ready: Boolean, openDeviceRequest: Int,
    profile: CallVoiceProfile,
    canConfigure: Boolean, stopBusy: Boolean, device: CallDeviceControls, canStartStandby: Boolean,
    onPrepare: () -> Unit, onStop: () -> Unit, onCredentials: () -> Unit, onProfile: () -> Unit,
    onVoiceProfiles: () -> Unit, onRecords: () -> Unit,
    onVerifyAudio: (Boolean) -> Unit, onDefaultSim: (String?) -> Unit,
    onSummaryEnabled: (Boolean) -> Unit,
    onClearHistory: () -> Unit = {},
    onHelperSetup: () -> Unit, onStartStandby: () -> Unit,
) {
    var deviceOpen by rememberSaveable { mutableStateOf(!ready || !config.audioVerified) }
    var backgroundOpen by rememberSaveable { mutableStateOf(false) }
    var advancedOpen by rememberSaveable { mutableStateOf(false) }
    var simOpen by rememberSaveable { mutableStateOf(false) }
    var lastDeviceRequest by rememberSaveable { mutableIntStateOf(0) }
    LaunchedEffect(openDeviceRequest) {
        if (openDeviceRequest != lastDeviceRequest) {
            deviceOpen = true
            lastDeviceRequest = openDeviceRequest
        }
    }

    // 体检卡:只列这四项真实可判定的状态,不写"永远通过"的假检查
    val healthContext = LocalContext.current
    val checks = listOf(
        stringResource(R.string.calls_check_phone) to device.readiness.phoneAllowed,
        stringResource(R.string.calls_check_notifications) to device.readiness.callNotificationsAllowed,
        stringResource(R.string.calls_check_standby) to device.readiness.standbyNotificationsAllowed,
        stringResource(R.string.calls_check_audio) to config.audioVerified,
    )
    val failed = checks.filterNot { it.second }
    GroupCard(Modifier.testTag("call-health")) {
        Column(Modifier.fillMaxWidth().padding(16.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
            Text(
                stringResource(if (failed.isEmpty()) R.string.calls_health_ok else R.string.calls_health_issue, failed.size),
                style = MaterialTheme.typography.titleSmall,
                color = if (failed.isEmpty()) MikaTheme.colors.ok else MikaTheme.colors.warn,
            )
            checks.forEach { (label, ok) ->
                Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                    Text(label, Modifier.weight(1f), style = MaterialTheme.typography.bodyMedium)
                    Text(
                        stringResource(if (ok) R.string.calls_check_ok else R.string.calls_check_todo),
                        style = MaterialTheme.typography.bodySmall,
                        color = if (ok) MikaTheme.colors.ok else MikaTheme.colors.warn,
                    )
                }
            }
            Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                Text(stringResource(R.string.calls_control_name), Modifier.weight(1f), style = MaterialTheme.typography.bodyMedium)
                Text(
                    stringResource(if (state.prepared) R.string.calls_control_ready else R.string.calls_control_not_ready),
                    style = MaterialTheme.typography.bodySmall,
                    color = if (state.prepared) MikaTheme.colors.ok else MikaTheme.colors.warn,
                )
            }
            Row(
                Modifier.fillMaxWidth().then(
                    if (!state.shellConnected) Modifier.clickable {
                        com.wangzan101.mika.setup.AutoPairing.openPhoneSetup(healthContext)
                    } else Modifier,
                ),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Text(stringResource(R.string.calls_helper_name), Modifier.weight(1f), style = MaterialTheme.typography.bodyMedium)
                Text(
                    stringResource(if (state.shellConnected) R.string.calls_device_helper_connected else R.string.calls_more_rt_helper_not_connected),
                    style = MaterialTheme.typography.bodySmall,
                    color = if (state.shellConnected) MikaTheme.colors.ok else MikaTheme.colors.warn,
                )
            }
            if (failed.isNotEmpty()) {
                TextButton(onClick = onHelperSetup, modifier = Modifier.testTag("call-health-fix")) {
                    Text(stringResource(R.string.calls_health_fix, failed.size))
                }
            }
        }
    }

    GroupLabel(stringResource(R.string.calls_settings_voice_group))
    GroupCard {
        // AI 声音:右端直接给当前值,点一下换声音 / 试听
        ListRow(MikaIcons.Mic, stringResource(R.string.calls_voice_service),
            "${profile.name} · " + stringResource(when {
                !profile.credentialsConfigured -> R.string.calls_key_missing
                !profile.connectionTested -> R.string.calls_voice_status_untested
                else -> R.string.calls_voice_status_tested
            }), first = true, onClick = onVoiceProfiles.takeIf { canConfigure }) {
            Text(stringResource(R.string.calls_voice_try), fontSize = 13.sp, color = MikaTheme.colors.accent)
        }
        ListRow(MikaIcons.Message, stringResource(R.string.calls_voice_language),
            stringResource(R.string.calls_voice_language_value))
        ListRow(MikaIcons.Message, stringResource(R.string.calls_profile),
            stringResource(R.string.calls_voice_quality_value), onClick = onProfile.takeIf { canConfigure }) { RowChevron() }
    }


    GroupLabel(stringResource(R.string.calls_settings_data_group))
    GroupCard {
        ListRow(MikaIcons.Doc, stringResource(R.string.calls_history_title), stringResource(R.string.calls_data_retention),
            onClick = onRecords)
        ListRow(MikaIcons.Shield, stringResource(R.string.calls_data_summary),
            stringResource(if (config.summaryEnabled) R.string.calls_data_summary_on else R.string.calls_data_summary_off)) {
            MikaSwitch(config.summaryEnabled, onSummaryEnabled, enabled = canConfigure,
                modifier = Modifier.testTag("call-summary-toggle"))
        }
        ListRow(MikaIcons.Trash, stringResource(R.string.calls_data_clear), null, onClick = onClearHistory)
    }
    GroupLabel(stringResource(R.string.calls_settings_device_group))
    GroupCard {
        CallFoldRow(MikaIcons.Gear, stringResource(R.string.calls_device_and_permissions), deviceOpen, "call-settings-device",
            subtitle = stringResource(readinessSummary(config, ready))) { deviceOpen = !deviceOpen }
        if (deviceOpen) {
            CallPermissionRows(device, state.shellConnected, canConfigure, onHelperSetup)
            CallReadinessActions(config, state, ready, profile, canConfigure, stopBusy, device.readiness,
                onPrepare, onStop, onCredentials)
            val canVerify = canConfigure && (ready || config.audioVerified)
            Row(
                Modifier.fillMaxWidth().toggleable(config.audioVerified, enabled = canVerify, role = Role.Checkbox,
                    onValueChange = onVerifyAudio).padding(horizontal = 16.dp, vertical = 8.dp).heightIn(min = 48.dp),
                horizontalArrangement = Arrangement.spacedBy(12.dp), verticalAlignment = Alignment.CenterVertically,
            ) {
                Checkbox(config.audioVerified, onCheckedChange = null, enabled = canVerify)
                Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
                    Text(stringResource(R.string.calls_audio_verified), style = MaterialTheme.typography.bodyMedium)
                    if (!config.audioVerified) Text(stringResource(R.string.calls_verify_note),
                        style = MaterialTheme.typography.bodySmall, color = MikaTheme.colors.ink3)
                }
            }
            state.audioDetail?.let { FooterNote(it) }
        }
    }

    GroupCard {
        CallFoldRow(MikaIcons.Bell, stringResource(R.string.calls_background_settings), backgroundOpen, "call-settings-background",
            subtitle = stringResource(backgroundStandbyStatus(config, state))) { backgroundOpen = !backgroundOpen }
        if (backgroundOpen) {
            if (config.autoAnswer) {
                CallBackgroundStandbyRow(config, state, canStartStandby, onStartStandby)
                if (!state.backgroundStandbyStarting) {
                    state.backgroundStandbyBlockedReason?.let { FooterNote(it) }
                }
            }
            CallBatterySettingsRow(device, canConfigure)
            FooterNote(stringResource(R.string.calls_background_lock_screen_note))
            if (device.readiness.callNotificationsAllowed) {
                TextButton(onClick = device.callChannelAction, enabled = canConfigure, modifier = Modifier.fillMaxWidth()) {
                    Text(stringResource(R.string.calls_notification_settings))
                }
            }
        }
    }

    GroupCard {
        Row(
            Modifier.fillMaxWidth().toggleable(config.summaryEnabled, enabled = canConfigure, role = Role.Switch,
                onValueChange = onSummaryEnabled).padding(horizontal = 16.dp, vertical = 12.dp),
            horizontalArrangement = Arrangement.spacedBy(12.dp), verticalAlignment = Alignment.CenterVertically,
        ) {
            Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                Text(stringResource(R.string.calls_summary_enable), style = MaterialTheme.typography.bodyMedium)
                Text(stringResource(R.string.calls_summary_cloud_consent), style = MaterialTheme.typography.bodySmall,
                    color = MikaTheme.colors.ink3)
            }
            Switch(config.summaryEnabled, onCheckedChange = null, enabled = canConfigure,
                modifier = Modifier.testTag("call-summary-enabled"))
        }
    }

    GroupCard {
        val preferred = config.defaultOutgoingSimId
        val selected = state.simOptions.firstOrNull { it.id == preferred }
        val summary = when {
            selected != null -> stringResource(R.string.calls_sim_preferred, selected.label)
            preferred != null -> stringResource(R.string.calls_sim_unavailable)
            else -> stringResource(R.string.calls_sim_ask_each_time)
        }
        CallFoldRow(MikaIcons.Phone, stringResource(R.string.calls_default_sim_settings), simOpen, "call-settings-sim",
            subtitle = summary) { simOpen = !simOpen }
        if (simOpen) {
            HorizontalDivider()
            RadioRow(stringResource(R.string.calls_sim_ask_each_time), preferred == null,
                onClick = { onDefaultSim(null) }, first = true, enabled = canConfigure)
            state.simOptions.forEach { sim ->
                RadioRow(sim.label, preferred == sim.id, onClick = { onDefaultSim(sim.id) }, enabled = canConfigure,
                    subtitle = if (sim.isDefault) stringResource(R.string.calls_default) else null)
            }
        }
    }

    GroupCard {
        CallFoldRow(MikaIcons.Gear, stringResource(R.string.calls_advanced), advancedOpen, "call-settings-advanced",
            subtitle = stringResource(R.string.calls_advanced_summary)) { advancedOpen = !advancedOpen }
        if (advancedOpen) {
            ListRow(MikaIcons.Mic, stringResource(R.string.calls_audio_route),
                stringResource(if (config.audioMode == CallAudioMode.DIRECT) R.string.calls_audio_direct else R.string.calls_audio_redirect),
                first = true, onClick = onProfile.takeIf { canConfigure }) { RowChevron() }
            ListRow(MikaIcons.Bell, stringResource(R.string.calls_connection_test),
                stringResource(if (ready) R.string.calls_ready else R.string.calls_needs_setup),
                onClick = onPrepare.takeIf { canConfigure }) { RowChevron() }
            // 免提代接:没有通话伴侣权限的机型(realme/ColorOS 等)用公开 API 接起来,
            // 靠扬声器+麦克风说话与录音,效果不如系统通话音频,但不需要 root。
            val ctx = androidx.compose.ui.platform.LocalContext.current
            var acoustic by remember { mutableStateOf(com.wangzan101.mika.calls.AcousticAnswer.enabled(ctx)) }
            ListRow(MikaIcons.Mic, stringResource(R.string.call_ui_acoustic_title),
                if (acoustic) stringResource(R.string.call_ui_acoustic_on) else stringResource(R.string.call_ui_acoustic_off),
                onClick = {
                    acoustic = !acoustic
                    com.wangzan101.mika.calls.AcousticAnswer.setEnabled(ctx, acoustic)
                }) { MikaSwitch(acoustic, null) }
            FooterNote(stringResource(R.string.call_ui_acoustic_note))
            FooterNote(stringResource(R.string.calls_advanced_note))
        }
    }

}

@Composable
private fun CallReadinessActions(
    config: CallConfig, state: CallRuntimeState, ready: Boolean, profile: CallVoiceProfile, enabled: Boolean, stopBusy: Boolean,
    device: CallDeviceReadiness,
    onPrepare: () -> Unit, onStop: () -> Unit, onCredentials: () -> Unit,
) {
    val canPrepare = state.shellConnected && device.phoneAllowed && device.callNotificationsAllowed
    Column(Modifier.fillMaxWidth().testTag("call-readiness").padding(horizontal = 16.dp, vertical = 12.dp),
        verticalArrangement = Arrangement.spacedBy(8.dp)) {
        Text(
            when {
                !config.enabled -> stringResource(R.string.calls_system_default)
                ready -> stringResource(R.string.calls_limits, config.maxCallSeconds)
                else -> stringResource(R.string.calls_needs_setup)
            },
            style = MaterialTheme.typography.bodySmall, color = MikaTheme.colors.ink3,
        )
        if (canPrepare && state.prepared && (!profile.credentialsConfigured || !profile.connectionTested)) {
            CallPrimaryButton(stringResource(R.string.calls_voice_setup), enabled, onCredentials)
        } else if (canPrepare && !ready) {
            CallPrimaryButton(stringResource(if (config.enabled) R.string.calls_prepare else R.string.calls_enable),
                enabled, onPrepare, Modifier.testTag("call-enable"))
        }
        if (config.enabled) {
            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                if (ready) TextButton(onClick = onPrepare, enabled = enabled, modifier = Modifier.weight(1f)) {
                    Text(stringResource(R.string.calls_prepare))
                }
                TextButton(onClick = onStop, enabled = !stopBusy, modifier = Modifier.weight(1f).testTag("call-disable")) {
                    Text(stringResource(R.string.calls_disable_short))
                }
            }
        }
    }
}

/**
 * 自动接听起不来的提示条。
 *
 * 内置助手没连上时「重新准备」根本点不动(准备本身要助手),所以那种情况改成把启动命令摆出来并允许复制:
 * 插线上电脑跑一次,助手一连上 App 会自己补配置、自己开待命,不用再点任何按钮。
 */
/**
 * 「精确急救闹钟未授权」黄条。
 *
 * 不是阻断：不授权也能用，只是系统会把 30 秒急救拖出一个窗口（实测 +22 秒）。
 * 所以这里不写"不会接听"，只写"掉线后可能晚一点补回来"。
 */
@Composable
private fun ExactAlarmHint(onGrant: () -> Unit) {
    Column(
        Modifier.fillMaxWidth().background(MikaTheme.colors.warnSoft, RoundedCornerShape(12.dp))
            .padding(14.dp).testTag("call-exact-alarm-hint"),
        verticalArrangement = Arrangement.spacedBy(4.dp),
    ) {
        Text(
            stringResource(R.string.calls_exact_alarm_title),
            fontSize = 15.sp, fontWeight = FontWeight.SemiBold, color = MikaTheme.colors.warn,
        )
        Text(stringResource(R.string.calls_exact_alarm_body), fontSize = 13.sp, color = MikaTheme.colors.ink2)
        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.End) {
            MikaButton(stringResource(R.string.calls_exact_alarm_grant), { onGrant() }, size = ButtonSize.Small)
        }
    }
}

/**
 * 「现在不会自动接听」红条。
 *
 * 用 badSoft(红底)而不是 warnSoft(黄底)：黄条是"建议看看"，红条是"来电话真的不会接"。
 * 正文直接说卡在哪一步，能修的就地给按钮。
 */
@Composable
private fun CallAnswerBlockedBanner(
    block: com.wangzan101.mika.calls.CallAutoAnswerGate.Block,
    reason: String?,
    enabled: Boolean,
    onReprepare: () -> Unit,
    onStartStandby: () -> Unit,
    onOpenSettings: () -> Unit,
) {
    val ctx = androidx.compose.ui.platform.LocalContext.current
    val scope = androidx.compose.runtime.rememberCoroutineScope()
    Column(
        Modifier.fillMaxWidth().background(MikaTheme.colors.badSoft, RoundedCornerShape(12.dp))
            .padding(14.dp).testTag("call-blocked-banner"),
        verticalArrangement = Arrangement.spacedBy(4.dp),
    ) {
        Text(
            stringResource(R.string.calls_notice_title),
            fontSize = 15.sp, fontWeight = FontWeight.SemiBold, color = MikaTheme.colors.bad,
        )
        Text(
            stringResource(com.wangzan101.mika.calls.CallAutoAnswerGate.messageRes(block)) + (reason?.let { "（$it）" } ?: ""),
            fontSize = 13.sp, color = MikaTheme.colors.ink2,
        )
        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.End) {
            // 每种卡点给**真能修**的动作：
            // 助手没连时 prepare() 只会回"先连助手"，所以要直接走重连；
            // 通知没开只能去系统设置；凭据/音频/伴侣走重新准备。
            val label = if (block == com.wangzan101.mika.calls.CallAutoAnswerGate.Block.STANDBY) R.string.calls_background_start else R.string.calls_notice_fix
            val fix: () -> Unit = when (block) {
                com.wangzan101.mika.calls.CallAutoAnswerGate.Block.HELPER -> {
                    {
                        scope.launch {
                            runCatching {
                                (ctx.applicationContext as com.wangzan101.mika.MikaApp).phone.shellControl.retry()
                            }
                        }
                    }
                }
                com.wangzan101.mika.calls.CallAutoAnswerGate.Block.NOTIFICATIONS -> onOpenSettings
                com.wangzan101.mika.calls.CallAutoAnswerGate.Block.STANDBY -> onStartStandby
                else -> onReprepare
            }
            MikaButton(stringResource(label), { fix() }, enabled = enabled, size = ButtonSize.Small)
        }
    }
}

@Composable
private fun ReArmBanner(reason: String, onReprepare: () -> Unit, enabled: Boolean, shellConnected: Boolean) {
    val ctx = androidx.compose.ui.platform.LocalContext.current
    val usbCommand = remember(shellConnected) {
        runCatching { (ctx.applicationContext as com.wangzan101.mika.MikaApp).phone.shellManager.usbScript.command() }.getOrNull()
    }
    Column(
        Modifier.fillMaxWidth().background(MikaTheme.colors.warnSoft, RoundedCornerShape(12.dp))
            .padding(14.dp).testTag("call-rearm-banner"),
        verticalArrangement = Arrangement.spacedBy(4.dp),
    ) {
        Text(stringResource(R.string.calls_rearm_title), fontSize = 15.sp, fontWeight = FontWeight.SemiBold, color = MikaTheme.colors.warn)
        if (!shellConnected && usbCommand != null) {
            // 挡自动接听的可能不止一条:内置助手没跑、音频没确认、接听范围为空……
            // 以前这一支只讲助手,用户把助手连上后还是接不了,却看不出还差哪一步。先照实说原因。
            Text(
                stringResource(R.string.call_ui_rearm_body_helper, reason),
                fontSize = 13.sp, color = MikaTheme.colors.ink2,
            )
            Text(
                usbCommand,
                Modifier.fillMaxWidth().padding(top = 2.dp).testTag("call-usb-command"),
                fontSize = 11.sp, color = MikaTheme.colors.ink3,
                fontFamily = androidx.compose.ui.text.font.FontFamily.Monospace,
            )
            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.End) {
                MikaButton(stringResource(R.string.call_ui_copy_command), {
                    runCatching {
                        ctx.getSystemService(android.content.ClipboardManager::class.java)
                            ?.setPrimaryClip(android.content.ClipData.newPlainText("ACS helper", usbCommand))
                    }
                }, enabled = enabled, size = ButtonSize.Small)
            }
        } else {
            Text(
                stringResource(R.string.call_ui_rearm_body_repair, reason),
                fontSize = 13.sp, color = MikaTheme.colors.ink2,
            )
            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.End) {
                MikaButton(stringResource(R.string.call_ui_reprepare), { onReprepare() }, enabled = enabled, size = ButtonSize.Small, modifier = Modifier.align(Alignment.CenterVertically))
            }
        }
    }
}

private fun readinessSummary(config: CallConfig, ready: Boolean): Int = when {
    !config.enabled -> R.string.calls_disabled
    !ready -> R.string.calls_needs_setup
    !config.audioVerified -> R.string.calls_device_ready_to_test
    else -> R.string.calls_ready
}

@Composable
private fun autoAnswerSummary(config: CallConfig, state: CallRuntimeState): String = when (state.autoAnswerStage) {
    CallAutoAnswerStage.OFF -> stringResource(when {
        !config.enabled -> R.string.calls_system_default
        !state.manualReady -> R.string.calls_needs_setup
        else -> R.string.calls_auto_off
    })
    CallAutoAnswerStage.BLOCKED -> state.autoAnswerBlockedReason ?: stringResource(R.string.calls_needs_setup)
    CallAutoAnswerStage.STANDBY -> stringResource(R.string.calls_auto_standby, config.autoAnswerDelaySeconds)
    CallAutoAnswerStage.BUSY -> stringResource(R.string.calls_auto_busy)
    CallAutoAnswerStage.PAUSED -> {
        val until = config.autoAnswerPausedUntilMs
        if (until == null) stringResource(R.string.calls_auto_paused)
        else {
            val locale = LocalContext.current.resources.configuration.locales[0]
            val formatter = remember(locale) { DateFormat.getTimeInstance(DateFormat.SHORT, locale) }
            stringResource(R.string.calls_auto_paused_until, formatter.format(Date(until)))
        }
    }
    CallAutoAnswerStage.COUNTDOWN, CallAutoAnswerStage.PREPARING, CallAutoAnswerStage.ANSWERING ->
        stringResource(R.string.calls_answer_pending)
}

@Composable
private fun rulesSummary(config: CallConfig): String = when (config.preset) {
    CallPreset.ALL -> stringResource(R.string.calls_preset_all_note)
    CallPreset.LIST -> if (config.allowedIncomingNumbers.isEmpty()) stringResource(R.string.calls_allowlist_empty)
    else stringResource(R.string.calls_list_count, config.allowedIncomingNumbers.size)
    // 智能接听:按来源开关直接说清楚「谁归 AI、谁归你」,和规则页顶部那句摘要同一套说法
    CallPreset.SMART -> {
        val ai = mutableListOf<String>()
        val me = mutableListOf<String>()
        fun put(on: Boolean, label: String) { if (on) ai += label else me += label }
        put(config.answerContacts, stringResource(R.string.calls_source_contacts))
        put(config.answerStrangers, stringResource(R.string.calls_source_strangers))
        put(config.answerHidden, stringResource(R.string.calls_source_hidden))
        put(config.answerRepeat, stringResource(R.string.calls_source_repeat))
        put(config.answerInternational, stringResource(R.string.calls_source_international))
        put(config.answerInstitution, stringResource(R.string.calls_source_institution))
        val separator = stringResource(R.string.call_ui_list_separator)
        listOfNotNull(
            ai.takeIf { it.isNotEmpty() }?.let { stringResource(R.string.calls_summary_ai, it.joinToString(separator)) },
            me.takeIf { it.isNotEmpty() }?.let { stringResource(R.string.calls_summary_me, it.joinToString(separator)) },
        ).joinToString(stringResource(R.string.call_ui_clause_separator))
    }
}

@Composable
internal fun CallFoldRow(
    icon: androidx.compose.ui.graphics.vector.ImageVector, title: String, expanded: Boolean,
    testTag: String, subtitle: String? = null, onClick: () -> Unit,
) {
    val expansion = stringResource(if (expanded) R.string.calls_collapse else R.string.calls_expand)
    Row(
        Modifier.fillMaxWidth().testTag(testTag).clickable(role = Role.Button, onClick = onClick)
            .semantics { stateDescription = expansion }.heightIn(min = 52.dp).padding(horizontal = 16.dp, vertical = 10.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(14.dp),
    ) {
        IconTile(icon)
        Column(Modifier.weight(1f)) {
            Text(title, style = MaterialTheme.typography.bodyLarge)
            subtitle?.let { Text(it, style = MaterialTheme.typography.bodySmall, color = MikaTheme.colors.ink3) }
        }
        CallExpandIcon(expanded)
    }
}

@Composable
internal fun CallExpandIcon(expanded: Boolean) {
    Icon(
        MikaIcons.Chevron, null, Modifier.size(16.dp).rotate(if (expanded) -90f else 90f), tint = MikaTheme.colors.ink3,
    )
}

@Composable
internal fun CallPrimaryButton(text: String, enabled: Boolean, onClick: () -> Unit, modifier: Modifier = Modifier) {
    Button(
        onClick = onClick, enabled = enabled, modifier = modifier.fillMaxWidth().heightIn(min = 48.dp),
        shape = MikaShapes.Button,
        colors = ButtonDefaults.buttonColors(containerColor = MikaTheme.colors.accent, contentColor = MikaTheme.colors.onAccent),
    ) { Text(text) }
}

@Composable
internal fun directionLabel(direction: CallDirection): String = stringResource(
    if (direction == CallDirection.INCOMING) R.string.calls_direction_in else R.string.calls_direction_out,
)

@Composable
private fun phaseLabel(phase: CallPhase): String = stringResource(when (phase) {
    CallPhase.DIALING -> R.string.calls_dialing
    CallPhase.RINGING -> R.string.calls_ringing
    CallPhase.CONNECTING -> R.string.calls_connecting
    CallPhase.ACTIVE -> R.string.calls_connected
    CallPhase.HOLDING -> R.string.calls_holding
    CallPhase.DISCONNECTING -> R.string.calls_disconnecting
    CallPhase.UNKNOWN -> R.string.calls_system_active
    CallPhase.IDLE -> R.string.calls_no_current
})

@Composable
private fun CallCredentialsDialog(runtime: CallRuntime, onDismiss: () -> Unit, onResult: (String) -> Unit) {
    var legacy by remember { mutableStateOf(false) }
    // Sensitive fields never enter saved instance state.
    var key by remember { mutableStateOf("") }
    var appId by remember { mutableStateOf("") }
    var error by remember { mutableStateOf(false) }
    var busy by remember { mutableStateOf(false) }
    val scope = rememberCoroutineScope()
    val saved = stringResource(R.string.calls_key_saved)
    AlertDialog(
        onDismissRequest = { if (!busy) onDismiss() },
        title = { Text(stringResource(R.string.calls_credentials)) },
        text = {
            Column(Modifier.heightIn(max = 420.dp).verticalScroll(rememberScrollState()),
                verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Text(stringResource(R.string.calls_credentials_note))
                Row(
                    Modifier.fillMaxWidth()
                        .toggleable(legacy, enabled = !busy, role = Role.Checkbox) { legacy = it; key = ""; appId = ""; error = false }
                        .heightIn(min = 48.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(12.dp),
                ) {
                    Checkbox(legacy, onCheckedChange = null, enabled = !busy)
                    Text(stringResource(R.string.calls_legacy_credentials))
                }
                if (legacy) OutlinedTextField(
                    appId, { appId = it; error = false }, modifier = Modifier.fillMaxWidth(),
                    label = { Text("App ID") }, singleLine = true, enabled = !busy,
                )
                OutlinedTextField(
                    key, { key = it; error = false }, modifier = Modifier.fillMaxWidth(),
                    label = { Text(if (legacy) "Access Key" else "API Key") },
                    visualTransformation = PasswordVisualTransformation(),
                    keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Password),
                    singleLine = true, enabled = !busy,
                )
                if (error) Text(stringResource(R.string.calls_action_failed), color = MaterialTheme.colorScheme.error)
            }
        },
        confirmButton = {
            TextButton(enabled = !busy && key.isNotBlank() && (!legacy || appId.isNotBlank()), onClick = {
                busy = true
                scope.launch {
                    try {
                        withContext(Dispatchers.IO) {
                            runtime.settings.saveCredentials(if (legacy) appId else "", if (legacy) key else "", if (legacy) "" else key)
                        }
                        key = ""; appId = ""
                        onResult(saved)
                        onDismiss()
                    } catch (e: CancellationException) { throw e }
                    catch (_: Exception) { error = true }
                    finally { busy = false }
                }
            }) { Text(stringResource(R.string.calls_save)) }
        },
        dismissButton = { TextButton(onClick = onDismiss, enabled = !busy) { Text(stringResource(R.string.calls_cancel)) } },
    )
}

@Composable
private fun CallProfileDialog(config: CallConfig, onDismiss: () -> Unit, onSave: suspend (CallConfig) -> Boolean) {
    var greeting by rememberSaveable { mutableStateOf(config.greeting) }
    var prompt by rememberSaveable { mutableStateOf(config.systemPrompt) }
    var seconds by rememberSaveable { mutableStateOf(config.maxCallSeconds.toString()) }
    var speaker by rememberSaveable { mutableStateOf(config.speaker) }
    var mode by rememberSaveable { mutableStateOf(config.audioMode) }
    var busy by remember { mutableStateOf(false) }
    var error by remember { mutableStateOf(false) }
    val scope = rememberCoroutineScope()
    val duration = seconds.toIntOrNull()?.takeIf { it in 15..CallPolicy.MAX_SECONDS }
    val allowedVoice = canEditCallSpeaker(speaker, config.speaker)
    AlertDialog(
        onDismissRequest = { if (!busy) onDismiss() },
        title = { Text(stringResource(R.string.calls_profile)) },
        text = {
            Column(Modifier.heightIn(max = 440.dp).verticalScroll(rememberScrollState()),
                verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Text(stringResource(R.string.calls_greeting), style = MaterialTheme.typography.titleSmall)
                OutlinedTextField(greeting, { greeting = it }, modifier = Modifier.fillMaxWidth(),
                    label = { Text(stringResource(R.string.calls_greeting)) }, maxLines = 3, enabled = !busy,
                    supportingText = { Text(stringResource(R.string.calls_greeting_hint)) })
                HorizontalDivider()
                Text(stringResource(R.string.calls_profile), style = MaterialTheme.typography.titleSmall)
                OutlinedTextField(prompt, { prompt = it }, modifier = Modifier.fillMaxWidth(),
                    label = { Text(stringResource(R.string.calls_instructions)) }, maxLines = 5, enabled = !busy)
                OutlinedTextField(seconds, { seconds = it.filter(Char::isDigit).take(3) }, modifier = Modifier.fillMaxWidth(),
                    label = { Text(stringResource(R.string.calls_duration)) }, singleLine = true, enabled = !busy,
                    keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number))
                OutlinedTextField(speaker, { speaker = it; error = false }, modifier = Modifier.fillMaxWidth(),
                    label = { Text(stringResource(R.string.calls_speaker)) }, singleLine = true, enabled = !busy,
                    isError = !allowedVoice, supportingText = { Text(stringResource(R.string.calls_speaker_edit_note)) })
                Text(stringResource(R.string.calls_audio_route))
                CallAudioMode.entries.forEachIndexed { i, option ->
                    RadioRow(
                        stringResource(if (option == CallAudioMode.DIRECT) R.string.calls_audio_direct else R.string.calls_audio_redirect),
                        selected = mode == option, onClick = { mode = option }, first = i == 0, enabled = !busy,
                    )
                }
                if (error) Text(stringResource(R.string.calls_action_failed), color = MaterialTheme.colorScheme.error)
            }
        },
        confirmButton = {
            TextButton(enabled = duration != null && allowedVoice && !busy, onClick = {
                val maxSeconds = duration ?: return@TextButton
                busy = true
                scope.launch {
                    try {
                        if (onSave(config.copy(greeting = greeting, systemPrompt = prompt, speaker = speaker,
                                audioMode = mode, maxCallSeconds = maxSeconds))) onDismiss() else error = true
                    } finally { busy = false }
                }
            }) { Text(stringResource(R.string.calls_save)) }
        },
        dismissButton = { TextButton(onClick = onDismiss, enabled = !busy) { Text(stringResource(R.string.calls_cancel)) } },
    )
}

private fun canEditCallSpeaker(candidate: String, current: String): Boolean {
    val speaker = candidate.trim()
    return !speaker.startsWith("S_", ignoreCase = true) || speaker == current
}

internal fun parseCallNumberList(input: String): Set<String>? {
    val entries = callNumberEntries(input).map { CallPolicy.incomingNumber(it) ?: return null }
    // 明显不完整的号码(比如通讯录里的 +86181)直接拦下,别让半截号码进名单
    if (entries.any(CallPolicy::isIncompleteNumber)) return null
    return entries.toSet().takeIf { it.size <= CallPolicy.MAX_ALLOWED_NUMBERS }
}

/** 名单里那些「明显不完整」的号码,给弹窗提示用。 */
internal fun incompleteCallNumbers(input: String): List<String> =
    callNumberEntries(input).filter { entry ->
        val number = CallPolicy.incomingNumber(entry)
        // 解析不出来(半截号码)或位数太少,都算「明显不完整」
        number == null || CallPolicy.isIncompleteNumber(number)
    }

private fun callNumberEntries(input: String): List<String> =
    input.split(',', '，', '،', ';', '；', '\n').map(String::trim).filter(String::isNotEmpty)

@Composable
private fun CallBypassDialog(existing: Set<String>, onDismiss: () -> Unit, onSave: suspend (Set<String>) -> Boolean) {
    var numbers by rememberSaveable { mutableStateOf(existing.sorted().joinToString("\n")) }
    var busy by remember { mutableStateOf(false) }
    var error by remember { mutableStateOf(false) }
    val scope = rememberCoroutineScope()
    val normalized = parseCallNumberList(numbers)
    AlertDialog(
        onDismissRequest = { if (!busy) onDismiss() },
        title = { Text(stringResource(R.string.calls_bypass_title)) },
        text = {
            Column(Modifier.heightIn(max = 420.dp).verticalScroll(rememberScrollState()),
                verticalArrangement = Arrangement.spacedBy(10.dp)) {
                Text(stringResource(R.string.calls_bypass_note))
                OutlinedTextField(
                    numbers, { numbers = it; error = false },
                    label = { Text(stringResource(R.string.calls_number)) },
                    modifier = Modifier.fillMaxWidth().testTag("call-bypass-numbers"),
                    supportingText = { Text(if (normalized != null) stringResource(R.string.calls_allowlist_hint)
                        else stringResource(R.string.calls_allowlist_invalid, CallPolicy.MAX_ALLOWED_NUMBERS)) },
                    textStyle = TextStyle(textDirection = TextDirection.Ltr),
                    isError = normalized == null, minLines = 2, maxLines = 6, enabled = !busy,
                )
                if (error) Text(stringResource(R.string.calls_action_failed), color = MaterialTheme.colorScheme.error)
            }
        },
        confirmButton = {
            TextButton(enabled = !busy && normalized != null, onClick = {
                val next = normalized ?: return@TextButton
                busy = true
                scope.launch {
                    try {
                        if (onSave(next)) onDismiss() else error = true
                    } finally { busy = false }
                }
            }) { Text(stringResource(R.string.calls_save)) }
        },
        dismissButton = { TextButton(onClick = onDismiss, enabled = !busy) { Text(stringResource(R.string.calls_cancel)) } },
    )
}

@Composable
private fun CallTodayCard(history: List<CallRecord>, onHistory: () -> Unit) {
    val start = remember { java.util.Calendar.getInstance().apply {
        set(java.util.Calendar.HOUR_OF_DAY, 0); set(java.util.Calendar.MINUTE, 0)
        set(java.util.Calendar.SECOND, 0); set(java.util.Calendar.MILLISECOND, 0)
    }.timeInMillis }
    val incoming = history.filter { it.direction == CallDirection.INCOMING && it.startedAtMs >= start }
    val byAi = incoming.count { it.result.contains(AUTO_ANSWER_MARK) }
    val toYou = incoming.size - byAi
    val c = MikaTheme.colors
    // 紧凑版:整块比原来矮约四成,数字和说明挤在同一行,「查看记录」并入标题行
    Column(Modifier.fillMaxWidth().background(c.surface, RoundedCornerShape(14.dp)).padding(horizontal = 12.dp, vertical = 10.dp)) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Text(stringResource(R.string.calls_today_label), fontSize = 11.sp, color = c.ink3, modifier = Modifier.weight(1f))
            Text(
                stringResource(R.string.calls_today_view),
                fontSize = 11.sp, color = c.accent,
                modifier = Modifier
                    .clickable(role = Role.Button) { onHistory() }
                    .padding(horizontal = 2.dp, vertical = 2.dp)
                    .testTag("call-today-history"),
            )
        }
        if (byAi == 0 && incoming.isEmpty()) {
            Text(stringResource(R.string.calls_today_empty_title), fontSize = 13.sp, color = c.ink,
                fontWeight = FontWeight.Medium, modifier = Modifier.padding(top = 2.dp))
        } else {
            Row(verticalAlignment = Alignment.Bottom, modifier = Modifier.padding(top = 1.dp)) {
                Text(byAi.toString(), fontSize = 22.sp, fontWeight = FontWeight.Bold, color = c.ink)
                Text(stringResource(R.string.calls_today_ai_note), fontSize = 12.sp, color = c.ink,
                    modifier = Modifier.padding(start = 6.dp, bottom = 3.dp))
            }
            Row(Modifier.padding(top = 6.dp), horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                TodayChip(stringResource(R.string.calls_today_chip_ai, byAi))
                TodayChip(stringResource(R.string.calls_today_chip_you, toYou))
                TodayChip(stringResource(R.string.calls_today_chip_total, incoming.size))
            }
        }
    }
}

@Composable
private fun TodayChip(text: String) {
    Box(Modifier.background(MikaTheme.colors.fill, RoundedCornerShape(20.dp)).padding(horizontal = 8.dp, vertical = 3.dp)) {
        Text(text, fontSize = 11.sp, color = MikaTheme.colors.ink2)
    }
}

/** 通话记录里标记「这通是 AI 自动接的」的那段文字,统计时按它算。 */
private const val AUTO_ANSWER_MARK = "自动接听"

/** 「响铃 N 秒 · 改」:点开三档,逐秒微调去规则页的滑杆。 */
@Composable
private fun RingDelayChip(seconds: Int, onDelay: (Int) -> Unit) {
    var open by remember { mutableStateOf(false) }
    val choices = listOf(3 to R.string.calls_ring_chip_now, 5 to R.string.calls_ring_chip_two, 10 to R.string.calls_ring_later2)
    Box {
        Box(
            Modifier.background(MikaTheme.colors.fill, RoundedCornerShape(20.dp))
                .clickable { open = true }.padding(horizontal = 14.dp, vertical = 8.dp)
                .testTag("call-ring-chip"),
        ) { Text(stringResource(R.string.calls_ring_chip, seconds), fontSize = 14.sp, color = MikaTheme.colors.ink) }
        DropdownMenu(expanded = open, onDismissRequest = { open = false }) {
            choices.forEach { (value, label) ->
                DropdownMenuItem(text = { Text(stringResource(label)) }, onClick = {
                    open = false
                    if (value != seconds) onDelay(value)
                })
            }
        }
    }
}

/** 例外层的一行:这些人我自己接 / 这些人必须 AI 接。 */
@Composable
private fun ExceptionRow(title: String, note: String, tag: String, onClick: () -> Unit) {
    Row(
        Modifier.fillMaxWidth().clickable(onClick = onClick).heightIn(min = 56.dp)
            .padding(horizontal = 16.dp, vertical = 10.dp).testTag(tag),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Column(Modifier.weight(1f)) {
            Text(title, fontSize = 15.sp, color = MikaTheme.colors.ink)
            Text(note, fontSize = 13.sp, color = MikaTheme.colors.ink3)
        }
        Icon(MikaIcons.Chevron, null, tint = MikaTheme.colors.ink3, modifier = Modifier.size(18.dp))
    }
}

/** 例外行副标题:有名字就列名字(最多三个),否则按数量说。 */
@Composable
private fun exceptionNote(context: android.content.Context, numbers: Set<String>, countRes: Int): String {
    val names = remember(numbers) { ContactsList.namesFor(context, numbers).take(3) }
    return if (names.isEmpty()) stringResource(countRes, numbers.size)
    else names.joinToString(stringResource(R.string.call_ui_list_separator)) + if (numbers.size > names.size) "…" else ""
}

/** 通话卡上的「这通电话是谁」:通讯录名字 / 机构号 / 隐藏 / 国际 / 陌生。 */
@Composable
private fun callerLabel(context: android.content.Context, number: String?): String {
    if (number == null) return stringResource(R.string.calls_caller_hidden)
    val name = remember(number) { ContactsList.nameFor(context, number) }
    val kind = when {
        CallPolicy.isInstitutionNumber(number) -> stringResource(R.string.calls_caller_institution)
        number.trim().startsWith("+") -> stringResource(R.string.calls_caller_international)
        name != null -> stringResource(R.string.calls_caller_contact)
        else -> stringResource(R.string.calls_caller_stranger)
    }
    return if (name != null) "$kind · $name" else "$kind · $number"
}








// 运行与稳定:助手在线 / 开机自启 / 后台保活,一键自检并修复。
@Composable
private fun RuntimeHealthSection() {
    val ctx = LocalContext.current
    val scope = rememberCoroutineScope()
    var summary by remember { mutableStateOf(tr(R.string.call_ui_checking)) }
    var busy by remember { mutableStateOf(false) }

    suspend fun refresh() {
        summary = withContext(Dispatchers.IO) {
            val helper = com.wangzan101.mika.cap.phone.PhoneServices.of(ctx).shellControl.restart
            val helperText = when (helper) {
                com.wangzan101.mika.core.shell.HelperRestart.Wireless -> tr(R.string.call_ui_helper_wireless)
                com.wangzan101.mika.core.shell.HelperRestart.UsbCommand -> tr(R.string.call_ui_helper_usb)
                com.wangzan101.mika.core.shell.HelperRestart.None -> tr(R.string.call_ui_helper_not_ready)
            }
            val boot = runCatching {
                ctx.packageManager.getComponentEnabledSetting(
                    android.content.ComponentName(ctx, com.wangzan101.mika.setup.BootRestoreReceiver::class.java),
                ) != android.content.pm.PackageManager.COMPONENT_ENABLED_STATE_DISABLED
            }.getOrDefault(false)
            val power = ctx.getSystemService(android.os.PowerManager::class.java)
                ?.isIgnoringBatteryOptimizations(ctx.packageName) == true
            val heal = com.wangzan101.mika.cap.phone.setup.HealStats.read(ctx)
            val healText = if (heal.count == 0) tr(R.string.call_ui_heal_count, heal.count)
            else tr(R.string.call_ui_heal_count, heal.count) + " · " + tr(
                R.string.call_ui_heal_last,
                java.text.DateFormat.getTimeInstance(java.text.DateFormat.SHORT)
                    .format(java.util.Date(heal.lastAt ?: 0L)) + "(" + (heal.lastSource ?: "-") + ")",
            )
            helperText + " · " + tr(R.string.call_ui_strict_tier) +
                " · " + tr(R.string.call_ui_boot_autostart) +
                (if (boot) tr(R.string.call_ui_state_on) else tr(R.string.call_ui_state_off)) +
                " · " + tr(R.string.call_ui_background_keepalive) +
                (if (power) tr(R.string.call_ui_state_allowed) else tr(R.string.call_ui_state_not_allowed)) +
                " · " + healText
        }
    }

    LaunchedEffect(Unit) { refresh() }

    Row(
        Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 14.dp),
        horizontalArrangement = Arrangement.spacedBy(12.dp), verticalAlignment = Alignment.CenterVertically,
    ) {
        IconTile(MikaIcons.Shield, TileTone.Neutral)
        Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(3.dp)) {
            Text(stringResource(R.string.call_ui_runtime_health), style = MaterialTheme.typography.titleMedium)
            Text(summary, style = MaterialTheme.typography.bodySmall, color = MikaTheme.colors.ink3)
        }
    }
    HorizontalDivider()
    ListRow(
        MikaIcons.Gear, stringResource(R.string.call_ui_health_fix_title),
        if (busy) stringResource(R.string.call_ui_healing) else stringResource(R.string.call_ui_health_fix_sub),
        onClick = {
            if (!busy) {
                busy = true
                scope.launch {
                    runCatching {
                        ctx.packageManager.setComponentEnabledSetting(
                            android.content.ComponentName(ctx, com.wangzan101.mika.setup.BootRestoreReceiver::class.java),
                            android.content.pm.PackageManager.COMPONENT_ENABLED_STATE_ENABLED,
                            android.content.pm.PackageManager.DONT_KILL_APP,
                        )
                    }
                    runCatching {
                        val pm = ctx.getSystemService(android.os.PowerManager::class.java)
                        if (pm?.isIgnoringBatteryOptimizations(ctx.packageName) != true) {
                            ctx.startActivity(
                                android.content.Intent(
                                    android.provider.Settings.ACTION_REQUEST_IGNORE_BATTERY_OPTIMIZATIONS,
                                    android.net.Uri.parse("package:" + ctx.packageName),
                                ).addFlags(android.content.Intent.FLAG_ACTIVITY_NEW_TASK),
                            )
                        }
                    }
                    // 华为 HarmonyOS 4.x：把 App 加到「应用启动管理」白名单，减少后台被冻结。
                    if (android.os.Build.MANUFACTURER.equals("HUAWEI", ignoreCase = true)) {
                        runCatching {
                            ctx.startActivity(
                                android.content.Intent().setComponent(
                                    android.content.ComponentName(
                                        "com.huawei.systemmanager",
                                        "com.huawei.systemmanager.startupmgr.ui.StartupNormalAppListActivity",
                                    ),
                                ).addFlags(android.content.Intent.FLAG_ACTIVITY_NEW_TASK),
                            )
                        }
                    }
                    runCatching {
                        val services = com.wangzan101.mika.cap.phone.PhoneServices.of(ctx)
                        if (services.shellControl.restart != com.wangzan101.mika.core.shell.HelperRestart.None) {
                            withContext(Dispatchers.IO) { services.recovery.restoreAfterBoot() }
                        }
                    }
                    runCatching { com.wangzan101.mika.cap.phone.setup.HealStats.record(ctx, "manual") }
                    busy = false
                    refresh()
                }
            }
        },
    ) { RowChevron() }
}
