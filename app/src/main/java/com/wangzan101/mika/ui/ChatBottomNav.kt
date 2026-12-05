package com.wangzan101.mika.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.wangzan101.mika.ui.theme.MikaIcons
import com.wangzan101.mika.ui.theme.MikaTheme

/**
 * 输入框下面那条三栏导航:新对话 / 技能 / 我的。
 *
 * 为什么放这儿:用户明确要求把「新对话、技能、我的」摆到输入框底下(像常用聊天 App 那样),
 * 「设置/管理员/文件/关于 ACS」这类低频入口收进「我的」,不再占侧栏。
 *
 * 这条栏由 ChatWithDrawer 传下来,ChatScreen 只负责把它排在 Composer 下面,
 * 所以输入栏变高(键盘弹起)时它会跟着往上走,不会被键盘挡住。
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
        NavTabButton(MikaIcons.Edit, "新对话", active == NavTab.Chat, onNew)
        NavTabButton(MikaIcons.Spark, "技能", active == NavTab.Skills, onSkills)
        NavTabButton(MikaIcons.Person, "我的", active == NavTab.Mine, onMine)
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

/** 「我的」里那几项:低频入口,统一收到这里。 */
@Composable
fun MineSheet(
    onSettings: () -> Unit,
    onAdmin: (() -> Unit)?,
    onFiles: () -> Unit,
    onAbout: () -> Unit,
    onDismiss: () -> Unit,
) {
    androidx.compose.material3.AlertDialog(
        onDismissRequest = onDismiss,
        confirmButton = {
            androidx.compose.material3.TextButton(onDismiss) { Text("关闭") }
        },
        title = { Text("我的") },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(2.dp)) {
                MineRow(MikaIcons.Gear, "设置") { onDismiss(); onSettings() }
                if (onAdmin != null) MineRow(MikaIcons.Key, "管理员") { onDismiss(); onAdmin() }
                MineRow(MikaIcons.Paperclip, "文件") { onDismiss(); onFiles() }
                MineRow(MikaIcons.Info, "关于 ACS") { onDismiss(); onAbout() }
            }
        },
    )
}

@Composable
private fun MineRow(icon: ImageVector, label: String, onClick: () -> Unit) {
    val c = MikaTheme.colors
    Row(
        Modifier
            .fillMaxWidth()
            .clickable(role = Role.Button, onClick = onClick)
            .padding(horizontal = 4.dp, vertical = 12.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(14.dp),
    ) {
        Icon(icon, contentDescription = null, tint = c.ink2, modifier = Modifier.size(20.dp))
        Text(label, color = c.ink, fontSize = 15.sp)
    }
}
