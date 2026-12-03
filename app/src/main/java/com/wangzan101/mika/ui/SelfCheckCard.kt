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
import androidx.compose.ui.unit.dp
import com.wangzan101.mika.cap.phone.a11y.ScreenAccessibility
import com.wangzan101.mika.settings.AccessibilityState
import com.wangzan101.mika.settings.SystemStatus
import com.wangzan101.mika.task.TriggerRuntime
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
        add(Check(a11yOk, "无障碍已连接", "无障碍没连上：代接和手机操作都用不了", onOpenPhoneOps))
        add(Check(notifyOk, "通知能弹出", "通知不弹横幅：「需要你处理」这类提醒会被埋掉", onOpenNotifications))
        add(Check(plansOk, "已排 $enabledPlans 条提醒", "还没有定时任务：明早不会有人叫你", onOpenPlans))
        if (!status.wifiAvailable) {
            add(
                Check(
                    a11yOk,
                    "没有 Wi-Fi：手机操作改用主屏",
                    "没有 Wi-Fi，且无障碍没连上：这时手机操作不可用",
                    onOpenPhoneOps,
                ),
            )
        }
        // 静音/震动时才报警:提醒的音量再大也可能被系统按住。
        // 没开「允许打扰」不算故障(多数手机默认如此),等真静音了再说。
        if (status.silentMode) {
            add(
                Check(
                    false,
                    "",
                    "手机在静音/震动：提醒可能不响，去把「提醒播报」设为允许打扰",
                    onOpenNotifications,
                ),
            )
        }
        add(Check(modelOk, mainModel?.let { "主模型：$it" } ?: "没有主模型", "还没配主模型：AI 没法对话和跑任务", onOpenModels))
        // 无 Wi-Fi 时手机操作退回主屏:这不是故障,但要让用户知道还能用
        if (wechatBound) {
            add(Check(!wechatPaused, "微信代接已开", "微信代接暂停中：来电只会通知你", onOpenWechat))
        }
    }
    val failing = checks.filter { !it.ok }
    val headline = if (failing.isEmpty()) "一切就绪，今天能正常提醒" else "${failing.size} 项需要处理：" + failing.first().bad

    GroupCard {
        Column(
            Modifier.fillMaxWidth().padding(horizontal = 14.dp, vertical = 12.dp),
            verticalArrangement = Arrangement.spacedBy(2.dp),
        ) {
            Text(
                "自检",
                style = MaterialTheme.typography.labelLarge,
                color = MikaTheme.colors.ink3,
            )
            Text(
                headline,
                style = MaterialTheme.typography.bodyMedium,
                color = if (failing.isEmpty()) MikaTheme.colors.ok else MikaTheme.colors.warn,
            )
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
