package com.wangzan101.mika.ui

import com.wangzan101.mika.R
import androidx.compose.ui.res.stringResource
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.draw.clip
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import com.wangzan101.mika.ui.components.ButtonKind
import com.wangzan101.mika.ui.components.FooterNote
import com.wangzan101.mika.ui.components.GroupCard
import com.wangzan101.mika.ui.components.GroupLabel
import com.wangzan101.mika.ui.components.InputRow
import com.wangzan101.mika.ui.components.MikaButton
import com.wangzan101.mika.ui.components.MikaSwitch
import com.wangzan101.mika.ui.components.SelectChip
import com.wangzan101.mika.ui.components.StateCard
import com.wangzan101.mika.ui.components.SubPage
import com.wangzan101.mika.ui.components.TileTone
import com.wangzan101.mika.ui.theme.MikaTheme
import com.wangzan101.mika.ui.theme.MikaType
import com.wangzan101.mika.voice.InterpretConfig
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.ui.text.style.TextAlign
import com.wangzan101.mika.ui.components.ButtonSize
import com.wangzan101.mika.ui.components.MikaDialog
import com.wangzan101.mika.ui.components.RadioRow
import com.wangzan101.mika.ui.components.RowChevron
import com.wangzan101.mika.ui.components.SearchField
import com.wangzan101.mika.voice.InterpretLangs
import com.wangzan101.mika.voice.InterpretOverlay
import com.wangzan101.mika.voice.InterpretRuntime
import com.wangzan101.mika.ui.theme.MikaIcons

/**
 * 语音同传设置页。
 *
 * 三件事：填 Key、选对方语言、决定要不要外放译文语音。
 * 下面那个按钮直接进对话板——面对面用时从头到尾只碰这一页一次。
 */
