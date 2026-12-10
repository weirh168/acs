package com.wangzan101.mika.ui

import androidx.compose.foundation.Image
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import com.wangzan101.mika.R
import com.wangzan101.mika.douyin.DouyinClient
import com.wangzan101.mika.douyin.describeUi
import com.wangzan101.mika.i18n.tr
import com.wangzan101.mika.ui.components.FooterNote
import com.wangzan101.mika.ui.components.PageScaffold
import com.wangzan101.mika.ui.components.GroupCard
import com.wangzan101.mika.ui.components.GroupLabel
import com.wangzan101.mika.ui.theme.MikaTheme
import com.wangzan101.mika.ui.theme.MikaType
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import androidx.compose.runtime.rememberCoroutineScope

/**
 * 设置 › 抖音。
 *
 * 抖音官方 CLI 只有电脑版,所以这一页管两件事:告诉 ACS「电脑上的桥在哪」,
 * 以及在授权过期后**直接在手机上出二维码重新扫码**(不然每次过期都得回电脑敲命令)。
 */
@Composable
fun DouyinScreen(onBack: () -> Unit) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val client = remember { DouyinClient(context) }

    var url by remember { mutableStateOf(client.configuredUrl()) }
    var token by remember { mutableStateOf("") }
    var statusLine by remember { mutableStateOf(tr(R.string.misc_ui_douyin_status_untested)) }
    var busy by remember { mutableStateOf(false) }
    var qr by remember { mutableStateOf<android.graphics.Bitmap?>(null) }
    var loginLine by remember { mutableStateOf<String?>(null) }

    suspend fun refresh() {
        val st = withContext(Dispatchers.IO) { client.status() }
        statusLine = st.describeUi()
    }

    LaunchedEffect(Unit) { runCatching { refresh() } }

    PageScaffold(stringResource(R.string.misc_ui_douyin_title), onBack) {
        GroupLabel(stringResource(R.string.misc_ui_douyin_bridge_group))
        GroupCard {
            Column(Modifier.fillMaxWidth().padding(16.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
                Text(statusLine, style = MikaType.Body, color = MikaTheme.colors.ink2)
                OutlinedTextField(
                    value = url,
                    onValueChange = { url = it.trim() },
                    singleLine = true,
                    label = { Text(stringResource(R.string.misc_ui_douyin_url_label)) },
                    modifier = Modifier.fillMaxWidth(),
                )
                OutlinedTextField(
                    value = token,
                    onValueChange = { token = it.trim() },
                    singleLine = true,
                    label = { Text(stringResource(R.string.misc_ui_douyin_token_label)) },
                    modifier = Modifier.fillMaxWidth(),
                )
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    TextButton(enabled = !busy, onClick = {
                        busy = true
                        scope.launch {
                            withContext(Dispatchers.IO) { client.saveConfig(url, token) }
                            runCatching { refresh() }
                            busy = false
                        }
                    }) { Text(stringResource(R.string.misc_ui_douyin_save_and_test)) }
                    TextButton(enabled = !busy, onClick = {
                        busy = true
                        scope.launch { runCatching { refresh() }; busy = false }
                    }) { Text(stringResource(R.string.misc_ui_douyin_test_only)) }
                }
            }
        }

        GroupLabel(stringResource(R.string.misc_ui_douyin_auth_group))
        GroupCard {
            Column(Modifier.fillMaxWidth().padding(16.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
                Text(
                    stringResource(R.string.misc_ui_douyin_auth_hint),
                    style = MikaType.Caption, color = MikaTheme.colors.ink3,
                )
                Row(horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                TextButton(enabled = !busy, onClick = {
                    busy = true
                    qr = null
                    loginLine = tr(R.string.misc_ui_douyin_qr_generating)
                    scope.launch {
                        val began = runCatching { client.loginBegin() }.getOrNull()
                        if (began == null) {
                            loginLine = tr(R.string.misc_ui_douyin_qr_failed)
                            busy = false
                            return@launch
                        }
                        com.wangzan101.mika.task.ReminderLog.append(
                            context,
                            "douyin begin: hasQr=" + began.hasQr + " reused=" + began.reused + " exp=" + began.expiresAt,
                        )
                        if (!began.hasQr) {
                            // 授权还没到期时 CLI 会直接复用登录态,没有二维码可扫
                            loginLine = if (began.reused) {
                                tr(R.string.misc_ui_douyin_auth_still_valid, began.expiresAt?.let { "($it)" } ?: "")
                            } else {
                                tr(R.string.misc_ui_douyin_no_qr_retry)
                            }
                            busy = false
                            return@launch
                        }
                        val bytes = runCatching { client.loginQrPng() }.getOrNull()
                        if (bytes == null) {
                            loginLine = tr(R.string.misc_ui_douyin_qr_image_failed)
                            busy = false
                            return@launch
                        }
                        qr = withContext(Dispatchers.Default) {
                            android.graphics.BitmapFactory.decodeByteArray(bytes, 0, bytes.size)
                        }
                        loginLine = tr(R.string.misc_ui_douyin_scan_hint)
                        // 轮询:扫完授权后 CLI 那边会变成 success
                        repeat(60) {
                            delay(2000)
                            val r = runCatching { client.loginComplete() }.getOrDefault("error")
                            if (r == "success") {
                                loginLine = tr(R.string.misc_ui_douyin_auth_ok)
                                runCatching { refresh() }
                                busy = false
                                return@launch
                            }
                        }
                        loginLine = tr(R.string.misc_ui_douyin_timeout)
                        busy = false
                    }
                }) { Text(stringResource(R.string.misc_ui_douyin_scan_login)) }
                TextButton(enabled = !busy, onClick = {
                    busy = true
                    scope.launch {
                        val ok = runCatching { client.logout() }.getOrDefault(false)
                        loginLine = if (ok) tr(R.string.misc_ui_douyin_signed_out) else tr(R.string.misc_ui_douyin_signout_failed)
                        qr = null
                        busy = false
                        runCatching { refresh() }
                    }
                }) { Text(stringResource(R.string.misc_ui_douyin_signout)) }
                }
                TextButton(enabled = !busy, onClick = {
                    busy = true
                    qr = null
                    scope.launch {
                        val ok = com.wangzan101.mika.douyin.DouyinAutoAuth.run(context) { step ->
                            loginLine = step
                        }
                        loginLine = if (ok) tr(R.string.misc_ui_douyin_auth_ok_auto) else loginLine
                        busy = false
                        runCatching { refresh() }
                    }
                }) { Text(stringResource(R.string.misc_ui_douyin_auto_auth)) }
                loginLine?.let { Text(it, style = MikaType.Caption, color = MikaTheme.colors.ink2) }
                qr?.let { bmp ->
                    Image(
                        bitmap = bmp.asImageBitmap(),
                        contentDescription = stringResource(R.string.misc_ui_douyin_qr_desc),
                        modifier = Modifier.size(240.dp).padding(top = 4.dp),
                    )
                }
            }
        }

        FooterNote(
            stringResource(R.string.misc_ui_douyin_footer),
        )
    }
}
