package com.wangzan101.mika.ui

import com.wangzan101.mika.voice.InterpretDuplex
import com.wangzan101.mika.R
import androidx.compose.ui.res.stringResource
import android.Manifest
import android.content.pm.PackageManager
import android.os.Bundle
import android.view.WindowManager
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.rotate
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.core.content.ContextCompat
import com.wangzan101.mika.ui.components.ButtonKind
import com.wangzan101.mika.ui.components.MikaButton
import com.wangzan101.mika.ui.theme.MikaTheme
import com.wangzan101.mika.ui.theme.animationsOff
import com.wangzan101.mika.ui.theme.appearanceDark
import com.wangzan101.mika.ui.theme.systemBarsFor
import com.wangzan101.mika.voice.InterpretConfig
import com.wangzan101.mika.voice.InterpretRuntime

/**
 * 面对面同传对话板。
 *
 * ## 为什么是stringResource(R.string.lb_tagline)
 *
 * 两个人坐对面，手机平放桌上：**上半屏 180° 旋转给对方看**，下半屏自己看。
 * 这比stringResource(R.string.lb_sub)自然得多，也不需要对方解锁你的手机。
 *
 * ## 谁在说
 *
 * 只有两种方向，手动切：
 * - 「让对方说」→ 服务端把人话翻成**我的语言**（中文），我读屏幕；
 * - 「我来应答」→ 翻成**对方的语言**，对方读上半屏（也能听语音）。
 *
 * 为什么不做自动轮次：服务端 VAD 只能判"有人说话"，判不出"是谁在说"。
 * 自动切方向需要一个说话人分离模型，那是另一个量级的事情；手动一个按钮反而不会出错。
 */
class LiveTranslateBoardActivity : ComponentActivity() {

    private var pendingStart = false

    private val askMic = registerForActivityResult(ActivityResultContracts.RequestPermission()) {
        // 用户不给权限就没什么可做的：留在界面上，状态卡会说明原因
        if (it) open()
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        window.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)

        val granted = ContextCompat.checkSelfPermission(this, Manifest.permission.RECORD_AUDIO) ==
            PackageManager.PERMISSION_GRANTED
        if (granted) open() else askMic.launch(Manifest.permission.RECORD_AUDIO)

        setContent {
            val dark = appearanceDark()
            LaunchedEffect(dark) { systemBarsFor(dark) }
            MikaTheme(dark = dark, reduceMotion = animationsOff(this)) {
                val st by InterpretRuntime.state.collectAsState()
                BoardScreen(
                    st = st,
                    onSwitchToThem = { InterpretRuntime.setTarget(InterpretConfig.targetLang(this)) },
                    onSwitchToMe = { InterpretRuntime.setTarget(InterpretRuntime.MY_LANG) },
                    onToggleAudio = {
                        InterpretConfig.putWithAudio(this, !InterpretConfig.withAudio(this))
                        // 音频模态是会话建立时定的，改它必须重开一条会话
                        InterpretRuntime.reopen()
                    },
                    onStop = { finish() },
                )
            }
        }
    }

    private fun open() {
        if (pendingStart) return
        pendingStart = true
        InterpretRuntime.start(
            this,
            InterpretConfig.targetLang(this),
            InterpretConfig.withAudio(this),
        ).let { err ->
            if (err.isNotEmpty()) {
                android.widget.Toast.makeText(this, err, android.widget.Toast.LENGTH_LONG).show()
            }
        }
    }

    override fun onDestroy() {
        super.onDestroy()
        if (isFinishing) InterpretRuntime.stop()
    }
}

