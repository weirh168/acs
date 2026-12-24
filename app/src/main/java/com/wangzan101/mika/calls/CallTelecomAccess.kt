package com.wangzan101.mika.calls

import com.wangzan101.mika.compat.AndroidCompat

import com.wangzan101.mika.R
import com.wangzan101.mika.i18n.tr

import android.Manifest
import android.content.Context
import android.content.pm.PackageManager
import android.os.Build
import android.os.Process
import android.provider.Settings
import android.telecom.TelecomManager
import com.wangzan101.mika.shell.IMikaShell
import com.wangzan101.mika.settings.DialerMode

/** Only modifies Mika's own Telecom registration and single app-op; never changes the dialer. */
internal class CallTelecomAccess(private val context: Context) {
    private val telecom get() = context.getSystemService(TelecomManager::class.java)
    private val journal = context.getSharedPreferences("mika_call_access", Context.MODE_PRIVATE)
    private val pkg = context.packageName.also { check(it.matches(Regex("[A-Za-z0-9_.]+"))) }
    private val user = Process.myUid() / 100_000
    private val boot get() = Settings.Global.getString(context.contentResolver, Settings.Global.BOOT_COUNT)
    @Volatile private var currentBootPrepared = false

    val supported: Boolean
        get() = AndroidCompat.supportsTelecomManageOngoingCalls() && user == 0 &&
            context.packageManager.hasSystemFeature(PackageManager.FEATURE_TELEPHONY)

    fun hasPhonePermissions(): Boolean = listOf(Manifest.permission.READ_PHONE_STATE, Manifest.permission.CALL_PHONE)
        .all { context.checkSelfPermission(it) == PackageManager.PERMISSION_GRANTED }

    fun ready(): Boolean {
        if (!supported || !hasPhonePermissions()) return false
        val preparedHere = currentBootPrepared || boot?.let { it == journal.getString(PREPARED, null) } == true
        // 直接模式:ACS 是系统默认拨号器,通话由 Telecom 直接绑到我们自己的 InCallService,
        // 不依赖 MANAGE_ONGOING_CALLS,也就不需要「电话伴侣」那条 shell 通道。
        return preparedHere && (managePermission() || journal.getBoolean(DIRECT, false))
    }

    private fun managePermission(): Boolean = AndroidCompat.supportsTelecomManageOngoingCalls() &&
        runCatching { telecom?.hasManageOngoingCallsPermission() == true }.getOrDefault(false)

    fun prepare(shell: IMikaShell?): String? {
        if (!supported) return tr(R.string.calls_more_telecom_unsupported)
        if (!hasPhonePermissions()) return tr(R.string.calls_more_telecom_need_permission)
        if (DialerMode.enabled(context)) {
            if (!DialerMode.isDefaultDialer(context)) {
                return tr(R.string.calls_more_dialer_need_default)
            }
            // Default-dialer mode: Telecom binds our InCallService directly. No shell app-op
            // or companion registration is required.
            val saved = journal.edit()
                .putString(PREPARED, boot)
                .putBoolean(DIRECT, true)
                .commit()
            if (!saved) return tr(R.string.calls_more_telecom_save_config_failed)
            currentBootPrepared = true
            return null
        }
        val helper = shell ?: return tr(R.string.calls_more_rt_connect_helper_first)
        val original = readOp(helper) ?: return tr(R.string.calls_more_telecom_read_op_failed)
        val systemDialer = runCatching { telecom?.defaultDialerPackage }.getOrNull()
            ?: return tr(R.string.calls_more_telecom_read_dialer_failed)
        // 有的系统(realme/ColorOS)既不给 shell 改 appop,也没有 add-or-remove-call-companion-app。
        // 如果 ACS 本身就是系统默认拨号器,InCallService 会被 Telecom 直接绑定,这条通道不需要。
        val defaultDialer = systemDialer == pkg
        var directMode = false
        val restoreOp = journal.getString(PREVIOUS_OP, null)
        if (original != "allow") {
            val change = command(helper, "cmd appops set --user $user $pkg MANAGE_ONGOING_CALLS allow")
            val changed = change == CallTelecomCommandOutcome.OK && readOp(helper) == "allow"
            if (changed) {
                if (!journal.edit().putString(PREVIOUS_OP, original).commit()) return tr(R.string.calls_more_telecom_save_prev_op_failed)
            } else if (change == CallTelecomCommandOutcome.SHELL_APP_OPS_DENIED && managePermission()) {
                // 有的系统(realme/部分 ColorOS)不让 shell 改 appop,但 Telecom 经角色已经允许 ACS
                // 管理通话。这种情况照样启用电话伴侣:没有写过 appop,回滚时也就不去还原它。
            } else if (defaultDialer) {
                directMode = true
            } else {
                rollback(shell)
                return change.appOpsFailureMessage
            }
        } else if (!managePermission() && !defaultDialer) {
            return tr(R.string.calls_more_telecom_manage_denied)
        }
        // No public API lists this test override. Reuse external setup when the allow was
        // already granted independently; only remove a registration made by this runtime.
        if (!directMode && (original != "allow" || restoreOp != null || journal.getBoolean(COMPANION, false))) {
            if (!journal.edit().putBoolean(COMPANION, true).commit()) {
                rollback(shell)
                return tr(R.string.calls_more_telecom_save_prev_state_failed)
            }
        if (command(helper, "cmd telecom add-or-remove-call-companion-app $pkg 1") != CallTelecomCommandOutcome.OK) {
                if (defaultDialer) {
                    // 命令缺失但我们是默认拨号器:清掉伴侣登记记录,改走直接模式
                    journal.edit().remove(COMPANION).commit()
                    directMode = true
                } else {
                    rollback(shell)
                    return tr(R.string.calls_more_telecom_register_rejected)
                }
            }
        }
        if (runCatching { telecom?.defaultDialerPackage }.getOrNull() != systemDialer) {
            rollback(shell)
            return tr(R.string.calls_more_telecom_dialer_changed)
        }
        val saved = journal.edit().putString(PREPARED, boot)
            .putBoolean(DIRECT, directMode)
            .commit()
        if (!saved) {
            rollback(shell)
            return tr(R.string.calls_more_telecom_save_config_failed)
        }
        currentBootPrepared = true
        return null
    }

