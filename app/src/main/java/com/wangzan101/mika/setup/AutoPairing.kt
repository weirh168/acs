package com.wangzan101.mika.setup

import android.content.Context
import android.content.Intent
import android.graphics.Path
import android.view.Display
import android.view.accessibility.AccessibilityNodeInfo
import com.wangzan101.mika.MikaApp
import com.wangzan101.mika.cap.phone.a11y.ScreenAccessibility
import com.wangzan101.mika.cap.phone.setup.DeveloperSettings
import com.wangzan101.mika.cap.phone.a11y.SystemPickers
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch

/**
 * ACS-1 的一键无线调试：打开无线调试页，由无障碍点开“使用配对码配对设备”，
 * 配对码由既有 PairingCodeReader 自动读取并提交；不需要用户手动输入。
 */
object AutoPairing {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
    private val clickTexts = setOf(
        "无线调试", "使用配对码配对设备", "允许", "始终允许", "确定", "完成",
        "Allow", "Pair device with pairing code", "OK",
    )

    fun start(context: Context) {
        val app = context.applicationContext as? MikaApp ?: return
        runCatching { app.phone.pairing.begin() }
        runCatching { DeveloperSettings.turnOnWirelessDebugging(app.contentResolver) }
        val page = DeveloperSettings.wirelessDebuggingPage().firstOrNull()
        if (page != null) {
            runCatching {
                context.startActivity(page.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
            }
        }
        val settingsPackage = runCatching { SystemPickers.settingsPackage(context.packageManager) }.getOrNull()
        val allowedPackages = setOfNotNull(
            settingsPackage,
            "com.android.settings",
            "com.android.permissioncontroller",
            "com.google.android.permissioncontroller",
            "com.hihonor.systemmanager",
        )
        scope.launch {
            repeat(180) { tick ->
                delay(500)
                if (app.phone.hub.shell.value != null) return@launch
                val service = ScreenAccessibility.instance.value ?: return@repeat
                val root = service.rootInActiveWindow ?: return@repeat
                if (root.packageName?.toString() !in allowedPackages) return@repeat
                val clicked = click(root, 0)
                if (!clicked && tick % 3 == 0) {
                    val path = Path().apply { moveTo(540f, 1900f); lineTo(540f, 1100f) }
                    runCatching { service.gesture(Display.DEFAULT_DISPLAY, path, 300) }
                }
            }
        }
    }

    private fun click(node: AccessibilityNodeInfo, depth: Int): Boolean {
        if (depth > 12) return false
        val text = node.text?.toString()?.trim().orEmpty()
        if (text in clickTexts && node.isEnabled) {
            var target: AccessibilityNodeInfo? = node
            repeat(5) {
                val t = target ?: return@repeat
                if (t.isClickable && t.isEnabled &&
                    t.performAction(AccessibilityNodeInfo.ACTION_CLICK)) return true
                target = t.parent
            }
            if (node.performAction(AccessibilityNodeInfo.ACTION_CLICK)) return true
        }
        for (i in 0 until node.childCount) {
            val child = node.getChild(i) ?: continue
            if (click(child, depth + 1)) return true
        }
        return false
    }
}
