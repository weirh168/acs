package com.wangzan101.mika.settings

import android.content.Context
import android.content.Intent
import android.provider.Settings
import android.view.accessibility.AccessibilityNodeInfo
import com.wangzan101.mika.cap.phone.a11y.ScreenAccessibility
import kotlinx.coroutines.delay

/**
 * 跳到某个通知类别。
 *
 * 荣耀(以及不少国产 ROM)不认 `ACTION_CHANNEL_NOTIFICATION_SETTINGS` 里的通道 id,
 * 只会打开「通知管理 › 类别列表」,用户还得自己找那一项。
 *
 * 所以这里做两步:先照常发深链,再在我们自己的无障碍服务里找到同名的类别行点进去,
 * 真正落到「这一类通知」的开关页。找不到就停在上一步,不会乱点别的行。
 */
object ChannelSettingsJump {
    /** 系统设置页所属的包:只要前台是它,就认为我们还停在系统页面上。 */
    private val SYSTEM_PACKAGES = listOf(
        "com.hihonor.systemmanager",
        "com.huawei.systemmanager",
        "com.android.settings",
    )

    /**
     * @param channelId 通知通道 id,用于深链
     * @param title 类别在系统列表里显示的名字(和建通道时用的一致)
     * @return true 表示已经点了类别行,false 表示只到了列表页
     */
    suspend fun open(context: Context, channelId: String, title: String): Boolean {
        val channelPage = Intent(Settings.ACTION_CHANNEL_NOTIFICATION_SETTINGS)
            .putExtra(Settings.EXTRA_APP_PACKAGE, context.packageName)
            .putExtra(Settings.EXTRA_CHANNEL_ID, channelId)
            .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        runCatching { context.startActivity(channelPage) }
        // 等系统页渲染出来再找行,太快会扫空
        repeat(10) {
            delay(250)
            val row = findRow(title)
            if (row != null) {
                val target = clickable(row) ?: row
                if (runCatching { target.performAction(AccessibilityNodeInfo.ACTION_CLICK) }.getOrDefault(false)) {
                    return true
                }
            }
        }
        return false
    }

    private fun findRow(title: String): AccessibilityNodeInfo? {
        val svc = ScreenAccessibility.instance.value ?: return null
        for (window in svc.windows) {
            val root = runCatching { window.root }.getOrNull() ?: continue
            val pkg = root.packageName?.toString().orEmpty()
            if (SYSTEM_PACKAGES.none { pkg == it }) continue
            findText(root, title)?.let { return it }
        }
        return null
    }

    private fun findText(node: AccessibilityNodeInfo, title: String): AccessibilityNodeInfo? {
        val label = (node.text?.toString() ?: node.contentDescription?.toString()).orEmpty().trim()
        if (label == title) return node
        for (i in 0 until node.childCount) {
            val child = runCatching { node.getChild(i) }.getOrNull() ?: continue
            findText(child, title)?.let { return it }
        }
        return null
    }

    private fun clickable(start: AccessibilityNodeInfo): AccessibilityNodeInfo? {
        var n: AccessibilityNodeInfo? = start
        var depth = 0
        while (n != null && depth < 6) {
            if (n.isClickable) return n
            n = n.parent
            depth++
        }
        return null
    }
}
