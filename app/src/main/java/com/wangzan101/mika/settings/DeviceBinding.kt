package com.wangzan101.mika.settings

import android.content.Context
import android.os.Build
import java.io.File
import java.security.MessageDigest

/**
 * Local device binding for the membership build.
 *
 * A copied app-data directory on another device produces a different binding id.
 * We persist the id in both no-backup storage and private preferences so a simple
 * clone with only one of them copied is still detected.
 *
 * Offline-only limitation: a full ROM clone that also preserves ANDROID_ID and
 * all app data cannot be distinguished without a server-side device attestation.
 */
object DeviceBinding {
    private const val PREFS = "acs-device-binding"
    private const val KEY = "binding_id"
    private const val FILE = "acs-device.binding"

    private fun digest(context: Context): String {
        val androidId = runCatching {
            android.provider.Settings.Secure.getString(
                context.contentResolver,
                android.provider.Settings.Secure.ANDROID_ID,
            )
        }.getOrDefault("").orEmpty()
        val material = listOf(
            androidId,
            Build.BRAND.orEmpty(),
            Build.DEVICE.orEmpty(),
            Build.MODEL.orEmpty(),
            context.packageName,
            "acs-member-bind-v1",
        ).joinToString("|")
        return MessageDigest.getInstance("SHA-256")
            .digest(material.toByteArray(Charsets.UTF_8))
            .joinToString("") { "%02x".format(it) }
    }

    @Synchronized
    fun ensureAndCheck(context: Context): Boolean {
        val app = context.applicationContext
        val now = digest(app)
        val prefs = app.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
        val file = File(app.noBackupFilesDir, FILE)
        val storedPrefs = prefs.getString(KEY, null)
        val storedFile = runCatching { if (file.isFile) file.readText().trim() else null }.getOrNull()
        val known = storedFile ?: storedPrefs
        if (known == null) {
            runCatching { app.noBackupFilesDir.mkdirs(); file.writeText(now) }
            prefs.edit().putString(KEY, now).apply()
            return true
        }
        if (known != now) {
            prefs.edit().putBoolean("clone_detected", true).apply()
            return false
        }
        // Repair one missing copy for older installations.
        if (storedFile == null) runCatching { app.noBackupFilesDir.mkdirs(); file.writeText(now) }
        if (storedPrefs == null) prefs.edit().putString(KEY, now).apply()
        return !prefs.getBoolean("clone_detected", false)
    }

    fun cloneDetected(context: Context): Boolean = !ensureAndCheck(context)
}