    fun rollback(shell: IMikaShell?): Boolean {
        currentBootPrepared = false
        val disabled = journal.edit().remove(PREPARED).remove(DIRECT).commit()
        if (!journal.getBoolean(COMPANION, false) && !journal.contains(PREVIOUS_OP)) return disabled
        if (shell == null) return false
        var restored = disabled
        if (journal.getBoolean(COMPANION, false)) {
            if (command(shell, "cmd telecom add-or-remove-call-companion-app $pkg 0") == CallTelecomCommandOutcome.OK) {
                if (!journal.edit().remove(COMPANION).commit()) restored = false
            } else restored = false
        }
        val original = journal.getString(PREVIOUS_OP, null)
        if (original != null) {
            val current = readOp(shell)
            val normalized = if (original == "errored") "deny" else original
            // If the user changed the mode themselves after prepare, keep that newer choice.
            val reverted = current != null && (current != "allow" ||
                (command(shell, "cmd appops set --user $user $pkg MANAGE_ONGOING_CALLS $normalized") == CallTelecomCommandOutcome.OK &&
                    readOp(shell) == original))
            if (reverted) {
                if (!journal.edit().remove(PREVIOUS_OP).commit()) restored = false
            } else restored = false
        }
        return restored
    }

    private fun readOp(shell: IMikaShell): String? =
        runCatching { shell.runCommand("cmd appops get --user $user $pkg MANAGE_ONGOING_CALLS") }
            .getOrNull()?.takeIf { it.getInt("exitCode", -1) == 0 }?.getString("output")
            ?.let(CallPolicy::previousAppOpMode)

    private fun command(shell: IMikaShell, command: String): CallTelecomCommandOutcome {
        val result = runCatching { shell.runCommand(command) }.getOrNull() ?: return CallTelecomCommandOutcome.FAILED
        return CallTelecomCommandOutcome.classify(result.getInt("exitCode", -1), result.getString("output").orEmpty())
    }

    private companion object {
        const val PREPARED = "prepared_boot"
        const val PREVIOUS_OP = "previous_call_op"
        const val COMPANION = "owns_companion"
        const val DIRECT = "direct_dialer"
    }
}

/** Only a fixed diagnostic leaves this classifier; shell output is never retained or displayed. */
internal enum class CallTelecomCommandOutcome {
    OK,
    FAILED,
    SHELL_APP_OPS_DENIED;

    val appOpsFailureMessage: String
        get() = when (this) {
            SHELL_APP_OPS_DENIED -> tr(R.string.calls_more_telecom_adb_ops_denied)
            else -> tr(R.string.calls_more_telecom_permission_not_granted)
        }

    companion object {
        private val shellAppOpsDenied = Regex(
            """(?im)^\h*(?:java\.lang\.)?SecurityException:\h*uid\h+2000\h+does not have\h+android\.permission\.MANAGE_APP_OPS_MODES\b""",
        )
        private val commandError = Regex(
            """(?im)^\s*(unknown command|error[: ]|command\[.*]\s*:\s*error|exception|permission denial|securityexception)""",
        )

        fun classify(exitCode: Int, output: String): CallTelecomCommandOutcome = when {
            shellAppOpsDenied.containsMatchIn(output) -> SHELL_APP_OPS_DENIED
            exitCode != 0 || commandError.containsMatchIn(output) -> FAILED
            else -> OK
        }
    }
}