@Composable
private fun BoardScreen(
    st: InterpretRuntime.State,
    onSwitchToThem: () -> Unit,
    onSwitchToMe: () -> Unit,
    onToggleAudio: () -> Unit,
    onStop: () -> Unit,
) {
    val ctx = LocalContext.current
    val toTheirLanguage = st.targetLang != InterpretRuntime.MY_LANG
    val audioOn = InterpretConfig.withAudio(ctx)

    Column(
        Modifier
            .fillMaxSize()
            .background(MikaTheme.colors.bg)
            .statusBarsPadding()
            .navigationBarsPadding(),
    ) {
        // 上半屏：对方看。整块 180° 旋转，字才是正的。
        Box(
            Modifier.weight(1f).fillMaxWidth().padding(horizontal = 20.dp),
            contentAlignment = Alignment.Center,
        ) {
            Box(Modifier.rotate(180f), contentAlignment = Alignment.Center) {
                LazyColumn(
                    state = rememberLazyListState(),
                    modifier = Modifier.fillMaxWidth(),
                    verticalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    items(st.segments.takeLast(6)) { seg ->
                        Text(
                            if (toTheirLanguage) seg.target else seg.source,
                            color = MikaTheme.colors.ink,
                            fontSize = 26.sp,
                            fontWeight = FontWeight.SemiBold,
                            textAlign = TextAlign.Center,
                            modifier = Modifier.fillMaxWidth(),
                        )
                    }
                    if (st.segments.isEmpty() && st.partialTarget.isBlank()) {
                        item {
                            Text(
                                stringResource(R.string.lb_speak_prompt),
                                color = MikaTheme.colors.ink3,
                                fontSize = 20.sp,
                                textAlign = TextAlign.Center,
                                modifier = Modifier.fillMaxWidth(),
                            )
                        }
                    }
                    if (st.partialSource.isNotBlank() || st.partialTarget.isNotBlank()) {
                        item {
                            Text(
                                if (toTheirLanguage) st.partialTarget else st.partialSource,
                                color = MikaTheme.colors.ink3,
                                fontSize = 22.sp,
                                textAlign = TextAlign.Center,
                                modifier = Modifier.fillMaxWidth(),
                            )
                        }
                    }
                }
            }
        }

        StatusStrip(st)

        // 下半屏：自己看
        Column(Modifier.weight(1f).fillMaxWidth().padding(horizontal = 20.dp)) {
            Spacer(Modifier.height(10.dp))
            if (st.segments.isEmpty() && st.partialTarget.isBlank()) {
                Text(
                    stringResource(R.string.lb_hold_hint),
                    color = MikaTheme.colors.ink3,
                    fontSize = 15.sp,
                )
            } else {
                val last = st.segments.lastOrNull()
                // 只有真的出现过两个以上说话人才标——单人说话时标"说话人 1"是噪音
                val speakers = st.segments.mapNotNull { it.speaker }.distinct()
                if (speakers.size > 1 && last?.speaker != null) {
                    Text(
                        stringResource(R.string.lb_speaker_n, last.speaker ?: 0),
                        color = MikaTheme.colors.ink3,
                        fontSize = 12.sp,
                        fontWeight = FontWeight.Medium,
                    )
                    Spacer(Modifier.height(2.dp))
                }
                Text(
                    if (toTheirLanguage) last?.source.orEmpty() else last?.source.orEmpty(),
                    color = MikaTheme.colors.ink3,
                    fontSize = 14.sp,
                    maxLines = 2,
                )
                Spacer(Modifier.height(6.dp))
                Text(
                    if (toTheirLanguage) st.partialTarget.ifBlank { last?.target.orEmpty() }
                    else st.partialTarget.ifBlank { last?.target.orEmpty() },
                    color = MikaTheme.colors.ink,
                    fontSize = 24.sp,
                    fontWeight = FontWeight.SemiBold,
                )
            }
        }

        Row(
            Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 6.dp),
            horizontalArrangement = Arrangement.spacedBy(10.dp),
        ) {
            MikaButton(
                text = if (toTheirLanguage) stringResource(R.string.lb_switch_to_them) else stringResource(R.string.lb_switch_to_me),
                onClick = { if (toTheirLanguage) onSwitchToMe() else onSwitchToThem() },
                kind = ButtonKind.Primary,
                modifier = Modifier.weight(1f),
            )
        }
        Row(
            Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 4.dp),
            horizontalArrangement = Arrangement.spacedBy(10.dp),
        ) {
            MikaButton(
                text = if (audioOn) stringResource(R.string.lb_voice_on) else stringResource(R.string.lb_voice_off),
                onClick = onToggleAudio,
                kind = ButtonKind.Tonal,
                modifier = Modifier.weight(1f),
            )
            MikaButton(
                text = stringResource(R.string.lt_end),
                onClick = onStop,
                kind = ButtonKind.Tonal,
                modifier = Modifier.weight(1f),
            )
        }
        Spacer(Modifier.height(10.dp))
    }
}

/** 中间那条状态：现在在听还是在播报，加一根电平条。 */
@Composable
private fun StatusStrip(st: InterpretRuntime.State) {
    val label = when {
        // 全双工下播报期间照常收音，说"暂停收音"就是骗人
        st.speaking && !InterpretDuplex.on -> stringResource(R.string.lb_gate)
        st.speaking -> stringResource(R.string.lb_speaking_duplex)
        st.phase == "listening" -> stringResource(R.string.lb_listening)
        st.phase == "connecting" -> stringResource(R.string.lb_connecting)
        st.phase == "reconnecting" -> stringResource(R.string.lb_reconnecting, st.detail)
        st.phase == "failed" -> st.detail.ifBlank { stringResource(R.string.lb_disconnected) }
        else -> stringResource(R.string.lb_idle)
    }
    Column(Modifier.fillMaxWidth().padding(horizontal = 20.dp)) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Box(
                Modifier
                    .width(8.dp)
                    .height(8.dp)
                    .clip(RoundedCornerShape(4.dp))
                    .background(
                        when {
                            st.speaking -> Color(0xFFFFA000)
                            st.phase == "failed" -> Color(0xFFE53935)
                            st.phase == "listening" -> Color(0xFF43A047)
                            else -> MikaTheme.colors.ink3
                        },
                    ),
            )
            Spacer(Modifier.width(8.dp))
            Text(label, color = MikaTheme.colors.ink3, fontSize = 13.sp)
            Spacer(Modifier.width(10.dp))
            // 翻成什么语言必须写在脸上：选错语言是这一版最容易犯的错（选完即时生效，没有"保存"）
            Text(
                "· " + if (st.targetLang == InterpretRuntime.MY_LANG) "翻成中文"
                else stringResource(R.string.lb_into, "") + (com.wangzan101.mika.voice.InterpretLangs.of(st.targetLang)?.native
                    ?: st.targetLang),
                color = MikaTheme.colors.ink3,
                fontSize = 13.sp,
            )
        }
        Spacer(Modifier.height(6.dp))
        Box(
            Modifier
                .fillMaxWidth()
                .height(2.dp)
                .clip(RoundedCornerShape(1.dp))
                .background(MikaTheme.colors.fill),
        ) {
            Box(
                Modifier
                    .fillMaxWidth(st.level.coerceIn(0f, 1f) * 0.999f + 0.001f)
                    .height(2.dp)
                    .background(if (st.level >= 0.99f) Color(0xFF43A047) else MikaTheme.colors.accent),
            )
        }
    }
}