@Composable
fun LiveTranslateSettingsScreen(onBack: () -> Unit) {
    val ctx = LocalContext.current
    var key by remember { mutableStateOf(InterpretConfig.apiKey(ctx)) }
    var lang by remember { mutableStateOf(InterpretConfig.targetLang(ctx)) }
    var audio by remember { mutableStateOf(InterpretConfig.withAudio(ctx)) }
    // 界面语言：中文时语言名后面带中文名，其它语言只给本地写法
    val zhUi = androidx.compose.ui.platform.LocalConfiguration.current.locales[0].language == "zh"
    // 直接跟引擎的状态走：以前用 remember 存一份副本，长按锁定后页面还以为没开
    var duplex by remember { mutableStateOf(InterpretConfig.fullDuplex(ctx)) }
    val overlayOn by InterpretOverlay.shown.collectAsState()
    val overlayLocked by InterpretOverlay.locked.collectAsState()
    val live by InterpretRuntime.state.collectAsState()
    var recordCount by remember { mutableStateOf(0) }
    // 当前这轮有段落就算当前，否则算上一次留下的
    recordCount = live.segments.size.takeIf { it > 0 } ?: InterpretRuntime.lastTranscriptCount()
    var pickerOpen by remember { mutableStateOf(false) }
    var langQuery by remember { mutableStateOf("") }
    var pickerForSource by remember { mutableStateOf(false) }
    var sourceLang by remember { mutableStateOf(InterpretConfig.sourceLang(ctx)) }
    var hotwords by remember { mutableStateOf(InterpretConfig.hotwords(ctx)) }
    var voiceMode by remember { mutableStateOf(InterpretConfig.voiceMode(ctx)) }
    var voiceName by remember { mutableStateOf(InterpretConfig.voiceName(ctx)) }
    var engineSheet by remember { mutableStateOf(false) }
    var voiceSheet by remember { mutableStateOf(false) }
    val st by InterpretRuntime.state.collectAsState()
    val running = InterpretRuntime.isRunning()

    SubPage(title = stringResource(R.string.lt_title), onBack = onBack) {
        StateCard(
            icon = MikaIcons.Mic,
            title = when {
                running && st.phase == "listening" -> stringResource(R.string.lt_state_running)
                running && st.phase == "reconnecting" -> stringResource(R.string.lt_state_reconnecting)
                running -> "连接中…"
                st.phase == "failed" -> st.detail.ifBlank { stringResource(R.string.lt_state_failed) }
                else -> if (key.isBlank()) stringResource(R.string.lt_state_nokey) else stringResource(R.string.lt_state_ready)
            },
            subtitle = if (key.isBlank()) stringResource(R.string.lt_hint_nokey) else stringResource(R.string.lt_hint_ready, InterpretLangs.of(lang)?.let { InterpretLangs.label(it, zhUi) } ?: lang),
            tone = when {
                st.phase == "failed" -> TileTone.Bad
                key.isBlank() -> TileTone.Warn
                else -> TileTone.Ok
            },
        )

        Spacer(Modifier.height(18.dp))
        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(10.dp)) {
            MikaButton(
                text = if (running) stringResource(R.string.lt_back_to_board) else stringResource(R.string.lt_open_board),
                onClick = {
                    InterpretConfig.putApiKey(ctx, key)
                    InterpretConfig.putTargetLang(ctx, lang)
                    InterpretConfig.putWithAudio(ctx, audio)
                    ctx.startActivity(
                        android.content.Intent(ctx, LiveTranslateBoardActivity::class.java),
                    )
                },
                kind = ButtonKind.Primary,
                modifier = Modifier.weight(1f),
            )
            if (running) {
                MikaButton(
                    text = stringResource(R.string.lt_end),
                    onClick = { InterpretRuntime.stop() },
                    kind = ButtonKind.Tonal,
                    modifier = Modifier.width(96.dp),
                )
            }
        }
        Spacer(Modifier.height(8.dp))
        MikaButton(
            text = if (overlayOn) stringResource(R.string.lt_overlay_on) else stringResource(R.string.lt_overlay_off),
            onClick = {
                if (overlayOn) {
                    InterpretRuntime.stopOverlayMode()
                } else {
                    InterpretConfig.putApiKey(ctx, key)
                    val err = InterpretRuntime.startOverlayMode(ctx)
                    if (err.isEmpty()) {
                        val e2 = InterpretOverlay.show()
                        if (e2.isNotEmpty()) {
                            InterpretRuntime.stopOverlayMode()
                            android.widget.Toast.makeText(ctx, e2, android.widget.Toast.LENGTH_LONG).show()
                        }
                    } else {
                        android.widget.Toast.makeText(ctx, err, android.widget.Toast.LENGTH_LONG).show()
                    }
                }
                // 状态由 InterpretOverlay.shown 推过来，这里不用手工同步
            },
            kind = ButtonKind.Tonal,
            modifier = Modifier.fillMaxWidth(),
        )

        GroupLabel(stringResource(R.string.lt_their_lang))
        GroupCard {
            val cur = InterpretLangs.of(lang)
            Row(
                Modifier.fillMaxWidth().clickable(role = androidx.compose.ui.semantics.Role.Button) { langQuery = ""; pickerOpen = true }
                    .padding(horizontal = 14.dp, vertical = 13.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Column(Modifier.weight(1f)) {
                    Text(
                        cur?.let { InterpretLangs.label(it, zhUi) } ?: lang,
                        style = MikaType.Body,
                        color = MikaTheme.colors.ink,
                    )
                    Spacer(Modifier.height(2.dp))
                    Text(
                        if (cur?.voiced != false) stringResource(R.string.lt_voiced_count, InterpretLangs.ALL.count { it.voiced }) else stringResource(R.string.lt_text_only_lang),
                        style = MikaType.Hint,
                        color = MikaTheme.colors.ink3,
                    )
                }
                RowChevron()
            }
        }
        FooterNote(stringResource(R.string.lt_lang_footer))
        GroupLabel(stringResource(R.string.lt_hotwords))
        GroupCard {
            Column(Modifier.fillMaxWidth().padding(14.dp)) {
                Text(
                    stringResource(R.string.lt_hotwords_hint),
                    style = MikaType.Hint,
                    color = MikaTheme.colors.ink3,
                )
                Spacer(Modifier.height(8.dp))
                androidx.compose.foundation.text.BasicTextField(
                    value = hotwords,
                    onValueChange = {
                        hotwords = it
                        InterpretConfig.putHotwords(ctx, it)
                    },
                    textStyle = MikaType.Body.copy(color = MikaTheme.colors.ink),
                    minLines = 3,
                    modifier = Modifier.fillMaxWidth()
                        .clip(androidx.compose.foundation.shape.RoundedCornerShape(12.dp))
                        .background(MikaTheme.colors.fill)
                        .padding(12.dp),
                    decorationBox = { inner ->
                        if (hotwords.isEmpty()) {
                            Text(
                                stringResource(R.string.lt_hotwords_placeholder),
                                style = MikaType.Body,
                                color = MikaTheme.colors.ink3,
                            )
                        }
                        inner()
                    },
                )
            }
        }

        GroupLabel(stringResource(R.string.lt_source_lang))
        GroupCard {
            Row(
                Modifier.fillMaxWidth()
                    .clickable(role = androidx.compose.ui.semantics.Role.Button) { pickerForSource = true; langQuery = "" }
                    .padding(horizontal = 14.dp, vertical = 13.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Column(Modifier.weight(1f)) {
                    Text(
                        if (sourceLang.isBlank()) stringResource(R.string.lt_auto_detect)
                        else InterpretLangs.of(sourceLang)?.let { InterpretLangs.label(it, zhUi) } ?: sourceLang,
                        style = MikaType.Body,
                        color = MikaTheme.colors.ink,
                    )
                    Spacer(Modifier.height(2.dp))
                    Text(
                        stringResource(R.string.lt_source_hint),
                        style = MikaType.Hint,
                        color = MikaTheme.colors.ink3,
                    )
                }
                RowChevron()
            }
        }

        GroupLabel(stringResource(R.string.lt_audio))
        GroupCard {
            Row(
                Modifier.fillMaxWidth().padding(horizontal = 14.dp, vertical = 12.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Column(Modifier.weight(1f)) {
                    Text(stringResource(R.string.lt_voice_out), style = MikaType.Body, color = MikaTheme.colors.ink)
                    Spacer(Modifier.height(3.dp))
                    Text(
                        stringResource(R.string.lt_voice_out_hint),
                        style = MikaType.Hint,
                        color = MikaTheme.colors.ink3,
                    )
                }
                Spacer(Modifier.width(12.dp))
                MikaSwitch(
                    checked = audio,
                    onCheckedChange = {
                        audio = it
                        InterpretConfig.putWithAudio(ctx, it)
                    },
                )
            }
        }
        GroupCard {
            Row(
                Modifier.fillMaxWidth().padding(horizontal = 14.dp, vertical = 12.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Column(Modifier.weight(1f)) {
                    Text(stringResource(R.string.lt_duplex), style = MikaType.Body, color = MikaTheme.colors.ink)
                    Spacer(Modifier.height(3.dp))
                    Text(
                        stringResource(R.string.lt_duplex_hint),
                        style = MikaType.Hint,
                        color = MikaTheme.colors.ink3,
                    )
                }
                Spacer(Modifier.width(12.dp))
                MikaSwitch(
                    checked = duplex,
                    onCheckedChange = {
                        duplex = it
                        InterpretConfig.putFullDuplex(ctx, it)
                        // 通道是在建会话时定的，改它要重开一条
                        InterpretRuntime.reopen()
                    },
                )
            }
        }
        GroupCard {
            Row(
                Modifier.fillMaxWidth()
                    .clickable(role = androidx.compose.ui.semantics.Role.Button) { engineSheet = true }
                    .padding(horizontal = 14.dp, vertical = 13.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Column(Modifier.weight(1f)) {
                    Text(stringResource(R.string.lt_voice_source), style = MikaType.Body, color = MikaTheme.colors.ink)
                    Spacer(Modifier.height(2.dp))
                    Text(
                        if (voiceMode == InterpretConfig.VOICE_COSY) stringResource(R.string.lt_voice_cosy)
                        else stringResource(R.string.lt_voice_native),
                        style = MikaType.Hint,
                        color = MikaTheme.colors.ink3,
                    )
                }
                RowChevron()
            }
            if (voiceMode == InterpretConfig.VOICE_COSY) {
                Row(
                    Modifier.fillMaxWidth()
                        .clickable(role = androidx.compose.ui.semantics.Role.Button) { voiceSheet = true }
                        .padding(horizontal = 14.dp, vertical = 13.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Column(Modifier.weight(1f)) {
                        Text(stringResource(R.string.lt_dialect_voice), style = MikaType.Body, color = MikaTheme.colors.ink)
                        Spacer(Modifier.height(2.dp))
                        Text(
                            com.wangzan101.mika.voice.DialectVoice.KNOWN
                                .firstOrNull { it.first == voiceName }?.second ?: voiceName,
                            style = MikaType.Hint,
                            color = MikaTheme.colors.ink3,
                        )
                    }
                    RowChevron()
                }
            }
        }
        if (voiceMode == InterpretConfig.VOICE_COSY) {
            Spacer(Modifier.height(10.dp))
            var preview by remember { mutableStateOf<com.wangzan101.mika.voice.DialectVoice?>(null) }
            val previewText = stringResource(R.string.lt_preview_text)
            MikaButton(
                stringResource(R.string.lt_preview),
                {
                    // 选音色靠耳朵：先用当前音色念一句固定的话
                    val v = preview ?: com.wangzan101.mika.voice.DialectVoice(
                        apiKey = { InterpretConfig.apiKey(ctx) },
                        voice = { InterpretConfig.voiceName(ctx) },
                    ).also { preview = it }
                    v.speak(previewText)
                },
                modifier = Modifier.fillMaxWidth(),
                kind = ButtonKind.Tonal,
            )
            Spacer(Modifier.height(8.dp))
            FooterNote(stringResource(R.string.lt_cosy_note))
        }

        FooterNote(stringResource(R.string.lt_speaker_hint))

        Spacer(Modifier.height(6.dp))
        Text(
            stringResource(R.string.lt_overlay_hint),
            style = MikaType.Hint,
            color = MikaTheme.colors.ink3,
            modifier = Modifier.padding(horizontal = 4.dp),
        )
        // 对话记录：先说话，回头再整理。记录自动在跑，这里只管"整不整理、清不清空"
        if (recordCount > 0) {
            Spacer(Modifier.height(10.dp))
            GroupCard {
                Column(Modifier.fillMaxWidth().padding(horizontal = 14.dp, vertical = 13.dp)) {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Text(
                            stringResource(R.string.lt_record_title),
                            style = MikaType.Body,
                            color = MikaTheme.colors.ink,
                            modifier = Modifier.weight(1f),
                        )
                        Text(
                            stringResource(R.string.lt_record_count, recordCount),
                            style = MikaType.Hint,
                            color = MikaTheme.colors.ink3,
                        )
                    }
                    Spacer(Modifier.height(2.dp))
                    Text(
                        stringResource(R.string.lt_record_hint),
                        style = MikaType.Hint,
                        color = MikaTheme.colors.ink3,
                    )
                    Spacer(Modifier.height(10.dp))
                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        MikaButton(
                            text = stringResource(R.string.lt_record_make),
                            onClick = {
                                val prompt = InterpretRuntime.docPrompt()
                                if (prompt.isNotBlank()) {
                                    InterpretRuntime.putPendingPrompt(prompt)
                                    ctx.startActivity(
                                        android.content.Intent(ctx, com.wangzan101.mika.ui.MainActivity::class.java),
                                    )
                                }
                            },
                            kind = ButtonKind.Primary,
                            size = ButtonSize.Small,
                        )
                        MikaButton(
                            text = stringResource(R.string.lt_record_clear),
                            onClick = {
                                InterpretRuntime.clearTranscript()
                                recordCount = 0
                            },
                            kind = ButtonKind.Text,
                            size = ButtonSize.Small,
                        )
                    }
                }
            }
        }

        if (overlayOn) {
            Spacer(Modifier.height(10.dp))
            GroupCard {
                Row(
                    Modifier.fillMaxWidth()
                        .clickable(role = androidx.compose.ui.semantics.Role.Button) {
                            InterpretOverlay.toggleLock()
                        }
                        .padding(horizontal = 14.dp, vertical = 13.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Column(Modifier.weight(1f)) {
                        Text(stringResource(R.string.lt_overlay_lock), style = MikaType.Body, color = MikaTheme.colors.ink)
                        Spacer(Modifier.height(2.dp))
                        Text(
                            stringResource(R.string.lt_overlay_lock_hint),
                            style = MikaType.Hint,
                            color = MikaTheme.colors.ink3,
                        )
                    }
                    RowChevron()
                }
            }
        }

        Spacer(Modifier.height(10.dp))
        Text(
            stringResource(R.string.lt_usage, InterpretConfig.usageMinutes(ctx).toInt()),
            style = MikaType.Hint,
            color = MikaTheme.colors.ink3,
            modifier = Modifier.padding(horizontal = 4.dp),
        )
        Spacer(Modifier.height(18.dp))
        // 凭据放最底部：日常只是「点开就译」，填 Key 是安装后唯一一次的动作
        GroupLabel(stringResource(R.string.lt_credentials))
        GroupCard {
            if (InterpretConfig.usesBuiltInKey()) {
                Text(
                    stringResource(R.string.lt_key_builtin),
                    modifier = Modifier.padding(14.dp),
                    style = MikaType.Body,
                    color = MikaTheme.colors.ink2,
                )
            } else {
                InputRow(
                    label = "API Key",
                    value = key,
                    onChange = {
                        key = it
                        InterpretConfig.putApiKey(ctx, it)
                    },
                    placeholder = stringResource(R.string.lt_key_placeholder),
                    first = true,
                    secret = true,
                )
            }
        }
        FooterNote(
            stringResource(
                if (InterpretConfig.usesBuiltInKey()) R.string.lt_key_builtin_footer else R.string.lt_key_footer,
            ),
        )
        Spacer(Modifier.height(24.dp))
    }

    if (engineSheet) {
        MikaDialog(
            onDismissRequest = { engineSheet = false },
            title = { Text(stringResource(R.string.lt_voice_source)) },
            text = {
                Column {
                    RadioRow(
                        title = "同传自带",
                        subtitle = "29 种语言，和字幕同步，不额外花钱",
                        selected = voiceMode == InterpretConfig.VOICE_NATIVE,
                        onClick = {
                            voiceMode = InterpretConfig.VOICE_NATIVE
                            InterpretConfig.putVoiceMode(ctx, InterpretConfig.VOICE_NATIVE)
                            engineSheet = false
                        },
                    )
                    RadioRow(
                        title = stringResource(R.string.lt_voice_cosy),
                        subtitle = "四川话、粤语、东北话这类；译文先出字再配音，慢半拍",
                        selected = voiceMode == InterpretConfig.VOICE_COSY,
                        onClick = {
                            voiceMode = InterpretConfig.VOICE_COSY
                            InterpretConfig.putVoiceMode(ctx, InterpretConfig.VOICE_COSY)
                            engineSheet = false
                        },
                    )
                }
            },
            confirmButton = {
                MikaButton("关闭", { engineSheet = false }, kind = ButtonKind.Tonal, size = ButtonSize.Small)
            },
        )
    }

    if (voiceSheet) {
        MikaDialog(
            onDismissRequest = { voiceSheet = false },
            title = { Text(stringResource(R.string.lt_dialect_voice)) },
            text = {
                Column(Modifier.heightIn(max = 420.dp).verticalScroll(rememberScrollState())) {
                    com.wangzan101.mika.voice.DialectVoice.KNOWN.forEach { (id, label) ->
                        RadioRow(
                            title = label,
                            subtitle = id,
                            selected = id == voiceName,
                            onClick = {
                                voiceName = id
                                InterpretConfig.putVoiceName(ctx, id)
                                voiceSheet = false
                            },
                        )
                    }
                    Spacer(Modifier.height(8.dp))
                    Text(
                        "别的音色名可以直接填（以百炼控制台音色列表为准）：",
                        style = MikaType.Hint,
                        color = MikaTheme.colors.ink3,
                    )
                    Spacer(Modifier.height(6.dp))
                    androidx.compose.foundation.text.BasicTextField(
                        value = voiceName,
                        onValueChange = {
                            voiceName = it
                            InterpretConfig.putVoiceName(ctx, it)
                        },
                        textStyle = MikaType.Body.copy(color = MikaTheme.colors.ink),
                        modifier = Modifier.fillMaxWidth()
                            .clip(androidx.compose.foundation.shape.RoundedCornerShape(12.dp))
                            .background(MikaTheme.colors.fill)
                            .padding(12.dp),
                    )
                }
            },
            confirmButton = {
                MikaButton("关闭", { voiceSheet = false }, kind = ButtonKind.Tonal, size = ButtonSize.Small)
            },
        )
    }

    if (pickerOpen) {
        MikaDialog(
            onDismissRequest = { pickerOpen = false },
            title = { Text(stringResource(R.string.lt_their_lang)) },
            text = {
                Column(Modifier.heightIn(max = 460.dp)) {
                    SearchField(langQuery, { langQuery = it }, placeholder = "搜索语言 / Sprache / 语言代码")
                    Spacer(Modifier.height(6.dp))
                    Column(Modifier.verticalScroll(rememberScrollState())) {
                        if (pickerForSource) {
                            RadioRow(
                                title = stringResource(R.string.lt_auto_detect),
                                subtitle = "服务端自己判断对方说什么语言",
                                selected = sourceLang.isBlank(),
                                onClick = {
                                    sourceLang = ""
                                    InterpretConfig.putSourceLang(ctx, "")
                                    pickerForSource = false
                                    pickerOpen = false
                                },
                            )
                        }
                        val list = InterpretLangs.search(langQuery)
                        list.forEach { l ->
                            RadioRow(
                                title = InterpretLangs.label(l, zhUi),
                                subtitle = if (l.voiced) null else "仅文字 · 没有译文语音",
                                selected = l.code == lang,
                                onClick = {
                                    if (pickerForSource) {
                                        sourceLang = l.code
                                        InterpretConfig.putSourceLang(ctx, l.code)
                                        pickerForSource = false
                                        pickerOpen = false
                                        return@RadioRow
                                    }
                                    lang = l.code
                                    InterpretConfig.putTargetLang(ctx, l.code)
                                    // 仅文本的语言开播报也是静音，直接关掉并说清楚
                                    if (!l.voiced) {
                                        audio = false
                                        InterpretConfig.putWithAudio(ctx, false)
                                        android.widget.Toast
                                            .makeText(ctx, "这个语言只有文字，译音播报已关闭", android.widget.Toast.LENGTH_SHORT)
                                            .show()
                                    }
                                    pickerOpen = false
                                },
                                enabled = true,
                            )
                        }
                        if (list.isEmpty()) {
                            Text(
                                "没找到。可以试英文名、本地写法或语言代码（如 vi）。",
                                style = MikaType.Hint,
                                color = MikaTheme.colors.ink3,
                                textAlign = TextAlign.Center,
                                modifier = Modifier.fillMaxWidth().padding(vertical = 16.dp),
                            )
                        }
                    }
                }
            },
            confirmButton = {
                MikaButton("关闭", { pickerOpen = false }, kind = ButtonKind.Tonal, size = ButtonSize.Small)
            },
        )
    }
}

