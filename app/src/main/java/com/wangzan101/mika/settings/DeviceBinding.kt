package com.wangzan101.mika.settings

import android.content.Context
import android.os.Build
import android.os.Process
import android.security.keystore.KeyGenParameterSpec
import android.security.keystore.KeyProperties
import java.io.File
import java.security.KeyStore
import java.security.MessageDigest
import java.security.Signature
import java.security.KeyPairGenerator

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
    private const val KEY_PROFILE_UID = "profile_uid"
    private const val KEYSTORE_ALIAS = "acs-device-binding-v1"
    private const val KEYSTORE_BOUND = "keystore_bound"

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
            prefs.edit().putInt(KEY_PROFILE_UID, Process.myUid()).apply()
            ensureKeystoreBinding(prefs)
            return true
        }
        if (known != now) {
            prefs.edit().putBoolean("clone_detected", true).apply()
            return false
        }
        // 同一份数据被复制到另一台设备/另一个用户时，Android ID 可能相同，
        // 但 AndroidKeyStore 里的私钥不可导出、不会随应用数据复制。
        // 先检查 profile UID，再检查 Keystore 绑定；有异常就记为克隆。
        val uid = Process.myUid()
        val savedUid = prefs.getInt(KEY_PROFILE_UID, -1)
        if (savedUid != -1 && savedUid != uid) {
            prefs.edit().putBoolean("clone_detected", true).apply()
            return false
        }
        if (savedUid == -1) prefs.edit().putInt(KEY_PROFILE_UID, uid).apply()
        if (!ensureKeystoreBinding(prefs)) {
            prefs.edit().putBoolean("clone_detected", true).apply()
            return false
        }
        // Repair one missing copy for older installations.
        if (storedFile == null) runCatching { app.noBackupFilesDir.mkdirs(); file.writeText(now) }
        if (storedPrefs == null) prefs.edit().putString(KEY, now).apply()
        return !prefs.getBoolean("clone_detected", false)
    }

    /**
     * 第一次运行生成一把不可导出的 AndroidKeyStore EC 私钥；之后只要 prefs 说已绑定，
     * 就必须能读到这把私钥并完成一次签名。整包复制数据通常不会复制 Keystore 私钥，
     * 因此可以识别常见的数据目录克隆；不支持 Keystore 的设备保持兼容，不误杀。
     */
    private fun ensureKeystoreBinding(prefs: android.content.SharedPreferences): Boolean {
        val keyStore = runCatching {
            KeyStore.getInstance("AndroidKeyStore").apply { load(null) }
        }.getOrNull() ?: return true
        val hasAlias = runCatching { keyStore.containsAlias(KEYSTORE_ALIAS) }.getOrDefault(false)
        val bound = prefs.getBoolean(KEYSTORE_BOUND, false)
        if (bound) {
            if (!hasAlias) return false
            return runCatching {
                val key = (keyStore.getEntry(KEYSTORE_ALIAS, null) as KeyStore.PrivateKeyEntry).privateKey
                Signature.getInstance("SHA256withECDSA").run {
                    initSign(key)
                    update("acs-device-binding-v1".toByteArray(Charsets.UTF_8))
                    sign().isNotEmpty()
                }
            }.getOrDefault(false)
        }
        // 老版本数据升级：已经存在同名 key 时直接沿用；否则生成一把。
        if (hasAlias) {
            prefs.edit().putBoolean(KEYSTORE_BOUND, true).apply()
            return true
        }
        val generated = runCatching {
            KeyPairGenerator.getInstance(KeyProperties.KEY_ALGORITHM_EC, "AndroidKeyStore")
                .apply {
                    initialize(
                        KeyGenParameterSpec.Builder(
                            KEYSTORE_ALIAS,
                            KeyProperties.PURPOSE_SIGN,
                        )
                            .setDigests(KeyProperties.DIGEST_SHA256)
                            .build(),
                    )
                }
                .generateKeyPair()
        }.isSuccess
        if (generated) prefs.edit().putBoolean(KEYSTORE_BOUND, true).apply()
        return true
    }

    fun cloneDetected(context: Context): Boolean = !ensureAndCheck(context)
}
