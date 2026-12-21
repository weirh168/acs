package com.wangzan101.mika.cap.phone.setup

import android.content.Context
import android.util.Log
import android.view.Display
import android.view.accessibility.AccessibilityNodeInfo
import com.wangzan101.mika.cap.phone.a11y.ScreenAccessibility
import com.wangzan101.mika.cap.phone.a11y.SystemPickers
import com.wangzan101.mika.core.shell.BuiltinShellControl
import com.wangzan101.mika.core.shell.PairingDiscovery
import com.wangzan101.mika.core.shell.PairingScreen
import com.wangzan101.mika.core.shell.PairingScreenReading
import com.wangzan101.mika.core.shell.PhoneSetupFlow
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive

/**
 * 配对时借 Mika 的无障碍服务读出系统配对窗口上的配对码,读到就直接配对,用户不用去通知里填。
 * 只在 [PairingCoordinator] 开着的这段时间里跑,只看系统设置的窗口;读到的码不写日志。
 * 无障碍没开就什么也不做,配对照样走通知。
 *
 * 这里是**轮询**而不是等无障碍事件:配对码弹窗开在别的进程里,有的机型(比如荣耀)只在弹窗出现时发一次事件,
 * 而那次事件可能在 Mika 刚打开这一页之前就过去了;窗口内容也可能分几次才刷齐。轮询每 [POLL_MS] 看一眼,
 * 弹窗开着就一直能读到,不必要求用户重开弹窗。
 */
internal object PairingCodeReader {
    private const val POLL_MS = 400L
    /** 无障碍没开时没必要每 400ms 看一次。 */
    private const val NO_A11Y_POLL_MS = 1_000L
    private const val MAX_NODES = 400
    private const val TAG = "MikaPairing"

    suspend fun run(context: Context, control: BuiltinShellControl, coordinator: PairingCoordinator) {
        val settings = SystemPickers.settingsPackage(context.packageManager) ?: run {
            Log.w(TAG, "no system settings app found; not reading the code")
            return
        }
        val tried = mutableSetOf<String>()
        var lastShape: String? = null
        // 这次配对期间见过无障碍服务没有:诊断里显示它,不显示瞬时值
        var sawService = false
        while (currentCoroutineContext().isActive) {
            val service = ScreenAccessibility.instance.value
            if (service == null) {
                if (lastShape != "no accessibility") {
                    Log.i(TAG, "accessibility not running; the code goes through the notification")
                    lastShape = "no accessibility"
                }
                val status = PhoneSetupFlow.effectiveStatus(control.status.value, coordinator.repairing.value)
                coordinator.reportNoAccessibility(status, sawService)
                delay(NO_A11Y_POLL_MS)
                continue
            }
            sawService = true
            val portFound = control.pairingDiscovery.value is PairingDiscovery.Found
            val status = PhoneSetupFlow.effectiveStatus(control.status.value, coordinator.repairing.value)
            val readings = readings(service, settings)
            // 只在看到的和上次不同时记一句;码本身不记,只记有没有
            val shape = "${readings.size} window(s), code ${readings.any { it.code != null }}, " +
                "port ${readings.firstNotNullOfOrNull { it.port }}, port found $portFound, status $status"
            if (shape != lastShape) {
                Log.i(TAG, "saw $shape")
                lastShape = shape
            }
            coordinator.reportEye(
                windows = readings.size,
                code = readings.any { it.code != null },
                port = readings.firstNotNullOfOrNull { it.port },
                portFound = portFound,
                status = status,
                accessibility = sawService,
            )
            val attempt = readings.firstNotNullOfOrNull {
                PairingScreen.attempt(it, portFound, status, tried)
            }
            if (attempt != null) {
                Log.i(TAG, "read a code from the screen; pairing")
                tried += attempt.code
                coordinator.pair(attempt.code, attempt.port)
            }
            delay(POLL_MS)
        }
    }

    /**
     * 系统设置的窗口各读一次:配对码和端口要在同一个窗口里(配对窗口下面那页也有一个「IP:端口」)。
     * 设置窗口里一个码都没读到时,再去别的进程的窗口里找带「配对码」标题的那扇
     * (有的机型把配对弹窗挂在系统界面而不是设置里),免得白白退回让用户手填。
     */
    private fun readings(service: ScreenAccessibility, settings: String): List<PairingScreenReading> {
        val official = mutableListOf<PairingScreenReading>()
        val labeled = mutableListOf<PairingScreenReading>()
        for (window in service.windowsOn(Display.DEFAULT_DISPLAY)) {
            val root = runCatching { window.root }.getOrNull() ?: continue
            val texts = texts(root)
            val reading = PairingScreen.read(texts)
            if (root.packageName?.toString() == settings) {
                official += reading
            } else if (PairingScreen.looksLikePairing(texts)) {
                labeled += reading
            }
        }
        return if (official.any { it.code != null }) official else official + labeled
    }

    private fun texts(root: AccessibilityNodeInfo): List<String> {
        val out = mutableListOf<String>()
        val queue = ArrayDeque(listOf(root))
        var seen = 0
        while (queue.isNotEmpty() && seen++ < MAX_NODES) {
            val n = queue.removeFirst()
            n.text?.toString()?.takeIf { it.isNotBlank() }?.let(out::add)
            for (i in 0 until n.childCount) n.getChild(i)?.let(queue::add)
        }
        return out
    }
}
