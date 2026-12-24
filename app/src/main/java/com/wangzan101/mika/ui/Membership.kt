package com.wangzan101.mika.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.wangzan101.mika.BuildConfig
import com.wangzan101.mika.R
import com.wangzan101.mika.i18n.tr
import com.wangzan101.mika.ui.theme.MikaTheme
import com.wangzan101.mika.settings.LicenseCode
import com.wangzan101.mika.settings.LicensePlan
import com.wangzan101.mika.settings.LicenseResult
import com.wangzan101.mika.settings.LicenseStore

/** 会员弹窗:当前授权、本机设备码、激活码输入。 */
@Composable
fun MembershipDialog(forced: Boolean = false, onDismiss: () -> Unit, onActivated: () -> Unit = {}) {
    val c = MikaTheme.colors
    val context = LocalContext.current
    val store = remember(context) { LicenseStore(context) }
    var license by remember { mutableStateOf(store.load()) }
    var input by remember { mutableStateOf("") }
    var message by remember { mutableStateOf<String?>(null) }
    val device = remember(context) { LicenseCode.deviceFingerprint(context) }

    androidx.compose.ui.window.Dialog(onDismissRequest = { if (!forced) onDismiss() }) {
        androidx.compose.material3.Surface(shape = RoundedCornerShape(18.dp), color = c.surface) {
            Column(Modifier.padding(18.dp)) {
                Text(
                    if (forced) stringResource(R.string.ui_misc_license_needed) else stringResource(R.string.ui_misc_license_title),
                    fontSize = 16.sp, color = c.ink, fontWeight = FontWeight.Medium,
                )
                if (forced) {
                    Text(
                        stringResource(R.string.ui_misc_license_needed_body),
                        fontSize = 12.sp, color = c.ink2, modifier = Modifier.padding(top = 6.dp),
                    )
                }

                val lic = license
                val statusText = when {
                    lic == null -> stringResource(R.string.ui_misc_license_state_none)
                    !lic.active() -> stringResource(R.string.ui_misc_license_state_expired)
                    lic.plan == LicensePlan.Trial -> stringResource(R.string.ui_misc_license_state_trial)
                    lic.plan == LicensePlan.Monthly -> stringResource(R.string.ui_misc_license_state_monthly)
                    else -> stringResource(R.string.ui_misc_license_state_pro)
                }
                Text(
                    statusText,
                    fontSize = 13.sp,
                    color = if (lic?.active() == true) c.ok else c.ink2,
                    modifier = Modifier.padding(top = 8.dp).testTag("license-status"),
                )
                if (lic?.active() == true) {
                    val modelChoice = stringResource(
                        when {
                            lic.plan == LicensePlan.Trial -> R.string.ui_misc_license_model_locked
                            lic.canPickModel() -> R.string.ui_misc_license_model_any
                            else -> R.string.ui_misc_license_model_agnes_only
                        },
                    )
                    Text(
                        stringResource(R.string.ui_misc_license_remaining_days, lic.daysLeft(), modelChoice),
                        fontSize = 11.sp, color = c.ink3, modifier = Modifier.padding(top = 2.dp),
                    )
                }

                Row(
                    Modifier.fillMaxWidth().padding(top = 12.dp)
                        .background(c.greySoft, RoundedCornerShape(10.dp))
                        .padding(horizontal = 12.dp, vertical = 10.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Text(stringResource(R.string.ui_misc_license_device_code), fontSize = 12.sp, color = c.ink2)
                    Text(
                        device,
                        fontSize = 15.sp, color = c.ink, fontWeight = FontWeight.Medium,
                        modifier = Modifier.padding(start = 10.dp).testTag("device-code"),
                    )
                    Text(
                        stringResource(R.string.ui_misc_license_send_to_author),
                        fontSize = 10.sp, color = c.ink3, modifier = Modifier.padding(start = 6.dp),
                    )
                }

                Text(
                    stringResource(R.string.ui_misc_license_code_label),
                    fontSize = 12.sp, color = c.ink2, modifier = Modifier.padding(top = 14.dp),
                )
                androidx.compose.material3.OutlinedTextField(
                    value = input,
                    onValueChange = { input = it },
                    singleLine = true,
                    placeholder = { Text(stringResource(R.string.ui_misc_license_code_hint), fontSize = 11.sp) },
                    modifier = Modifier.fillMaxWidth().padding(top = 6.dp).testTag("license-input"),
                )
                androidx.compose.material3.Button(
                    onClick = {
                        val r = store.activate(input)
                        message = when (r) {
                            is LicenseResult.Ok -> tr(R.string.ui_misc_license_ok)
                            LicenseResult.BadFormat -> tr(R.string.ui_misc_license_bad_format)
                            LicenseResult.BadSignature -> tr(R.string.ui_misc_license_bad_signature)
                            LicenseResult.WrongDevice -> tr(R.string.ui_misc_license_wrong_device)
                            LicenseResult.Expired -> tr(R.string.ui_misc_license_code_expired)
                        }
                        if (r is LicenseResult.Ok) {
                            license = r.license
                            // 强制门控来自 ChatScreen 的一次性状态；激活成功后立刻收起，
                            // 不必让用户再杀进程/重启才能进入对话。
                            onActivated()
                        }
                    },
                    modifier = Modifier.padding(top = 10.dp).testTag("activate-button"),
                ) { Text(stringResource(R.string.ui_misc_license_activate), fontSize = 13.sp) }
                message?.let {
                    Text(it, fontSize = 11.sp, color = c.ink2, modifier = Modifier.padding(top = 8.dp).testTag("license-message"))
                }

                Text(
                    stringResource(R.string.ui_misc_license_plans),
                    fontSize = 10.sp, color = c.ink3, modifier = Modifier.padding(top = 14.dp),
                )

                if (!forced) {
                    Text(
                        stringResource(R.string.ui_misc_common_close),
                        fontSize = 13.sp, color = c.accent,
                        modifier = Modifier
                            .align(Alignment.End)
                            .padding(top = 12.dp)
                            .clickable { onDismiss() }
                            .padding(horizontal = 10.dp, vertical = 6.dp),
                    )
                }
            }
        }
    }
}

/** 当前能不能自己选模型:没授权或试用/10 元档都只能留在 AGNES。 */
fun canPickModelNow(context: android.content.Context): Boolean {
    // 管理员机不设限:本机永远可以自选模型
    if (isAdminDevice(context)) return true
    val lic = LicenseStore(context).load() ?: return false
    return lic.active() && lic.canPickModel()
}

/** 当前能不能使用内置固定模型：年会员必须自定义模型，不能用固定模型。 */
fun canUseBuiltInModelNow(context: android.content.Context): Boolean {
    if (isAdminDevice(context)) return true
    val lic = LicenseStore(context).load() ?: return true
    return !lic.active() || lic.canUseBuiltInModel()
}

/** 是不是 AGNES 系的模型(低档位唯一可用)。 */
fun isAgnesModel(providerId: String, model: String): Boolean {
    val t = (providerId + " " + model).lowercase()
    return t.contains("agnes")
}

/** 管理员机(显示「管理员 · 生成激活码」,不受会员限制)。换机时改这里。 */
val ADMIN_DEVICES = if (BuildConfig.ADMIN_BYPASS) setOf("BE1CF3", "EDCEE4") else emptySet()

/** 作者自用的这个包:整包按管理员机运行,会员功能不再参与判断(发出去的分支把它改成 false 即可)。 */
val ADMIN_FOR_THIS_BUILD = BuildConfig.ADMIN_BYPASS

/** 当前设备是不是管理员机。 */
fun isAdminDevice(context: android.content.Context): Boolean {
    if (ADMIN_FOR_THIS_BUILD) return true
    // 三道门:设备指纹对得上、安装包签名没被改过、没有调试器附着
    if (LicenseCode.deviceFingerprint(context) !in ADMIN_DEVICES) return false
    if (!com.wangzan101.mika.settings.Integrity.trusted(context)) return false
    if (android.os.Debug.isDebuggerConnected()) return false
    return true
}

/** 管理员口令。改这里即可换口令(明文写在 APK 内,只能挡住普通用户)。 */
private const val ADMIN_PASSWORD = "acs-admin-2026"

/** 管理员:在本机按目标设备码生成激活码。 */
@Composable
fun AdminCodeDialog(isAdmin: Boolean, onDismiss: () -> Unit) {
    val c = MikaTheme.colors
    val context = LocalContext.current
    var pwd by remember { mutableStateOf("") }
    var unlocked by remember { mutableStateOf(isAdmin) }
    var device by remember { mutableStateOf("") }
    var plan by remember { mutableStateOf(LicensePlan.Monthly) }
    var days by remember { mutableStateOf("30") }
    var result by remember { mutableStateOf<String?>(null) }

    androidx.compose.ui.window.Dialog(onDismissRequest = onDismiss) {
        androidx.compose.material3.Surface(shape = RoundedCornerShape(18.dp), color = c.surface) {
            Column(Modifier.padding(18.dp)) {
                Text(
                    stringResource(R.string.ui_misc_admin_title),
                    fontSize = 16.sp, color = c.ink, fontWeight = FontWeight.Medium,
                )

                if (!unlocked) {
                    Text(
                        stringResource(R.string.ui_misc_admin_password_prompt),
                        fontSize = 12.sp, color = c.ink2, modifier = Modifier.padding(top = 10.dp),
                    )
                    androidx.compose.material3.OutlinedTextField(
                        value = pwd, onValueChange = { pwd = it }, singleLine = true,
                        modifier = Modifier.fillMaxWidth().padding(top = 6.dp).testTag("admin-pwd"),
                    )
                    androidx.compose.material3.Button(
                        onClick = { if (pwd == ADMIN_PASSWORD) unlocked = true else result = tr(R.string.ui_misc_admin_password_wrong) },
                        modifier = Modifier.padding(top = 8.dp).testTag("admin-unlock"),
                    ) { Text(stringResource(R.string.ui_misc_admin_enter), fontSize = 13.sp) }
                } else {
                    Text(
                        stringResource(R.string.ui_misc_admin_device_prompt),
                        fontSize = 12.sp, color = c.ink2, modifier = Modifier.padding(top = 10.dp),
                    )
                    androidx.compose.material3.OutlinedTextField(
                        value = device, onValueChange = { device = it.uppercase() }, singleLine = true,
                        placeholder = { Text(stringResource(R.string.ui_misc_admin_device_hint), fontSize = 11.sp) },
                        modifier = Modifier.fillMaxWidth().padding(top = 6.dp).testTag("admin-device"),
                    )
                    Row(Modifier.padding(top = 12.dp)) {
                        listOf(LicensePlan.Trial, LicensePlan.Monthly, LicensePlan.Pro).forEach { p ->
                            val label = when (p) {
                                LicensePlan.Trial -> tr(R.string.ui_misc_admin_plan_trial)
                                LicensePlan.Monthly -> tr(R.string.ui_misc_admin_plan_monthly)
                                LicensePlan.Pro -> tr(R.string.ui_misc_admin_plan_pro)
                            }
                            Text(
                                label,
                                fontSize = 12.sp,
                                color = if (plan == p) c.surface else c.ink2,
                                modifier = Modifier
                                    .padding(end = 8.dp)
                                    .background(if (plan == p) c.accent else c.greySoft, RoundedCornerShape(8.dp))
                                    .clickable {
                                        plan = p
                                        days = when (p) {
                                            LicensePlan.Trial -> "15"
                                            LicensePlan.Monthly -> "30"
                                            LicensePlan.Pro -> "365"
                                        }
                                    }
                                    .padding(horizontal = 10.dp, vertical = 6.dp),
                            )
                        }
                    }
                    Text(
                        stringResource(R.string.ui_misc_admin_days),
                        fontSize = 12.sp, color = c.ink2, modifier = Modifier.padding(top = 10.dp),
                    )
                    androidx.compose.material3.OutlinedTextField(
                        value = days, onValueChange = { days = it.filter { ch -> ch.isDigit() } }, singleLine = true,
                        modifier = Modifier.fillMaxWidth().padding(top = 6.dp).testTag("admin-days"),
                    )
                    androidx.compose.material3.Button(
                        onClick = {
                            val d = days.toIntOrNull() ?: 0
                            result = if (device.length != 6 || d <= 0) {
                                tr(R.string.ui_misc_admin_invalid_input)
                            } else {
                                LicenseCode.generate(device, plan, d)
                            }
                        },
                        modifier = Modifier.padding(top = 10.dp).testTag("admin-generate"),
                    ) { Text(stringResource(R.string.ui_misc_admin_generate), fontSize = 13.sp) }
                }

                result?.let {
                    Text(it, fontSize = 12.sp, color = c.ink, modifier = Modifier.padding(top = 10.dp).testTag("admin-result"))
                    if (it.length > 20) {
                        Text(
                            stringResource(R.string.ui_misc_admin_copy), fontSize = 12.sp, color = c.accent,
                            modifier = Modifier.padding(top = 4.dp).clickable {
                                val cm = context.getSystemService(android.content.Context.CLIPBOARD_SERVICE) as android.content.ClipboardManager
                                cm.setPrimaryClip(android.content.ClipData.newPlainText("code", it))
                                android.widget.Toast.makeText(context, tr(R.string.ui_misc_admin_copied), android.widget.Toast.LENGTH_SHORT).show()
                            }.padding(vertical = 4.dp),
                        )
                    }
                }

                Text(
                    stringResource(R.string.ui_misc_common_close), fontSize = 13.sp, color = c.accent,
                    modifier = Modifier.align(Alignment.End).padding(top = 12.dp)
                        .clickable { onDismiss() }.padding(horizontal = 10.dp, vertical = 6.dp),
                )
            }
        }
    }
}
