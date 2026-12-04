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
import androidx.compose.ui.unit.dp
import com.wangzan101.mika.douyin.DouyinClient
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
    var statusLine by remember { mutableStateOf("还没测过连接") }
    var busy by remember { mutableStateOf(false) }
    var qr by remember { mutableStateOf<android.graphics.Bitmap?>(null) }
    var loginLine by remember { mutableStateOf<String?>(null) }

    suspend fun refresh() {
        val st = withContext(Dispatchers.IO) { client.status() }
        statusLine = st.describe()
    }

    LaunchedEffect(Unit) { runCatching { refresh() } }

    PageScaffold("抖音", onBack) {
        GroupLabel("连接电脑上的抖音桥")
        GroupCard {
            Column(Modifier.fillMaxWidth().padding(16.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
                Text(statusLine, style = MikaType.Body, color = MikaTheme.colors.ink2)
                OutlinedTextField(
                    value = url,
                    onValueChange = { url = it.trim() },
                    singleLine = true,
                    label = { Text("电脑地址,例如 http://192.168.1.6:8788") },
                    modifier = Modifier.fillMaxWidth(),
                )
                OutlinedTextField(
                    value = token,
                    onValueChange = { token = it.trim() },
                    singleLine = true,
                    label = { Text("桥的令牌(电脑上 ~/.dsh-douyin-bridge/token.txt)") },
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
                    }) { Text("保存并测试") }
                    TextButton(enabled = !busy, onClick = {
                        busy = true
                        scope.launch { runCatching { refresh() }; busy = false }
                    }) { Text("只测连接") }
                }
            }
        }

        GroupLabel("授权")
        GroupCard {
            Column(Modifier.fillMaxWidth().padding(16.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
                Text(
                    "官方 CLI 的登录只有一天,过期后在这里重新扫码即可,不用回电脑敲命令。",
                    style = MikaType.Caption, color = MikaTheme.colors.ink3,
                )
                Row(horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                TextButton(enabled = !busy, onClick = {
                    busy = true
                    qr = null
                    loginLine = "正在生成二维码…"
                    scope.launch {
                        val began = runCatching { client.loginBegin() }.getOrNull()
                        if (began == null) {
                            loginLine = "生成失败:先确认电脑上的桥在跑、令牌对得上"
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
                                "当前授权还有效" + (began.expiresAt?.let { "($it)" } ?: "") +
                                    ",不需要重新扫码。要换号或强制重登,先点右边的「退出授权」。"
                            } else {
                                "这次没拿到二维码,再点一次试试"
                            }
                            busy = false
                            return@launch
                        }
                        val bytes = runCatching { client.loginQrPng() }.getOrNull()
                        if (bytes == null) {
                            loginLine = "取不到二维码图片"
                            busy = false
                            return@launch
                        }
                        qr = withContext(Dispatchers.Default) {
                            android.graphics.BitmapFactory.decodeByteArray(bytes, 0, bytes.size)
                        }
                        loginLine = "用抖音 App 扫下面的二维码(约 14 分钟内有效),扫完不用点,这里会自动确认"
                        // 轮询:扫完授权后 CLI 那边会变成 success
                        repeat(60) {
                            delay(2000)
                            val r = runCatching { client.loginComplete() }.getOrDefault("error")
                            if (r == "success") {
                                loginLine = "授权成功"
                                runCatching { refresh() }
                                busy = false
                                return@launch
                            }
                        }
                        loginLine = "等太久了,没等到扫码。重新点一次上面的按钮再来。"
                        busy = false
                    }
                }) { Text("重新扫码登录") }
                TextButton(enabled = !busy, onClick = {
                    busy = true
                    scope.launch {
                        val ok = runCatching { client.logout() }.getOrDefault(false)
                        loginLine = if (ok) "已退出当前授权,现在点「重新扫码登录」会出二维码" else "退出失败,看下电脑上的桥"
                        qr = null
                        busy = false
                        runCatching { refresh() }
                    }
                }) { Text("退出授权") }
                }
                TextButton(enabled = !busy, onClick = {
                    busy = true
                    qr = null
                    scope.launch {
                        val ok = com.wangzan101.mika.douyin.DouyinAutoAuth.run(context) { step ->
                            loginLine = step
                        }
                        loginLine = if (ok) "授权成功(全程没扫码)" else loginLine
                        busy = false
                        runCatching { refresh() }
                    }
                }) { Text("自动授权(不用扫码)") }
                loginLine?.let { Text(it, style = MikaType.Caption, color = MikaTheme.colors.ink2) }
                qr?.let { bmp ->
                    Image(
                        bitmap = bmp.asImageBitmap(),
                        contentDescription = "抖音登录二维码",
                        modifier = Modifier.size(240.dp).padding(top = 4.dp),
                    )
                }
            }
        }

        FooterNote(
            "抖音能力是只读的:能看资料、作品和评论。发布作品和发评论还没接,那要每次先给你看方案再发。",
        )
    }
}
