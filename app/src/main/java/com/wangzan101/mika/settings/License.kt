package com.wangzan101.mika.settings

import android.content.Context
import android.content.pm.ApplicationInfo
import android.os.Build
import android.util.Base64
import com.wangzan101.mika.BuildConfig
import com.wangzan101.mika.R
import com.wangzan101.mika.i18n.tr
import java.io.File
import java.security.MessageDigest
import java.security.KeyFactory
import java.security.PrivateKey
import java.security.PublicKey
import java.security.Signature
import java.security.spec.PKCS8EncodedKeySpec
import java.security.spec.X509EncodedKeySpec

/** 会员档位。试用期锁定模型设置；月付/Pro 都要求用户自带模型。 */
enum class LicensePlan(val code: String) {
    Trial("T"),
    Monthly("M"),
    Pro("P"),
}

/** 一个已激活的授权。 */
data class License(
    val plan: LicensePlan,
    val expiresAtMs: Long,
    val code: String,
) {
    fun active(now: Long = System.currentTimeMillis()) = now < expiresAtMs
    fun daysLeft(now: Long = System.currentTimeMillis()): Int {
        val ms = expiresAtMs - now
        return if (ms <= 0) 0 else (ms / 86_400_000L).toInt() + 1
    }
    /** 只有年会员可以自定义模型；试用与月会员使用固定内置模型。 */
    fun canPickModel() = plan == LicensePlan.Pro

    /** 试用与月会员使用内置固定模型；年会员不能使用固定模型。 */
    fun canUseBuiltInModel() = plan != LicensePlan.Pro
}

/** 校验结果。 */
sealed interface LicenseResult {
    data class Ok(val license: License) : LicenseResult
    data object BadFormat : LicenseResult
    data object BadSignature : LicenseResult
    data object Expired : LicenseResult
    /** 这枚码是发给另一台设备的。 */
    data object WrongDevice : LicenseResult
}

/**
 * 本地授权:激活码方案,不需要服务器。
 *
 * 码格式:`{档位}{yyyyMMdd}{随机4位}{设备指纹6位}.{ECDSA 签名}`
 * 例:`P20261218ZS917A3F21.MEQC...`(签名是 Base64URL,实际码较长,建议粘贴)
 * 设备指纹 = SHA-256(ANDROID_ID + 公开盐) 的前 6 位,做到一码一设备。
 * 签名 = ECDSA P-256 / SHA-256;客户端只保存公钥,私钥只在发码工具里。
 */
object LicenseCode {
    private const val PUBLIC_KEY_B64 =
        "MFkwEwYHKoZIzj0CAQYIKoZIzj0DAQcDQgAE52ihYDbqb4aUIkrQtZjAtsebZyr9uzZGD8KlX9X0GC03k6R+ouO0q4SFGfpoio/Ms08wLobOs9tJzCrmvR2Csg=="

    private const val DEVICE_FP_SALT = "acs6-device-fp-v1"

    private val PATTERN = Regex("^([TMP])(\\d{8})([A-Z0-9]{4})([0-9A-F]{6})\\.([A-Za-z0-9_-]+)$")

    private val publicKey: PublicKey by lazy {
        val bytes = Base64.decode(PUBLIC_KEY_B64, Base64.DEFAULT)
        KeyFactory.getInstance("EC").generatePublic(X509EncodedKeySpec(bytes))
    }

    private val adminPrivateKey: PrivateKey by lazy {
        val bytes = Base64.decode(BuiltInSecrets.adminLicenseKey(), Base64.DEFAULT)
        KeyFactory.getInstance("EC").generatePrivate(PKCS8EncodedKeySpec(bytes))
    }

    /** 本机指纹:6 位十六进制,激活码里带着它。 */
    fun deviceFingerprint(context: Context): String {
        val id = android.provider.Settings.Secure.getString(
            context.contentResolver,
            android.provider.Settings.Secure.ANDROID_ID,
        ) ?: ""
        val digest = MessageDigest.getInstance("SHA-256").digest((id + DEVICE_FP_SALT).toByteArray())
        return digest.joinToString("") { "%02x".format(it) }.uppercase().take(6)
    }

    private fun verifySignature(payload: String, sig: ByteArray): Boolean = runCatching {
        val verifier = Signature.getInstance("SHA256withECDSA")
        verifier.initVerify(publicKey)
        verifier.update(payload.toByteArray(Charsets.UTF_8))
        verifier.verify(sig)
    }.getOrDefault(false)

