package com.wangzan101.mika.ui

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import com.wangzan101.mika.R
import com.wangzan101.mika.ui.components.GroupCard
import com.wangzan101.mika.ui.components.GroupLabel
import com.wangzan101.mika.ui.components.InputRow
import com.wangzan101.mika.ui.components.ListRow
import com.wangzan101.mika.ui.components.PageScaffold
import com.wangzan101.mika.ui.components.RadioRow
import com.wangzan101.mika.ui.theme.MikaType
import com.wangzan101.mika.ui.theme.MikaTheme
import com.wangzan101.mika.wechat.GreetingPreset
import com.wangzan101.mika.wechat.WeChatCallPrefs
import com.wangzan101.mika.wechat.WeChatGreetingPresets

/**
 * 设置 › 微信 › 来电代接 › 播报内容。
 *
 * 上面是预设(点一下就用),下面是自定义输入。接起电话后 AI 念的就是这里的内容;
 * 播出方式(轻音/响亮/静音)与「多久后代接」在同一层级的上一页。
 */
@Composable
internal fun WechatGreetingScreen(prefs: WeChatCallPrefs, onBack: () -> Unit) {
    var current by remember { mutableStateOf(prefs.greetingText) }
    var draft by remember { mutableStateOf(prefs.greetingText) }
    var saved by remember { mutableStateOf(false) }
    val matched: GreetingPreset? = WeChatGreetingPresets.match(current)

    fun apply(text: String) {
        prefs.greetingText = text
        current = prefs.greetingText
        draft = current
        saved = true
    }

    PageScaffold(stringResource(R.string.wechat_greeting_title), onBack, Modifier.testTag("wechat-greeting")) {
        GroupLabel(stringResource(R.string.wechat_greeting_current))
        GroupCard {
            ListRow(
                null,
                current,
                first = true,
                detail = matched?.let { stringResource(it.titleRes) } ?: stringResource(R.string.wechat_greeting_custom_tag),
            )
        }

        GroupLabel(stringResource(R.string.wechat_greeting_presets))
        GroupCard {
            WeChatGreetingPresets.ALL.forEachIndexed { i, preset ->
                RadioRow(
                    title = stringResource(preset.titleRes),
                    selected = matched?.id == preset.id,
                    onClick = { apply(preset.text) },
                    subtitle = preset.text,
                    first = i == 0,
                )
            }
        }

        GroupLabel(stringResource(R.string.wechat_greeting_custom))
        GroupCard {
            InputRow(
                label = stringResource(R.string.wechat_greeting_custom_label),
                value = draft,
                onChange = {
                    draft = it
                    saved = false
                },
                placeholder = stringResource(R.string.wechat_greeting_custom_hint),
                first = true,
            )
        }
        Row(
            Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 4.dp),
            horizontalArrangement = Arrangement.End,
            verticalAlignment = Alignment.CenterVertically,
        ) {
            if (saved) {
                Text(
                    stringResource(R.string.wechat_greeting_saved),
                    Modifier.padding(end = 8.dp),
                    style = MikaType.Caption,
                    color = MikaTheme.colors.ink3,
                )
            }
            TextButton(
                onClick = { if (draft.isNotBlank()) apply(draft.trim()) },
                enabled = draft.isNotBlank() && draft.trim() != current,
            ) {
                Text(stringResource(R.string.wechat_greeting_save))
            }
        }
        Column(Modifier.padding(horizontal = 16.dp, vertical = 8.dp)) {
            Text(
                stringResource(R.string.wechat_greeting_footer),
                style = MikaType.Caption,
                color = MikaTheme.colors.ink3,
            )
        }
    }
}
