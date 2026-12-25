package com.wangzan101.mika.setup

import android.Manifest
import android.app.Activity
import android.app.role.RoleManager
import android.content.Intent
import android.content.pm.PackageManager
import android.os.Build
import android.os.Bundle
import android.telecom.TelecomManager
import androidx.activity.ComponentActivity
import androidx.lifecycle.lifecycleScope
import com.wangzan101.mika.MikaApp
import com.wangzan101.mika.R
import kotlinx.coroutines.launch
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive

/** Transparent driver for ACS-1's automatic permission/role/call setup. */
class AutoSetupActivity : ComponentActivity() {
    private var waitingRole = false
    private var started = false
    private var roleOnly = false

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        roleOnly = intent.getBooleanExtra(EXTRA_ROLE_ONLY, false)
        AutoSetup.setActive(this, true)
        lifecycleScope.launch {
            while (isActive) {
                runCatching {
                    com.wangzan101.mika.cap.phone.a11y.ScreenAccessibility.instance.value
                        ?.let { AutoSetup.poll(it) }
                }
                delay(500)
            }
        }
        if (roleOnly) {
            requestDialerRoleIfNeeded()
            return
        }
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            requestPermissionsIfNeeded()
        } else {
            requestPermissionsIfNeeded()
        }
    }

    private fun neededPermissions(): List<String> = buildList {
        add(Manifest.permission.READ_PHONE_STATE)
        add(Manifest.permission.CALL_PHONE)
        add(Manifest.permission.READ_CALL_LOG)
        add(Manifest.permission.ANSWER_PHONE_CALLS)
        add(Manifest.permission.RECORD_AUDIO)
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) add(Manifest.permission.POST_NOTIFICATIONS)
    }

    private fun requestPermissionsIfNeeded() {
        val missing = neededPermissions().filter {
            checkSelfPermission(it) != PackageManager.PERMISSION_GRANTED
        }
        if (missing.isNotEmpty()) {
            requestPermissions(missing.toTypedArray(), REQUEST_PERMISSIONS)
        } else {
            requestDialerRoleIfNeeded()
        }
    }

    private fun requestDialerRoleIfNeeded() {
        if (started) return
        val telecom = getSystemService(TelecomManager::class.java)
        if (telecom?.defaultDialerPackage == packageName) {
            complete()
            return
        }
        val role = getSystemService(RoleManager::class.java)
        if (role != null && role.isRoleAvailable(RoleManager.ROLE_DIALER)) {
            waitingRole = true
            startActivityForResult(role.createRequestRoleIntent(RoleManager.ROLE_DIALER), REQUEST_DIALER)
        } else {
            complete()
        }
    }

    override fun onRequestPermissionsResult(requestCode: Int, permissions: Array<String>, grantResults: IntArray) {
        super.onRequestPermissionsResult(requestCode, permissions, grantResults)
        if (requestCode == REQUEST_PERMISSIONS) requestDialerRoleIfNeeded()
    }

    @Deprecated("Activity result API kept for the transparent setup flow")
    override fun onActivityResult(requestCode: Int, resultCode: Int, data: Intent?) {
        super.onActivityResult(requestCode, resultCode, data)
        if (requestCode == REQUEST_DIALER) {
            waitingRole = false
            complete()
        }
    }

    private fun complete() {
        if (started) return
        started = true
        if (roleOnly) {
            finish()
            return
        }
        val app = application as? MikaApp ?: run { finish(); return }
        lifecycleScope.launch {
            val runtime = app.calls
            runCatching {
                runtime.settings.save(
                    runtime.settings.state.value.copy(enabled = true, autoAnswer = true),
                )
                // 自动接听还要求当前音色连接已测试，否则后台待命会被拒绝。
                runtime.testVoiceProfile(runtime.settings.state.value.activeVoiceProfileId)
                // 先记录用户授权位：即使内置助手稍后才连上，CSS 也会在可见时自动拉起待命。
                runtime.settings.authorizeBackgroundStandby()
                runtime.prepare()
                runtime.setAudioVerified(true)
                runtime.startBackgroundStandby()
                app.phone.setupPrompt.markGuideSeen()
            }
            AutoSetup.finish(this@AutoSetupActivity)
            android.widget.Toast.makeText(
                this@AutoSetupActivity,
                "ACS-1 自动配置完成",
                android.widget.Toast.LENGTH_SHORT,
            ).show()
            startActivity(
                Intent(this@AutoSetupActivity, com.wangzan101.mika.ui.MainActivity::class.java)
                    .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TASK),
            )
            finish()
        }
    }

    override fun onDestroy() {
        AutoSetup.setActive(this, false)
        super.onDestroy()
    }

    companion object {
        const val EXTRA_ROLE_ONLY = "role_only"
        const val REQUEST_PERMISSIONS = 9102
        const val REQUEST_DIALER = 9103
    }
}