    /**
     * 仅管理员构建（ACS-2/ACS-3）用于手机内发码。
     * ACS-6 的 BuildConfig 没有私钥且 ADMIN_CODE_GENERATOR=false。
     */
    fun generate(device: String, plan: LicensePlan, days: Int, now: Long = System.currentTimeMillis()): String {
        check(BuildConfig.ADMIN_CODE_GENERATOR) { "当前构建不允许在 App 内生成激活码" }
        check(BuiltInSecrets.adminLicenseKey().isNotBlank()) { "当前构建没有发码私钥" }
        val dev = device.trim().uppercase()
        require(Regex("^[0-9A-F]{6}$").matches(dev)) { "设备码必须是 6 位十六进制" }
        require(days > 0) { "天数必须大于 0" }
        val expiry = java.text.SimpleDateFormat("yyyyMMdd", java.util.Locale.US)
            .format(java.util.Date(now + days * 86_400_000L))
        val alphabet = "ABCDEFGHIJKLMNOPQRSTUVWXYZ0123456789"
        val rand = (1..4).map { alphabet.random() }.joinToString("")
        val payload = "${plan.code}$expiry$rand$dev"
        val sig = Signature.getInstance("SHA256withECDSA").run {
            initSign(adminPrivateKey)
            update(payload.toByteArray(Charsets.UTF_8))
            sign()
        }
        val sigText = Base64.encodeToString(
            sig,
            Base64.URL_SAFE or Base64.NO_WRAP or Base64.NO_PADDING,
        )
        return "$payload.$sigText"
    }

    /**
     * 激活码的签名部分区分大小写;只有分隔符前的载荷做规范化。
     * Base64URL 签名里的 `-`/`_` 和大小写都不能被 uppercase 破坏。
     */
    private fun normalize(raw: String): String {
        val compact = raw.filterNot { it.isWhitespace() }
        val dot = compact.lastIndexOf('.')
        if (dot < 0) return compact.uppercase()
        return compact.substring(0, dot).uppercase() + "." + compact.substring(dot + 1)
    }

    fun verify(raw: String, context: Context, now: Long = System.currentTimeMillis()): LicenseResult {
        val code = normalize(raw)
        val m = PATTERN.matchEntire(code) ?: return LicenseResult.BadFormat
        val planChar = m.groupValues[1]
        val date = m.groupValues[2]
        val rand = m.groupValues[3]
        val dev = m.groupValues[4]
        val sig = m.groupValues[5]
        val payload = "$planChar$date$rand$dev"
        val sigBytes = runCatching {
            Base64.decode(sig, Base64.URL_SAFE or Base64.NO_WRAP or Base64.NO_PADDING)
        }.getOrNull() ?: return LicenseResult.BadSignature
        if (!verifySignature(payload, sigBytes)) return LicenseResult.BadSignature
        if (deviceFingerprint(context) != dev) return LicenseResult.WrongDevice
        val plan = when (planChar) {
            "T" -> LicensePlan.Trial
            "M" -> LicensePlan.Monthly
            else -> LicensePlan.Pro
        }
        val calendar = java.util.Calendar.getInstance().apply {
            set(date.substring(0, 4).toInt(), date.substring(4, 6).toInt() - 1, date.substring(6, 8).toInt(), 23, 59, 59)
            set(java.util.Calendar.MILLISECOND, 999)
        }
        val expires = calendar.timeInMillis
        if (now >= expires) return LicenseResult.Expired
        return LicenseResult.Ok(License(plan, expires, code))
    }
}

/**
 * 授权状态的本地存储:一台设备只记一份,换码即覆盖。
 *
 * 新装的普通用户首次启动自动获得 3 天试用(不签发激活码,按真实毫秒计时);
 * 试用期内模型设置锁定。试用到期后原模型配置会被清掉、必须重新配置自己的模型,
 * 再用 M/P 激活码按月继续。当前这套新规则只在非管理员构建生效(ACS-6 起)。
 */
class LicenseStore(private val context: Context) {
    private val prefs = context.getSharedPreferences("acs-license", Context.MODE_PRIVATE)

    private val trialUsed: Boolean get() = prefs.getBoolean(KEY_TRIAL_USED, false)
    private val trialEndsAt: Long get() = prefs.getLong(KEY_TRIAL_ENDS, 0L)

