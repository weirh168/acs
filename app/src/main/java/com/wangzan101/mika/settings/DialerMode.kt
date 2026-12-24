package com.wangzan101.mika.settings

import android.content.Context
import android.telecom.TelecomManager
import com.wangzan101.mika.BuildConfig

/**
 * Explicit-device default-dialer mode.
 *
 * Enabled only in the acs10dialer build AND only for device fingerprints listed at
 * build time (-PdialerDevices=ABC123,DEF456). Other devices keep the normal telecom path.
 */
object DialerMode {
    fun enabled(context: Context): Boolean {
        if (!BuildConfig.DIALER_MODE) return false
        val allowed = BuildConfig.DIALER_DEVICE_FPS
            .split(',')
            .map { it.trim().uppercase() }
            .filter { it.isNotEmpty() }
        if (allowed.isEmpty()) return false
        if ("*" in allowed) return true
        return LicenseCode.deviceFingerprint(context).uppercase() in allowed
    }

    fun isDefaultDialer(context: Context): Boolean = runCatching {
        context.getSystemService(TelecomManager::class.java)?.defaultDialerPackage == context.packageName
    }.getOrDefault(false)
}
