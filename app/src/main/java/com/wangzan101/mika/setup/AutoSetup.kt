package com.wangzan101.mika.setup

import android.content.Context
import android.content.Intent
import android.accessibilityservice.AccessibilityServiceInfo
import android.view.accessibility.AccessibilityManager
import android.view.accessibility.AccessibilityEvent
import android.view.accessibility.AccessibilityNodeInfo

/**
 * ACS-1 auto-setup for the explicit default-dialer build.
 *
 * It starts a transparent activity that requests runtime permissions and the dialer role.
 * While that activity is active, the accessibility service clicks the system Allow /
 * Set-as-default buttons. After those steps the call runtime is prepared and started.
 */
object AutoSetup {
    private const val PREFS = "acs_auto_setup"
    private const val DONE = "done"
    private const val ACTIVE = "active"

    private val actionTexts = setOf(
        "允许", "仅在使用中允许", "仅在使用期间允许", "始终允许", "允许所有",
        "设为默认", "设为默认电话应用", "设为默认应用", "使用此应用", "确定", "完成",
        "Allow", "While using the app", "Only this time", "Set as default", "Use this app", "OK",
    )
    // 系统默认电话应用弹窗：先选应用，再点“设为默认应用”；否则确认按钮一直是禁用态。
    private val appTexts = setOf("ACS-1", "ACS 电话模式")

    private fun prefs(context: Context) =
        context.applicationContext.getSharedPreferences(PREFS, Context.MODE_PRIVATE)

    fun done(context: Context): Boolean = prefs(context).getBoolean(DONE, false)

    fun accessibilityEnabled(context: Context): Boolean = runCatching {
        val am = context.getSystemService(AccessibilityManager::class.java) ?: return false
        am.getEnabledAccessibilityServiceList(AccessibilityServiceInfo.FEEDBACK_ALL_MASK).any {
            val si = it.resolveInfo?.serviceInfo ?: return@any false
            si.packageName == context.packageName &&
                si.name == "com.wangzan101.mika.a11y.MikaAccessibilityService"
        }
    }.getOrDefault(false)

    /** 系统开关里是否勾了 ACS-1；服务可能绑定失败，此时需要用户到设置里关再开一次。 */
    fun accessibilitySwitchOn(context: Context): Boolean = runCatching {
        val cr = context.contentResolver
        if (android.provider.Settings.Secure.getInt(cr, "accessibility_enabled", 0) != 1) return false
        val component = "${context.packageName}/com.wangzan101.mika.a11y.MikaAccessibilityService"
        (android.provider.Settings.Secure.getString(cr, "enabled_accessibility_services") ?: "")
            .split(':')
            .any { it.trim() == component }
    }.getOrDefault(false)

    fun openAccessibilitySettings(context: Context) {
        runCatching {
            context.startActivity(
                Intent(android.provider.Settings.ACTION_ACCESSIBILITY_SETTINGS)
                    .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK),
            )
        }
    }

    fun start(context: Context) {
        if (!com.wangzan101.mika.BuildConfig.AUTO_SETUP || done(context)) return
        prefs(context).edit().putBoolean(ACTIVE, true).apply()
        context.startActivity(
            Intent(context, AutoSetupActivity::class.java)
                .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TOP),
        )
    }

    internal fun finish(context: Context) {
        prefs(context).edit().putBoolean(DONE, true).putBoolean(ACTIVE, false).apply()
    }

    internal fun setActive(context: Context, active: Boolean) {
        prefs(context).edit().putBoolean(ACTIVE, active).apply()
    }

    /**
     * ACS-1 是默认拨号器版本。系统更新、切换默认电话应用或用户误操作后，
     * 默认拨号器会退回系统拨号器；此时 Telecom 不再把来电交给 MikaInCallService，
     * 自动接听的 InCallService 根本没被绑定。应用回到前台时补一次角色修复。
     */
    fun ensureDialerRole(context: Context) {
        if (!com.wangzan101.mika.BuildConfig.AUTO_SETUP) return
        if (!com.wangzan101.mika.settings.DialerMode.enabled(context)) return
        if (com.wangzan101.mika.settings.DialerMode.isDefaultDialer(context)) return
        val p = prefs(context)
        val now = System.currentTimeMillis()
        // 用户拒绝系统弹窗时不要每次 onResume 都追着弹；十分钟后或下次进程再提示。
        if (now - p.getLong("role_repair_at", 0L) < 10 * 60_000L) return
        p.edit().putLong("role_repair_at", now).apply()
        runCatching {
            context.startActivity(
                Intent(context, AutoSetupActivity::class.java)
                    .putExtra(AutoSetupActivity.EXTRA_ROLE_ONLY, true)
                    .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TOP),
            )
        }
    }

    /** Called from the accessibility service while auto-setup is waiting for a system dialog. */
    fun onAccessibilityEvent(service: com.wangzan101.mika.cap.phone.a11y.ScreenAccessibility, event: AccessibilityEvent) {
        if (!com.wangzan101.mika.BuildConfig.AUTO_SETUP) return
        if (!prefs(service).getBoolean(ACTIVE, false)) return
        val root = service.rootInActiveWindow ?: return
        val clicked = clickText(root, 0)
        if (clicked) runCatching { event.recycle() }
    }

    /** Safety net for dialogs whose window-change event is not delivered on some ROMs. */
    fun poll(service: com.wangzan101.mika.cap.phone.a11y.ScreenAccessibility) {
        if (!com.wangzan101.mika.BuildConfig.AUTO_SETUP) return
        if (!prefs(service).getBoolean(ACTIVE, false)) return
        service.rootInActiveWindow?.let { clickText(it, 0) }
    }

    private fun clickText(node: AccessibilityNodeInfo, depth: Int): Boolean =
        // 先点可用的确认按钮，避免每次都重复点已选中的应用行。
        clickMatching(node, depth, actionTexts) || clickMatching(node, depth, appTexts)

    private fun clickMatching(node: AccessibilityNodeInfo, depth: Int, texts: Set<String>): Boolean {
        if (depth > 12) return false
        val text = node.text?.toString()?.trim().orEmpty()
        if (text in texts && node.isEnabled) {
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
            if (clickMatching(child, depth + 1, texts)) return true
        }
        return false
    }
}