    /**
     * 防把系统时钟往回拨来延长试用/授权。
     * 记住见过的最晚时间；时间倒退时仍按最晚时间判断。
     */
    private fun effectiveNow(now: Long): Long {
        val last = prefs.getLong(KEY_LAST_SEEN, 0L)
        if (now > last) prefs.edit().putLong(KEY_LAST_SEEN, now).apply()
        return if (last > now) last else now
    }

    fun load(now: Long = System.currentTimeMillis()): License? {
        if (BuildConfig.ACS_MEMBER && !BuildConfig.ADMIN_BYPASS && DeviceBinding.cloneDetected(context)) {
            return null
        }
        val t = effectiveNow(now)
        val code = prefs.getString("code", null)
        if (code != null) {
            when (val r = LicenseCode.verify(code, context, t)) {
                is LicenseResult.Ok -> return r.license
                else -> Unit
            }
        }
        // 自动试用不落激活码,按 trial_ends_at 的毫秒数判断;过期后不再自动续。
        if (trialUsed && trialEndsAt > t) return License(LicensePlan.Trial, trialEndsAt, "")
        return null
    }

    /**
     * 首次安装自动开始 15 天免费试用。只启动一次;已激活过任何码或试用已用过都不再启动。
     * 返回当前有效授权(自动试用时 code 为空),没有则 null。
     */
    @Synchronized
    fun ensureAutoTrial(now: Long = System.currentTimeMillis()): License? {
        val t = effectiveNow(now)
        load(t)?.let { return it }
        if (trialUsed) return null
        val ends = t + AUTO_TRIAL_MS
        prefs.edit()
            .putBoolean(KEY_TRIAL_USED, true)
            .putLong(KEY_TRIAL_ENDS, ends)
            .putBoolean(KEY_TRIAL_CLEANED, false)
            .apply()
        return License(LicensePlan.Trial, ends, "")
    }

    /** 是否处于 15 天免费试用内(包括已提前激活月付码的情况)。 */
    fun trialLocked(now: Long = System.currentTimeMillis()): Boolean =
        trialUsed && trialEndsAt > effectiveNow(now)

    /** 当前是否锁定模型设置：试用/月会员只能使用固定模型，年会员可自定义；无有效授权也锁定。 */
    fun modelSetupLocked(now: Long = System.currentTimeMillis()): Boolean {
        val lic = load(now) ?: return true
        return !lic.active(now) || !lic.canPickModel()
    }

    /** 试用已到期、原模型配置还没清掉:此时应清一次 ProviderStore 并重置上手配置。 */
    fun trialCleanupNeeded(now: Long = System.currentTimeMillis()): Boolean =
        trialUsed && trialEndsAt > 0L && effectiveNow(now) >= trialEndsAt && !prefs.getBoolean(KEY_TRIAL_CLEANED, false)

    fun markTrialCleaned() {
        prefs.edit().putBoolean(KEY_TRIAL_CLEANED, true).apply()
    }

    /** 激活:验签 + 验设备通过才写入。 */
    fun activate(raw: String, now: Long = System.currentTimeMillis()): LicenseResult {
        val r = LicenseCode.verify(raw, context, effectiveNow(now))
        if (r is LicenseResult.Ok) {
            val e = prefs.edit()
                .putString("code", r.license.code)
                // 用了任何激活码就不再自动送试用;月付/Pro 也不能在试用到期后再白嫖一次。
                .putBoolean(KEY_TRIAL_USED, true)
            if (r.license.plan == LicensePlan.Trial) {
                e.putLong(KEY_TRIAL_ENDS, maxOf(trialEndsAt, r.license.expiresAtMs))
                e.putBoolean(KEY_TRIAL_CLEANED, false)
            }
            e.apply()
        }
        return r
    }

    fun clear() = prefs.edit().remove("code").apply()

    private companion object {
        const val KEY_TRIAL_USED = "trial_used"
        const val KEY_TRIAL_ENDS = "trial_ends_at"
        const val KEY_TRIAL_CLEANED = "trial_models_cleaned"
        const val KEY_LAST_SEEN = "last_seen_at"
        const val AUTO_TRIAL_MS = 15L * 24 * 60 * 60 * 1000
    }
}

