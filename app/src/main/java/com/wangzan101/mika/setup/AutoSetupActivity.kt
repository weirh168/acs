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

/** Transparent driver for ACS-1's automatic permission/role/call setup. */
class AutoSetupActivity : ComponentActivity() {
    private var waitingRole = false
    private var started = false

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        AutoSetup.setActive(this, true)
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
        val app = application as? MikaApp ?: run { finish(); return }
        lifecycleScope.launch {
            val runtime = app.calls
            runCatching {
                runtime.settings.save(
                    runtime.settings.state.value.copy(enabled = true, autoAnswer = true),
                )
                runtime.prepare()
                runtime.setAudioVerified(true)
                runtime.startBackgroundStandby()
            }
            AutoSetup.finish(this@AutoSetupActivity)
            android.widget.Toast.makeText(
                this@AutoSetupActivity,
                "ACS-1 自动配置完成",
                android.widget.Toast.LENGTH_SHORT,
            ).show()
            finish()
        }
    }

    override fun onDestroy() {
        AutoSetup.setActive(this, false)
        super.onDestroy()
    }

    private companion object {
        const val REQUEST_PERMISSIONS = 9102
        const val REQUEST_DIALER = 9103
    }
}
