package com.wangzan101.mika.task

import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.net.ConnectivityManager
import android.net.NetworkCapabilities
import android.os.BatteryManager

/** 手机场景的只读事实与提示；不直接改任务，只给 Agent 明确的环境约束。 */
data class AppAdapter(
    val packageName: String,
    val label: String,
    val hint: String,
    val actions: List<AppAction> = emptyList(),
)

/** App 专属操作协议：动作名映射到现有手机工具，禁止绕过屏幕确认和支付/发布审批。 */
data class AppAction(
    val name: String,
    val tool: String,
    val description: String,
    val sensitive: Boolean = false,
)

object MobileAwareness {
    private val adapters = listOf(
        AppAdapter("com.tencent.mm", "微信", "优先走应用内路径；涉及发送/支付先确认", listOf(
            AppAction("open", "open_app", "打开微信"),
            AppAction("read", "read_screen", "读取当前微信页面"),
            AppAction("send", "type_text", "输入消息内容，发送前必须确认", sensitive = true),
        )),
        AppAdapter("com.ss.android.ugc.aweme", "抖音", "页面状态变化快；先看屏幕再操作", listOf(
            AppAction("open", "open_app", "打开抖音"),
            AppAction("read", "read_screen", "读取当前视频/评论区"),
            AppAction("search", "type_text", "输入搜索词，发布前必须确认", sensitive = true),
        )),
        AppAdapter("com.xingin.xhs", "小红书", "长内容优先滚动读取，避免误触发布", listOf(
            AppAction("open", "open_app", "打开小红书"),
            AppAction("read", "read_screen", "读取当前笔记"),
            AppAction("scroll", "swipe", "浏览下一页，发布前必须确认", sensitive = true),
        )),
        AppAdapter("tv.danmaku.bili", "哔哩哔哩", "播放页先确认横竖屏与账号状态", listOf(
            AppAction("open", "open_app", "打开哔哩哔哩"),
            AppAction("read", "read_screen", "读取当前页面"),
            AppAction("play", "tap", "点击播放控件", sensitive = true),
        )),
        AppAdapter("com.eg.android.AlipayGphone", "支付宝", "付款、转账、授权必须单独确认", listOf(
            AppAction("open", "open_app", "打开支付宝"),
            AppAction("read", "read_screen", "读取当前页面"),
            AppAction("pay", "tap", "付款/转账前必须单独人工确认", sensitive = true),
        )),
    )

    fun adapterForPackage(packageName: String?): AppAdapter? =
        adapters.firstOrNull { it.packageName == packageName }

    fun adapterForLabel(label: String): AppAdapter? =
        adapters.firstOrNull { it.label == label }

    fun actionFor(packageName: String, action: String): AppAction? =
        adapterForPackage(packageName)?.actions?.firstOrNull { it.name == action }

    fun isActionAllowed(packageName: String, action: String): Boolean =
        actionFor(packageName, action) != null

    fun requiresConfirmation(packageName: String, action: String): Boolean =
        actionFor(packageName, action)?.sensitive == true

    fun snapshot(context: Context): Triple<Int, Boolean, Boolean> {
        val sticky = context.registerReceiver(null, IntentFilter(Intent.ACTION_BATTERY_CHANGED))
        val level = sticky?.getIntExtra(BatteryManager.EXTRA_LEVEL, -1) ?: -1
        val scale = sticky?.getIntExtra(BatteryManager.EXTRA_SCALE, 100) ?: 100
        val battery = if (level >= 0 && scale > 0) level * 100 / scale
        else (context.getSystemService(Context.BATTERY_SERVICE) as? BatteryManager)
            ?.getIntProperty(BatteryManager.BATTERY_PROPERTY_CAPACITY) ?: -1
        val charging = sticky?.getIntExtra(BatteryManager.EXTRA_STATUS, -1) in setOf(
            BatteryManager.BATTERY_STATUS_CHARGING, BatteryManager.BATTERY_STATUS_FULL,
        )
        val cm = context.getSystemService(Context.CONNECTIVITY_SERVICE) as? ConnectivityManager
        val caps = cm?.getNetworkCapabilities(cm.activeNetwork)
        val online = caps?.hasCapability(NetworkCapabilities.NET_CAPABILITY_INTERNET) == true
        return Triple(battery, charging, online)
    }

    /** 自动降级的硬上限：低电或离线时缩短单次任务的步数，避免长时间循环。 */
    fun isOnline(context: Context): Boolean = snapshot(context).third

    fun isLowPower(context: Context): Boolean {
        val (battery, charging, _) = snapshot(context)
        return battery in 0..20 && !charging
    }

    fun maxStepsFor(context: Context): Int {
        val (battery, charging, online) = snapshot(context)
        return maxStepsFor(battery, charging, online)
    }

    /** Pure policy used by the context-aware entry point and unit tests. */
    fun maxStepsFor(battery: Int, charging: Boolean, online: Boolean): Int {
        val critical = battery in 0..10 && !charging
        val low = battery in 11..20 && !charging
        val warm = battery in 21..35 && !charging
        return when {
            critical && !online -> 4
            critical -> 6
            low && !online -> 6
            low -> 10
            warm && !online -> 12
            warm -> 20
            !online -> 8
            else -> Int.MAX_VALUE
        }
    }

    fun guidance(context: Context): String {
        val (battery, charging, online) = snapshot(context)
        return buildString {
            append("\n\n手机环境：")
            if (battery >= 0) append("电量 ${battery}%").append(if (charging) "（充电中）" else "")
            append(if (online) "；网络可用。" else "；当前离线。")
            if (battery in 0..10 && !charging) {
                append("电量极低：严格缩短任务，避免批量网络和视频任务；必要时先说明风险。")
            } else if (battery in 11..20 && !charging) {
                append("电量较低：避免长时间循环、批量网络和视频任务；优先完成短任务。")
            } else if (battery in 21..35 && !charging) {
                append("电量偏低：减少重复操作和长时间批量任务。")
            }
            if (!online) {
                append("当前离线：不要调用需要网络的搜索/HTTP/发布工具；优先使用本地文件和已缓存信息，并明确告知用户。")
            }
            append("\nApp 适配器：")
            adapters.forEach { adapter ->
                append("\n- ${adapter.label}（${adapter.packageName}）：${adapter.hint}")
                if (adapter.actions.isNotEmpty()) {
                    append(" 协议 acs-app/1 动作：")
                    append(adapter.actions.joinToString(", ") {
                        "${it.name}->${it.tool}（${it.description}" + (if (it.sensitive) "，需人工确认" else "") + "）"
                    })
                }
            }
            append("\nApp 协议规则：只允许使用上面列出的动作；未列出的动作必须拒绝。")
            append("标记为需人工确认的动作必须先调用 request_confirmation，不能直接执行。")
        }
    }
}
