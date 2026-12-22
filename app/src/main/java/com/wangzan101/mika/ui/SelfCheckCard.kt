@file:android.annotation.SuppressLint("StateFlowValueCalledInComposition")
package com.wangzan101.mika.ui

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import com.wangzan101.mika.R
import com.wangzan101.mika.cap.phone.a11y.ScreenAccessibility
import com.wangzan101.mika.settings.AccessibilityState
import com.wangzan101.mika.settings.SystemStatus
import com.wangzan101.mika.task.TriggerRuntime
import com.wangzan101.mika.task.ReminderVoice
import com.wangzan101.mika.ui.components.GroupCard
import com.wangzan101.mika.ui.components.ListRow
import com.wangzan101.mika.ui.theme.MikaTheme
import com.wangzan101.mika.wechat.WeChatCallPrefs

/**
 * 自检卡:把「今天到底能不能正常提醒」收成一句人话。
 *
 * 大厂产品开机就告诉你哪项坏了;我们之前的状态散在无障碍、通知通道、计划列表、
 * 模型配置四个地方,用户得自己一项项看。这里只做**便宜**的检查(读系统状态,不跑任务),
 * 每项都能点进对应页面去修。
 */
private data class Check(
    val ok: Boolean,
    /** 通过时显示的话。 */
    val good: String,
    /** 有问题时显示的话,要能照着做。 */
    val bad: String,
    val onOpen: (() -> Unit)? = null,
)

@Composable
fun SelfCheckCard(
    status: SystemStatus,
    mainModel: String?,
    wechatBound: Boolean = false,
onOpenPhoneOps: () -> Unit,
onOpenNotifications: () -> Unit,
onOpenReminderVoice: () -> Unit = onOpenNotifications,
    onOpenModels: () -> Unit,
    onOpenPlans: () -> Unit,
    onOpenWechat: () -> Unit,
) {
    val context = LocalContext.current
    val wechat = remember { WeChatCallPrefs.forContext(context) }
    val plans = remember { runCatching { TriggerRuntime.list(context) }.getOrDefault(emptyList()) }
    val enabledPlans = plans.count { it.enabled }

    val a11yOk = status.accessibility == AccessibilityState.On || ScreenAccessibility.instance.value != null
    val notifyOk = status.notificationsAllowed && !status.attentionLowered
    val plansOk = enabledPlans > 0
    val modelOk = !mainModel.isNullOrBlank()
    val wechatPaused = wechatBound && !wechat.autoAnswer

    val checks = buildList {
        add(Check(a11yOk, stringResource(R.string.sweep_ui_selfcheck_a11y_ok), stringResource(R.string.sweep_ui_selfcheck_a11y_bad), onOpenPhoneOps))
        add(Check(notifyOk, stringResource(R.string.sweep_ui_selfcheck_notify_ok), stringResource(R.string.sweep_ui_selfcheck_notify_bad), onOpenNotifications))
        add(
            Check(
                plansOk,
                stringResource(R.string.sweep_ui_selfcheck_plans_ok, enabledPlans),
                stringResource(R.string.sweep_ui_selfcheck_plans_bad),
                onOpenPlans,
            ),
        )
        if (!status.wifiAvailable) {
            add(
                Check(
                    a11yOk,
                    stringResource(R.string.sweep_ui_selfcheck_no_wifi_ok),
                    stringResource(R.string.sweep_ui_selfcheck_no_wifi_bad),
                    onOpenPhoneOps,
                ),
            )
        }
// 静音/震动且「提醒播报」没有允许打扰时才报警。
// 已经允许打扰后不要再显示黄字；语音播报关闭时也不提示“提醒不响”。
if (status.silentMode && !status.reminderBypassDnd && ReminderVoice.enabled(context)) {
            add(
                Check(
                    false,
                    "",
stringResource(R.string.sweep_ui_selfcheck_silent_bad),
onOpenReminderVoice,
                ),
            )
        }
        add(
            Check(
                modelOk,
                mainModel?.let { stringResource(R.string.sweep_ui_selfcheck_model_ok, it) }
                    ?: stringResource(R.string.sweep_ui_selfcheck_model_none),
                stringResource(R.string.sweep_ui_selfcheck_model_bad),
                onOpenModels,
            ),
        )
        // 无 Wi-Fi 时手机操作退回主屏:这不是故障,但要让用户知道还能用
        if (wechatBound) {
            add(Check(!wechatPaused, stringResource(R.string.sweep_ui_selfcheck_wechat_ok), stringResource(R.string.sweep_ui_selfcheck_wechat_bad), onOpenWechat))
        }
    }
    val failing = checks.filter { !it.ok }
    val headline = if (failing.isEmpty()) stringResource(R.string.sweep_ui_selfcheck_all_good)
        else stringResource(R.string.sweep_ui_selfcheck_need_fix, failing.size, failing.first().bad)
    // 设备画像/能力探测一行:新系统版本上哪一项不满足(页大小/通知/闹钟/悬浮窗/无障碍),自检卡直接可读
    val capabilities = remember {
        runCatching { com.wangzan101.mika.compat.CapabilityProbe.probe(context).summary() }.getOrNull()
    }

    GroupCard {
        Column(
            Modifier.fillMaxWidth().padding(horizontal = 14.dp, vertical = 12.dp),
            verticalArrangement = Arrangement.spacedBy(2.dp),
        ) {
            Text(
                stringResource(R.string.sweep_ui_selfcheck_title),
                style = MaterialTheme.typography.labelLarge,
                color = MikaTheme.colors.ink3,
            )
            Text(
                headline,
                style = MaterialTheme.typography.bodyMedium,
                color = if (failing.isEmpty()) MikaTheme.colors.ok else MikaTheme.colors.warn,
            )
            capabilities?.let {
                Text(
                    it,
                    style = MaterialTheme.typography.labelSmall,
                    color = MikaTheme.colors.ink3,
                )
            }
        }
        checks.forEachIndexed { i, check ->
            ListRow(
                null,
                (if (check.ok) "✓ " else "✗ ") + (if (check.ok) check.good else check.bad),
                null,
                first = i == 0,
                onClick = check.onOpen,
            ) {}
        }
    }
}
