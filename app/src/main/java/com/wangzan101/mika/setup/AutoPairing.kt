package com.wangzan101.mika.setup

import android.content.Context
import android.content.Intent
import android.graphics.Path
import android.net.ConnectivityManager
import android.net.NetworkCapabilities
import android.provider.Settings
import android.os.Build
import android.view.Display
import android.view.accessibility.AccessibilityNodeInfo
import com.wangzan101.mika.MikaApp
import com.wangzan101.mika.cap.phone.a11y.ScreenAccessibility
import com.wangzan101.mika.cap.phone.a11y.SystemPickers
import com.wangzan101.mika.ui.MainActivity
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch

/**
 * ACS-1 的连接入口不再自行模拟滚动/点击系统设置，而是直接打开已经验证过的
 * 「手机操作」引导页；页面里的「去无线调试」按钮沿用既有 Fix.OpenWirelessDebugging
 * 和 PairingCodeReader 配对流程。
 */
object AutoPairing {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
    private var driver: Job? = null
    private val pairLabels = listOf(
        "使用配对码配对设备", "Pair device with pairing code",
        "與裝置配對", "使用配對碼配對裝置",
    )
    private val wirelessLabels = listOf(
        "无线调试", "無線偵錯", "無線デバッグ", "무선 디버깅",
        "Wireless debugging", "Débogage sans fil", "Depuración inalámbrica",
        "Depuração sem fio", "Отладка по Wi-Fi",
        "连接到 WLAN 后启用调试模式",
        "Debug mode when connected to WLAN",
        "Connect to WLAN to enable debugging",
    )
    private val allowLabels = listOf(
        "允许", "始终允许", "確定", "完成",
        "Allow", "OK", "Yes",
    )

    fun wifiConnected(context: Context): Boolean = runCatching {
        val cm = context.getSystemService(ConnectivityManager::class.java)
        val network = cm?.activeNetwork ?: return false
        cm.getNetworkCapabilities(network)?.hasTransport(NetworkCapabilities.TRANSPORT_WIFI) == true
    }.getOrDefault(false)

