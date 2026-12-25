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

    private val clickTexts = setOf(
        "允许", "仅在使用中允许", "仅在使用期间允许", "始终允许", "允许所有",
        "设为默认", "设为默认电话应用", "使用此应用", "确定", "完成",
        "Allow", "While using the app", "Only this time", "Set as default", "Use this app", "OK",
    )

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

    private fun clickText(node: AccessibilityNodeInfo, depth: Int): Boolean {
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
            if (clickText(child, depth + 1)) return true
        }
        return false
    }
}
