package com.wangzan101.mika.setup

import android.content.Context
import android.content.Intent
import com.wangzan101.mika.MikaApp
import com.wangzan101.mika.ui.MainActivity
import kotlinx.coroutines.launch

/**
 * ACS-1 的连接入口不再自行模拟滚动/点击系统设置，而是直接打开已经验证过的
 * 「手机操作」引导页；页面里的「去无线调试」按钮沿用既有 Fix.OpenWirelessDebugging
 * 和 PairingCodeReader 配对流程。
 */
object AutoPairing {
    fun openPhoneSetup(context: Context) {
        context.startActivity(
            Intent(context, MainActivity::class.java)
                .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_SINGLE_TOP)
                .putExtra(MainActivity.EXTRA_OPEN_PHONE_SETUP, true)
                .putExtra(MainActivity.EXTRA_AUTO_WIRELESS, true),
        )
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
