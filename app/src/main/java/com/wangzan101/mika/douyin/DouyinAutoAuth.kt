package com.wangzan101.mika.douyin

import android.content.Context
import android.content.Intent
import android.net.Uri
import com.wangzan101.mika.cap.phone.a11y.ScreenAccessibility
import com.wangzan101.mika.task.ReminderLog
import kotlinx.coroutines.delay
import kotlinx.coroutines.withContext
import kotlinx.coroutines.Dispatchers

/**
 * 自动授权:不用相机、不用第二台设备。
 *
 * 官方 CLI 登录时会给出一个确认链接(verification_url)。把这条链接塞进**抖音自己的 webview**
 * 打开,抖音会用当前登录的账号直接弹「登录抖音CLI · 确认登录」——点一下,这场登录就完成了。
 * 实测(2026-12-04)走通过,而"存图到相册再用扫一扫识别"走不通(抖音把它当普通图片)。
 *
 * 依赖:抖音 App 已登录、无障碍连着(要用它点「确认登录」)、屏幕亮着。
 */
object DouyinAutoAuth {

    private const val DOUYIN_PKG = "com.ss.android.ugc.aweme"

    suspend fun run(context: Context, onStep: (String) -> Unit = {}): Boolean =
        runCatching { runInner(context, onStep) }.getOrElse { e ->
            ReminderLog.append(
                context.applicationContext,
                "douyin autoauth: 异常 " + (e.message ?: e.javaClass.simpleName),
            )
            onStep("自动授权出错:" + (e.message ?: e.javaClass.simpleName))
            false
        }

    private suspend fun runInner(context: Context, onStep: (String) -> Unit): Boolean {
        val app = context.applicationContext
        val client = DouyinClient(app)

        fun log(line: String) = ReminderLog.append(app, "douyin autoauth: " + line)

        val a11y = ScreenAccessibility.instance.value
        if (a11y == null) {
            log("无障碍没连上,没法自动点确认")
            onStep("无障碍没连上,自动授权需要它来点「确认登录」")
            return false
        }

        val began = runCatching { client.loginBegin() }.getOrElse {
            log("begin 失败 " + it.message)
            onStep("让电脑生成登录链接失败:" + (it.message ?: ""))
            return false
        }
        if (!began.hasQr) {
            // 授权还有效时 CLI 直接复用,没有链接要开
            log("不需要授权(reused=" + began.reused + ")")
            onStep(if (began.reused) "当前授权还有效,不用重新登录" else "电脑没给出登录链接")
            return false
        }
        val url = began.verificationUrl
        if (url.isNullOrBlank()) {
            log("没有 verification_url,只能扫码")
            onStep("这台电脑的 CLI 没给确认链接,只能扫码")
            return false
        }
        log("打开抖音确认页 url_len=" + url.length)
        onStep("正在抖音里打开确认页…")

        // 1) 交给抖音的 webview 打开
        val opened = runCatching {
            val intent = Intent(Intent.ACTION_VIEW, Uri.parse("snssdk1128://webview?url=" + Uri.encode(url)))
                .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            a11y.startActivity(intent)
            true
        }.getOrDefault(false)
        if (!opened) {
            log("打不开抖音 webview")
            onStep("打不开抖音,确认它装在这台手机上")
            return false
        }

        // 2) 等「确认登录」出现并点它(最多 25 秒)
        onStep("等抖音显示「确认登录」…")
        val displayId = 0
        var tapped = false
        var waited = 0
        while (!tapped && waited < 25) {
            delay(1000)
            waited++
            runCatching {
                val root = a11y.rootInActiveWindow
                if (root != null && root.packageName?.toString() == DOUYIN_PKG) {
                    val node = findConfirm(root, 0)
                    if (node != null) {
                        val r = android.graphics.Rect()
                        node.getBoundsInScreen(r)
                        a11y.taps(displayId, r.centerX().toFloat(), r.centerY().toFloat(), 1, 60, 0)
                        tapped = true
                        log("点了确认登录 at=(" + r.centerX() + "," + r.centerY() + ") 第 " + waited + " 秒")
                    }
                }
            }.onFailure { log("找按钮出错 " + it.message) }
        }
        if (!tapped) {
            log("25 秒内没找到「确认登录」")
            onStep("抖音里没出现「确认登录」按钮,可能没登录抖音或版本不同")
            return false
        }

        // 3) 收尾:让 CLI 确认这次登录
        onStep("抖音已确认,正在收尾…")
        repeat(6) { i ->
            delay(1500)
            val r = runCatching { client.loginComplete() }.getOrDefault("error")
            log("complete#" + (i + 1) + " -> " + r)
            if (r == "success") {
                onStep("授权成功")
                return true
            }
        }
        onStep("抖音点了确认,但电脑那边没确认成功,稍后再试")
        return false
    }

    /** 在抖音页面里找「确认登录」这类按钮(按文字,不看坐标)。 */
    private fun findConfirm(
        node: android.view.accessibility.AccessibilityNodeInfo,
        depth: Int,
    ): android.view.accessibility.AccessibilityNodeInfo? {
        if (depth > 30) return null
        val text = node.text?.toString()?.trim().orEmpty()
        val desc = node.contentDescription?.toString()?.trim().orEmpty()
        val hit = (text == "确认登录" || text == "確認登錄" || text == "授权登录" || desc == "确认登录")
        if (hit && node.isVisibleToUser) return node
        for (i in 0 until node.childCount) {
            val child = runCatching { node.getChild(i) }.getOrNull() ?: continue
            findConfirm(child, depth + 1)?.let { return it }
        }
        return null
    }
}
