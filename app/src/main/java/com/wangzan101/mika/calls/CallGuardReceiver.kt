package com.wangzan101.mika.calls

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import kotlinx.coroutines.launch

/**
 * 触发 [CallGuard.ensure] 的四个入口:开机、解锁、以及自己排的 15 分钟巡检。
 *
 * 都在 goAsync 里跑,不占广播主线程;失败不影响系统继续收广播。
 */
class CallGuardReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent?) {
        val action = intent?.action ?: return
        val relevant = action == Intent.ACTION_BOOT_COMPLETED ||
            action == Intent.ACTION_USER_PRESENT ||
            action == Intent.ACTION_MY_PACKAGE_REPLACED ||
            action == CallGuard.checkAction()
        if (!relevant) return
        val app = context.applicationContext as? com.wangzan101.mika.MikaApp ?: return
        val pending = goAsync()
        // 用自己的作用域:广播接收者不该依赖 App 内部的私有 scope
        kotlinx.coroutines.CoroutineScope(kotlinx.coroutines.SupervisorJob() + kotlinx.coroutines.Dispatchers.IO).launch {
            try {
                CallGuard.ensure(app)
                if (action == Intent.ACTION_BOOT_COMPLETED || action == Intent.ACTION_MY_PACKAGE_REPLACED) {
                    // 巡检的闹钟在重装后会丢,这里补排一次
                    CallGuard.scheduleWatchdog(app)
                }
            } finally {
                pending.finish()
            }
        }
    }
}
