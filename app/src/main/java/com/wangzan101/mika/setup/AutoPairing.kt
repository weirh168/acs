package com.wangzan101.mika.setup

import android.content.Context
import android.content.Intent
import android.view.accessibility.AccessibilityNodeInfo
import com.wangzan101.mika.MikaApp
import com.wangzan101.mika.cap.phone.a11y.ScreenAccessibility
import com.wangzan101.mika.cap.phone.setup.DeveloperSettings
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
        "使用配对码配对设备", "允许", "始终允许", "确定", "完成",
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
        scope.launch {
            repeat(180) {
                delay(500)
                val service = ScreenAccessibility.instance.value ?: return@repeat
                service.rootInActiveWindow?.let { click(it, 0) }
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
        }
        for (i in 0 until node.childCount) {
            val child = node.getChild(i) ?: continue
            if (click(child, depth + 1)) return true
        }
        return false
    }
}
