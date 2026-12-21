package com.wangzan101.mika.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Icon
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import com.wangzan101.mika.R
import com.wangzan101.mika.ui.theme.MikaIcons
import com.wangzan101.mika.ui.theme.MikaTheme

/**
 * 输入框下面那条三栏导航:新对话 / 技能 / 我的。
 *
 * 为什么放这儿:用户明确要求把「新对话、技能、我的」摆到输入框底下(像常用聊天 App 那样),
 * 「设置/通话设置/定时任务/管理员/文件/关于 ACS/退出」这类低频入口收进「我的」,不再占侧栏。
 *
 * 这条栏由 MainActivity 传下来,ChatScreen 只负责把它排在 Composer 下面,
 * 所以输入栏变高(键盘弹起)时它会跟着往上走;键盘弹起时整条收起,把高度让给输入框。
 */
@Composable
fun ChatBottomNav(
    onNew: () -> Unit,
    onSkills: () -> Unit,
    onMine: () -> Unit,
    modifier: Modifier = Modifier,
    active: NavTab = NavTab.Chat,
) {
    val c = MikaTheme.colors
    Row(
        modifier
            .fillMaxWidth()
            .background(c.surface)
            .navigationBarsPadding()
            .padding(vertical = 3.dp),
        horizontalArrangement = Arrangement.SpaceEvenly,
        verticalAlignment = Alignment.CenterVertically,
    ) {
        NavTabButton(MikaIcons.Edit, stringResource(R.string.sweep_ui_nav_new_chat), active == NavTab.Chat, onNew)
        NavTabButton(MikaIcons.Spark, stringResource(R.string.sweep_ui_nav_skills), active == NavTab.Skills, onSkills)
        NavTabButton(MikaIcons.Person, stringResource(R.string.sweep_ui_nav_mine), active == NavTab.Mine, onMine)
    }
}

/** 现在停在哪一栏;对话页本身算「新对话」这一栏。 */
enum class NavTab { Chat, Skills, Mine }

@Composable
private fun NavTabButton(
    icon: ImageVector,
    label: String,
    selected: Boolean,
    onClick: () -> Unit,
) {
    val c = MikaTheme.colors
    val tint = if (selected) c.ink else c.ink3
    Column(
        Modifier
            .clickable(role = Role.Button, onClick = onClick)
            .padding(horizontal = 16.dp, vertical = 1.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.spacedBy(0.dp),
    ) {
        Icon(icon, contentDescription = label, tint = tint, modifier = Modifier.size(19.dp).alpha(if (selected) 1f else 0.85f))
        Text(label, color = tint, fontSize = 10.sp, lineHeight = 12.sp)
    }
}

/**
 * 「我的」:低频入口统一收在这里。
 *
 * 分三组,中间用细线隔开,读起来不糊成一片:
 *   常用(设置 / 通话设置 / 定时任务)、管理(管理员 / 文件 / 关于 ACS)、退出。
 */
@Composable
fun MineSheet(
    onSettings: () -> Unit,
    onAdmin: (() -> Unit)?,
    onFiles: () -> Unit,
    onAbout: () -> Unit,
    onCalls: () -> Unit = {},
    onPlans: () -> Unit = {},
    onQuit: () -> Unit = {},
    onDismiss: () -> Unit,
) {
    val c = MikaTheme.colors
    Dialog(onDismissRequest = onDismiss, properties = DialogProperties(usePlatformDefaultWidth = false)) {
        Surface(
            Modifier.fillMaxWidth().padding(horizontal = 20.dp).navigationBarsPadding(),
            shape = RoundedCornerShape(22.dp),
            color = c.surface,
        ) {
            Column(Modifier.padding(vertical = 8.dp)) {
                Text(
                    stringResource(R.string.sweep_ui_nav_mine),
                    Modifier.padding(start = 20.dp, top = 12.dp, bottom = 6.dp),
                    fontSize = 17.sp,
                    color = c.ink,
                )
                MineRow(MikaIcons.Gear, stringResource(R.string.sweep_ui_mine_settings), c.ink, onDismiss, onSettings)
                MineRow(MikaIcons.Phone, stringResource(R.string.sweep_ui_mine_call_settings), c.ink, onDismiss, onCalls)
                MineRow(MikaIcons.Clock, stringResource(R.string.sweep_ui_mine_scheduled), c.ink, onDismiss, onPlans)
                MineDivider()
                if (onAdmin != null) MineRow(MikaIcons.Key, stringResource(R.string.sweep_ui_mine_admin), c.ink, onDismiss, onAdmin)
                MineRow(MikaIcons.Paperclip, stringResource(R.string.sweep_ui_mine_files), c.ink, onDismiss, onFiles)
                MineRow(MikaIcons.Info, stringResource(R.string.sweep_ui_mine_about), c.ink, onDismiss, onAbout)
                MineDivider()
                MineRow(MikaIcons.Power, stringResource(R.string.sweep_ui_mine_quit), c.warn, onDismiss, onQuit)
                Spacer(Modifier.height(6.dp))
            }
        }
    }
}

@Composable
private fun MineDivider() {
    val c = MikaTheme.colors
    Row(Modifier.fillMaxWidth().padding(start = 20.dp, end = 20.dp, top = 4.dp, bottom = 4.dp)) {
        Spacer(Modifier.fillMaxWidth().height(0.5.dp).background(c.hair))
    }
}

@Composable
private fun MineRow(
    icon: ImageVector,
    label: String,
    color: androidx.compose.ui.graphics.Color,
    onDismiss: () -> Unit,
    onClick: () -> Unit,
) {
    val c = MikaTheme.colors
    Row(
        Modifier
            .fillMaxWidth()
            .clickable(role = Role.Button) { onDismiss(); onClick() }
            .padding(horizontal = 20.dp, vertical = 10.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Icon(icon, contentDescription = null, tint = if (color == c.warn) c.warn else c.ink2, modifier = Modifier.size(19.dp))
        Spacer(Modifier.width(14.dp))
        Text(label, color = color, fontSize = 15.sp)
    }
}