/**
 * 防逆向与防重打包的最基础一层:记录首次安装时签名证书的 SHA-256,之后每次比对。
 * 别人改包重签后签名变了,这里就会判为「被改动过」,管理员入口直接消失。
 * 局限:清数据可重置,查不到更早的证书。
 */
object Integrity {
    private const val PREFS = "acs-integrity"
    private const val KEY = "cert"

    /** 当前签名的 SHA-256;取不到就返回空串。 */
    fun certSha256(context: android.content.Context): String {
        return try {
            val info = context.packageManager.getPackageInfo(
                context.packageName,
                android.content.pm.PackageManager.GET_SIGNING_CERTIFICATES,
            )
            val signers = info.signingInfo?.apkContentsSigners ?: return ""
            if (signers.isEmpty()) return ""
            val digest = MessageDigest.getInstance("SHA-256").digest(signers[0].toByteArray())
            digest.joinToString("") { "%02x".format(it) }
        } catch (e: Exception) {
            ""
        }
    }

    /** 首次运行记下证书指纹;之后不一致就说明包被改过。 */
    fun trusted(context: android.content.Context): Boolean {
        val now = certSha256(context)
        if (now.isEmpty()) return false
        val prefs = context.getSharedPreferences(PREFS, android.content.Context.MODE_PRIVATE)
        val known = prefs.getString(KEY, null)
        if (known == null) {
            prefs.edit().putString(KEY, now).apply()
            return true
        }
        return known == now
    }

    /** ACS-6 加固版本:签名证书必须和构建时记录的一致。其他构建没有这个期望值。 */
    fun signatureMismatch(context: Context): Boolean {
        val expected = BuildConfig.EXPECTED_SIGNER_SHA256
        if (expected.isBlank()) return false
        return !certSha256(context).equals(expected, ignoreCase = true)
    }

    /** 返回阻断原因;null = 可以继续。只在 HARDENED 构建(ACS-6)生效。 */
    fun hardenedBlock(context: Context): String? {
        if (BuildConfig.ACS_MEMBER && !BuildConfig.ADMIN_BYPASS) {
            if (DeviceBinding.cloneDetected(context)) return tr(R.string.harden_clone)
        }
        if (!BuildConfig.HARDENED) return null
        if (context.applicationInfo.flags and ApplicationInfo.FLAG_DEBUGGABLE != 0) {
            return tr(R.string.harden_environment)
        }
        if (android.os.Debug.isDebuggerConnected()) return tr(R.string.harden_debugger)
        if (tracerAttached()) return tr(R.string.harden_debugger)
        if (hookDetected()) return tr(R.string.harden_hook)
        // 默认拨号器验证版明确提供 Root 助手入口；Root 设备放行，避免
        // 「装了 Root 助手选项却被加固层挡在启动页」的矛盾。其他加固包仍拦截 Root。
        if (rootDetected() && !BuildConfig.DIALER_MODE) return tr(R.string.harden_root)
        if (emulatorOrTestBuild()) return tr(R.string.harden_environment)
        if (signatureMismatch(context)) return tr(R.string.harden_signature)
        if (BuildConfig.ACS_MEMBER && !Integrity.trusted(context)) return tr(R.string.harden_signature)
        return null
    }

    private val rootPaths = listOf(
        "/system/bin/su", "/system/xbin/su", "/sbin/su", "/su/bin/su",
        "/system/bin/magisk", "/system/xbin/magisk", "/data/adb/magisk",
    )

    private fun rootDetected(): Boolean = rootPaths.any { File(it).exists() } ||
        File("/data/adb/modules").exists()

    private fun tracerAttached(): Boolean = runCatching {
        val line = File("/proc/self/status").readText().lineSequence()
            .firstOrNull { it.startsWith("TracerPid:") } ?: return false
        line.substringAfter(':').trim().toIntOrNull()?.let { it != 0 } == true
    }.getOrDefault(false)

    private fun hookDetected(): Boolean = runCatching {
        val maps = File("/proc/self/maps").readText()
        listOf("frida", "xposed", "lsposed", "substrate").any { maps.contains(it, ignoreCase = true) }
    }.getOrDefault(false)

    private fun emulatorOrTestBuild(): Boolean {
        if (Build.TAGS?.contains("test-keys") == true) return true
        val hardware = Build.HARDWARE.orEmpty().lowercase()
        return hardware.contains("goldfish") || hardware.contains("ranchu") || hardware.contains("vbox86")
    }
}