    fun openWifiSettings(context: Context) {
        context.startActivity(
            Intent(Settings.ACTION_WIFI_SETTINGS).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK),
        )
    }

    fun openPhoneSetup(context: Context) {
        if (!wifiConnected(context)) {
            openWifiSettings(context)
            return
        }
        context.startActivity(
            Intent(context, MainActivity::class.java)
                .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_SINGLE_TOP)
                .putExtra(MainActivity.EXTRA_OPEN_PHONE_SETUP, true)
                .putExtra(MainActivity.EXTRA_AUTO_WIRELESS, true),
        )
    }

    /**
     * 自动无线配对：走已验证的手机操作页/去无线调试入口，打开系统开发者选项后
     * 只做小步慢滚和“无线调试 / 使用配对码配对设备”点击；配对码读取仍交给
     * PairingCodeReader。故意不做大跨度甩动，避免跳过入口。
     */
    fun startAuto(context: Context) {
        if (!wifiConnected(context)) {
            openWifiSettings(context)
            return
        }
        openPhoneSetup(context)
        val app = context.applicationContext as? MikaApp ?: return
        driver?.cancel()
        val dm = context.resources.displayMetrics
        val screenWidth = dm.widthPixels.toFloat()
        val screenHeight = dm.heightPixels.toFloat()
        val settingsPackage = runCatching { SystemPickers.settingsPackage(context.packageManager) }.getOrNull()
        val allowedPackages = setOfNotNull(
            settingsPackage,
            "com.android.settings",
            "com.android.permissioncontroller",
            "com.google.android.permissioncontroller",
            "com.hihonor.systemmanager",
        )
        driver = scope.launch {
            delay(2_000)
            android.util.Log.i("MikaAutoPair", "driver start")
            repeat(140) { tick ->
                delay(500)
                if (app.phone.hub.shell.value != null) return@launch
                val service = ScreenAccessibility.instance.value ?: return@repeat
                // 通知横幅、系统弹窗会抢走 active window；从全部窗口里找设置页。
                val windows = service.windowsOn(Display.DEFAULT_DISPLAY)
                val roots = windows.mapNotNull { runCatching { it.root }.getOrNull() }
                    .filter { it.packageName?.toString() in allowedPackages }
                val target = roots.firstNotNullOfOrNull { findTarget(it) }
                    ?: service.rootInActiveWindow?.takeIf { it.packageName?.toString() in allowedPackages }
                        ?.let { findTarget(it) }
                if (tick % 10 == 0) {
                    android.util.Log.i(
                        "MikaAutoPair",
                        "tick=$tick windows=${windows.size} roots=${roots.size} " +
                            "pkgs=${windows.map { runCatching { it.root?.packageName?.toString() }.getOrNull() }} " +
                            "target=${target?.text}",
                    )
                }
                if (target != null) {
                    android.util.Log.i("MikaAutoPair", "tap " + target.text + " @" + tick)
                    var p: AccessibilityNodeInfo? = target
                    repeat(3) {
                        val t = p ?: return@repeat
                        if (t.performAction(AccessibilityNodeInfo.ACTION_CLICK)) return@repeat
                        p = t.parent
                    }
                    tap(service, target)
                } else if (tick in 0..30 && tick % 2 == 0) {
                    val path = Path().apply {
                        moveTo(screenWidth / 2f, screenHeight * 0.72f)
                        lineTo(screenWidth / 2f, screenHeight * 0.63f)
                    }
                    runCatching { service.gesture(Display.DEFAULT_DISPLAY, path, 700) }
                } else if ((tick == 32 || tick == 52) &&
                    Build.MANUFACTURER.lowercase() in setOf("honor", "huawei")
                ) {
                    // 部分 MagicOS 的开发者选项把节点藏在不可见层级里：滚到固定位置后
                    // 用坐标点“无线调试”行；之后无线调试页的配对入口仍由文本点击完成。
                    tapAt(service, screenWidth / 2f, screenHeight * 0.21f)
                }
            }
        }
    }

    private fun findTarget(root: AccessibilityNodeInfo): AccessibilityNodeInfo? {
        val found = mutableMapOf<String, Pair<String, AccessibilityNodeInfo>>()
        fun walk(node: AccessibilityNodeInfo, depth: Int) {
            if (depth > 14) return
            val text = (node.text ?: node.contentDescription)?.toString()?.trim().orEmpty()
            if (text.isNotBlank() && node.isEnabled) {
                val bounds = android.graphics.Rect()
                node.getBoundsInScreen(bounds)
                val kind = when {
                    pairLabels.any { text.contains(it, ignoreCase = true) } -> "pair"
                    allowLabels.any { text.equals(it, ignoreCase = true) } -> "allow"
                    wirelessLabels.any { text.contains(it, ignoreCase = true) } -> "wire"
                    else -> null
                }
                if (kind != null && bounds.width() > 0 && bounds.height() > 0 &&
                    !(kind == "wire" && bounds.top > 2100)
                ) {
                    found.putIfAbsent(kind, text to node)
                }
            }
            for (i in 0 until node.childCount) {
                node.getChild(i)?.let { walk(it, depth + 1) }
            }
        }
        walk(root, 0)
        return found["pair"]?.second
            ?: found["allow"]?.second
            ?: found["wire"]?.second
    }

    private suspend fun tap(
        service: ScreenAccessibility,
        node: AccessibilityNodeInfo,
    ) {
        val bounds = android.graphics.Rect()
        node.getBoundsInScreen(bounds)
        val x = bounds.centerX().toFloat()
        val y = bounds.centerY().toFloat()
        val path = Path().apply { moveTo(x, y); lineTo(x, y) }
        runCatching { service.gesture(Display.DEFAULT_DISPLAY, path, 80) }
        delay(300)
    }

    private suspend fun tapAt(service: ScreenAccessibility, x: Float, y: Float) {
        val path = Path().apply { moveTo(x, y); lineTo(x, y) }
        runCatching { service.gesture(Display.DEFAULT_DISPLAY, path, 80) }
        delay(300)
    }

    /** 已配对时优先走现有重连路径，不必重新做无线调试配对。 */
    fun retry(context: Context) {
        val app = context.applicationContext as? MikaApp ?: return
        app.phone.pairing.scope.launch {
            runCatching { app.phone.sharedShell.reconnect() }
            runCatching { app.phone.shellControl.retry() }
        }
    }
}
