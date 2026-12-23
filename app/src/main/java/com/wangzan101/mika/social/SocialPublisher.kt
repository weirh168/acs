package com.wangzan101.mika.social

import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.os.Environment
import android.content.Intent
import android.graphics.Path
import android.graphics.Rect
import android.net.Uri
import android.os.Bundle
import android.view.accessibility.AccessibilityNodeInfo
import androidx.core.content.FileProvider
import com.wangzan101.mika.MikaApp
import com.wangzan101.mika.cap.phone.a11y.ScreenAccessibility
import com.wangzan101.mika.core.social.SocialPublishRequest
import com.wangzan101.mika.task.ReminderLog
import kotlinx.coroutines.delay
import kotlinx.coroutines.withTimeoutOrNull
import java.io.File

/**
 * 小红书/快手/视频号/B站/公众号的专用发布实现。
 *
 * 小红书、快手有系统分享到发布页的入口，走分享 + 无障碍预填；
 * B站、视频号走 App 的文字锚点导航；公众号打开内置浏览器后台（网页编辑仍需登录/网页工具完成）。
 * 所有平台都支持 publish=false 的“只打开并预填”，绝不在默认情况下点发布。
 */
object SocialPublisher {
    private data class Spec(
        val id: String,
        val label: String,
        val pkg: String?,
        val shareActivityHint: String? = null,
        val profileTabs: List<String> = listOf("我", "我的"),
    )

    private val SPECS = mapOf(
        "xiaohongshu" to Spec(
            "xiaohongshu", "小红书", "com.xingin.xhs", "RouterPageActivity",
            listOf("我", "我的"),
        ),
        "kuaishou" to Spec(
            "kuaishou", "快手", "com.smile.gifmaker", "UriRouter",
            listOf("我", "我的"),
        ),
        "shipinhao" to Spec(
            "shipinhao", "视频号", "com.tencent.mm", null,
            listOf("我", "我的"),
        ),
        "bilibili" to Spec(
            "bilibili", "B站", "tv.danmaku.bili", null,
            listOf("我的", "我"),
        ),
        "gongzhonghao" to Spec("gongzhonghao", "公众号", null),
    )

    private val IMAGE_EXT = setOf("jpg", "jpeg", "png", "webp", "gif", "bmp")
    private val VIDEO_EXT = setOf("mp4", "mov", "m4v", "webm")
    private val PUBLISH_ANCHORS = listOf("发布笔记", "发作品", "发表视频", "立即发布", "发布", "发表", "投稿", "提交")

    suspend fun publish(context: Context, request: SocialPublishRequest): String {
        val spec = SPECS[request.platform] ?: return "未知的平台:${request.platform}"
        if (spec.id == "gongzhonghao") return publishGongzhonghao(context, request)
        val app = context.applicationContext
        if (!installed(app, spec.pkg!!)) return "这台手机没装${spec.label}"

        if (request.media.isNotEmpty()) {
            val shared = shareToApp(app, spec, request)
            if (shared != null) {
                delay(1800)
                return fillAndMaybePublish(app, spec, request, shared)
            }
        }
        if (!ensureForeground(app, spec.pkg)) return "${spec.label}没能到前台,我停下没动"
        if (!openCompose(app, spec)) {
            SocialPublishLog.append(app, spec.id, request.title, request.media, "未进入发布页")
            return "已打开${spec.label},但没找到发布入口;请在 App 里手动进入发布页后再试"
        }
        // B站/视频号没有可用的系统分享发布入口:进入 App 后通常还会弹出系统文件选择器。
        // 先尝试按文件名在系统选择器里选,选不到就如实停在这里,不把选择器里的输入框当标题填。
        if ((spec.id == "bilibili" || spec.id == "shipinhao") && request.media.isNotEmpty()) {
            val picked = pickInSystemPicker(request.media.first())
            if (!picked) {
                SocialPublishLog.append(app, spec.id, request.title, request.media, "停在媒体选择器")
                return "已打开${spec.label}发布入口,但没能自动在系统相册选择器里选中「${File(request.media.first()).name}」;" +
                    "请在手机上手动选这个媒体,再决定是否确认发布。"
            }
            delay(1500)
        }
        return fillAndMaybePublish(app, spec, request, "已打开${spec.label}发布入口")
    }

    private suspend fun publishGongzhonghao(context: Context, request: SocialPublishRequest): String {
        val app = context.applicationContext
        // 公众号没有可用的独立发布 App;把标题/正文放到剪贴板,并在 Mika 内置浏览器打开后台。
        val clip = app.getSystemService(ClipboardManager::class.java)
        clip?.setPrimaryClip(ClipData.newPlainText("公众号草稿", request.title + "\n\n" + request.body))
        runCatching {
            (app as? MikaApp)?.selfUi?.requestOpen(
                url = "https://mp.weixin.qq.com/",
                newTab = false,
                show = true,
                note = "公众号图文发布",
            )
        }.onFailure {
            app.startActivity(Intent(Intent.ACTION_VIEW, Uri.parse("https://mp.weixin.qq.com/")).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
        }
        SocialPublishLog.append(app, "gongzhonghao", request.title, request.media, "已打开后台")
        return "已在 Mika 内置浏览器打开公众号后台,标题和正文已放到剪贴板。" +
            "请完成登录后进入「新的创作 → 图文消息」,粘贴并上传图片;发布前需要用户确认。"
    }

    /**
     * 把手机媒体用系统分享交给有发布入口的 App。返回 null 表示这个平台没有可用的分享入口或失败原因已写日志。
     */
    private suspend fun shareToApp(app: Context, spec: Spec, request: SocialPublishRequest): String? {
        fun log(s: String) = ReminderLog.append(app, "social share(${spec.id}): $s")
        val files = request.media.map { File(it) }.filter { it.isFile && it.canRead() }
        if (files.isEmpty()) {
            log("没有可读的媒体文件:${request.media}")
            return null
        }
        val uris = files.mapNotNull { fileUri(app, it) }
        if (uris.isEmpty()) {
            log("拿不到媒体 URI")
            return null
        }
        val mime = if (files.all { it.extension.lowercase() in IMAGE_EXT }) "image/*" else "video/*"
        val multiple = uris.size > 1 && mime == "image/*"
        val base = Intent(if (multiple) Intent.ACTION_SEND_MULTIPLE else Intent.ACTION_SEND).apply {
            type = mime
            if (multiple) putParcelableArrayListExtra(Intent.EXTRA_STREAM, ArrayList(uris))
            else putExtra(Intent.EXTRA_STREAM, uris.first())
            val text = listOf(request.title, request.body).filter { it.isNotBlank() }.joinToString("\n")
            if (text.isNotBlank()) putExtra(Intent.EXTRA_TEXT, text)
            addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION or Intent.FLAG_ACTIVITY_NEW_TASK)
            setPackage(spec.pkg)
        }
        val handlers = runCatching { app.packageManager.queryIntentActivities(base, 0) }.getOrDefault(emptyList())
        if (handlers.isEmpty()) {
            log("没有分享接收者")
            return null
        }
        val hint = spec.shareActivityHint.orEmpty()
        val pick = handlers.firstOrNull { it.activityInfo.name.contains(hint, ignoreCase = true) } ?: handlers.first()
        val explicit = Intent(base).setClassName(pick.activityInfo.packageName, pick.activityInfo.name)
        log("target=${pick.activityInfo.name} handlers=${handlers.map { it.activityInfo.name }}")
        val ok = runCatching { app.startActivity(explicit); true }.getOrDefault(false)
        if (!ok) {
            log("启动分享失败")
            return null
        }
        if (!waitForPackage(app, spec.pkg!!, 18_000)) {
            log("分享后目标 App 未到前台")
            return null
        }
        return "已用系统分享把媒体交给${spec.label}"
    }

    private suspend fun fillAndMaybePublish(
        app: Context,
        spec: Spec,
        request: SocialPublishRequest,
        opened: String,
    ): String {
        val a11y = ScreenAccessibility.instance.value
        if (a11y == null) return "${spec.label}已打开,但无障碍服务没连上,无法自动填字"
        delay(800)
        val filled = fillTexts(a11y, request.title, request.body)
        if (!filled) {
            SocialPublishLog.append(app, spec.id, request.title, request.media, "已打开未填字")
            return "$opened,但当前页没找到可填写的标题/正文输入框。请在${spec.label}里手动填好;我没有点发布。"
        }
        if (!request.publish) {
            SocialPublishLog.append(app, spec.id, request.title, request.media, "已预填")
            return "$opened,标题/正文已预填;**没有点发布**。用户确认后再用 ${spec.id}_publish(publish=true) 提交。"
        }
        // 先处理“下一步/编辑/完成”这类前置步骤,再点真正的发布按钮。
        clickAny(a11y, listOf("下一步", "编辑", "完成"))
        delay(1500)
        var clicked = clickAny(a11y, PUBLISH_ANCHORS)
        if (clicked == null) {
            clickAny(a11y, listOf("下一步", "编辑"))
            delay(1500)
            clicked = clickAny(a11y, PUBLISH_ANCHORS)
        }
        if (clicked == null) {
            SocialPublishLog.append(app, spec.id, request.title, request.media, "已预填未找到发布按钮")
            return "已打开并预填${spec.label},但没找到发布/提交按钮;请手动点发布,我没有冒险乱点。"
        }
        delay(2500)
        SocialPublishLog.append(app, spec.id, request.title, request.media, "已点$clicked")
        return "已点击${spec.label}的「$clicked」并提交;是否真正发出请用 ${spec.id}_verify_publish(title) 核对,不要只看点击成功。"
    }

    /** 没有系统分享时,用文字锚点进入创作/发布页。 */
    private suspend fun openCompose(app: Context, spec: Spec): Boolean {
        val a11y = ScreenAccessibility.instance.value ?: return false
        delay(800)
        if (spec.id == "shipinhao") {
            if (clickAny(a11y, listOf("发现", "Discover")) == null) return false
            delay(1200)
            if (clickAny(a11y, listOf("视频号", "Channels")) == null) return false
            delay(1800)
            if (clickAny(a11y, listOf("发表视频", "发表", "发表作品", "发布", "拍摄", "创作")) != null) {
                delay(1500)
                clickAny(a11y, listOf("相册", "从相册选择", "上传视频", "选择视频"))
                return true
            }
            clickAny(a11y, listOf("我", "个人中心", "创作者中心"))
            delay(1500)
            if (clickAny(a11y, listOf("发表视频", "发表", "发表作品", "发布")) != null) {
                delay(1500)
                clickAny(a11y, listOf("相册", "从相册选择", "上传视频", "选择视频"))
                return true
            }
            return false
        }
        if (spec.id == "bilibili") {
            if (clickAny(a11y, listOf("我的", "我")) == null) return false
            delay(1500)
            if (clickAny(a11y, listOf("投稿", "发布", "创作中心", "上传视频")) == null) return false
            delay(1500)
            clickAny(a11y, listOf("上传视频", "投稿", "发布"))
            return true
        }
        // 小红书/快手无媒体时,在首页找底部发布/拍摄入口。
        return clickAny(a11y, listOf("发布", "拍摄", "创作", "＋", "+")) != null
    }

    suspend fun verify(context: Context, platform: String, title: String): String {
        val spec = SPECS[platform] ?: return "unknown:未知的平台"
        if (spec.id == "gongzhonghao") {
            return "unknown:公众号没有可读取的手机作品列表,请在内置浏览器后台的已发布列表用网页工具核对。"
        }
        val app = context.applicationContext
        if (spec.pkg == null || !installed(app, spec.pkg)) return "unknown:这台手机没装${spec.label}"
        if (!ensureForeground(app, spec.pkg)) return "unknown:${spec.label}没能到前台"
        val a11y = ScreenAccessibility.instance.value ?: return "unknown:无障碍服务没连上"
        delay(1000)
        clickAny(a11y, spec.profileTabs)
        delay(1800)
        clickAny(a11y, listOf("作品", "笔记", "稿件", "视频", "我的作品", "已发布"))
        delay(1200)
        repeat(3) {
            if (hasTextContaining(a11y, title)) return "ok:在${spec.label}当前页看到了标题对得上的作品"
            swipeUp(a11y)
            delay(1200)
        }
        return "unknown:在${spec.label}当前页没看到标题对得上的作品,可能登录失效/还在审核/入口不同,请人工核对"
    }

    suspend fun phoneMedia(context: Context): String {
        val app = context.applicationContext
        val dirs = listOf(
            File(Environment.getExternalStorageDirectory(), "DCIM/Camera").path,
            File(Environment.getExternalStorageDirectory(), "Pictures").path,
            File(Environment.getExternalStorageDirectory(), "Pictures/ACS").path,
            File(Environment.getExternalStorageDirectory(), "Movies").path,
            File(Environment.getExternalStorageDirectory(), "Movies/ACS").path,
            File(Environment.getExternalStorageDirectory(), "Download").path,
            File(Environment.getExternalStorageDirectory(), "DCIM/ScreenRecorder").path,
        )
        val found = mutableListOf<Triple<File, String, Long>>()
        for (path in dirs) {
            val dir = File(path)
            if (!dir.isDirectory) continue
            runCatching {
                dir.listFiles()?.forEach { f ->
                    if (!f.isFile || !f.canRead()) return@forEach
                    val kind = when (f.extension.lowercase()) {
                        in IMAGE_EXT -> "图片"
                        in VIDEO_EXT -> "视频"
                        else -> return@forEach
                    }
                    found += Triple(f, kind, f.lastModified())
                }
            }
        }
        if (found.isEmpty()) {
            return "手机常见目录里没有图片/视频:DCIM/Camera、Pictures/ACS、Movies/ACS、Download。"
        }
        val sorted = found.sortedByDescending { it.third }.take(20)
        return buildString {
            append("手机里最近可发布的媒体(共 ").append(found.size).append(" 个):\n")
            sorted.forEachIndexed { i, (f, kind, _) ->
                append(i + 1).append(". [").append(kind).append("] ").append(f.name)
                    .append("  ").append(f.length() / 1024).append("KB")
                    .append("\n   ").append(f.absolutePath).append('\n')
            }
        }
    }

    // ---------- 通用无障碍工具 ----------

    private suspend fun fillTexts(a11y: ScreenAccessibility, title: String, body: String): Boolean {
        repeat(3) {
            val root = runCatching { a11y.rootInActiveWindow }.getOrNull()
            if (root != null) {
                val edits = collectEditable(root)
                if (edits.isNotEmpty()) {
                    if (edits.size == 1) {
                        val text = listOf(title, body).filter { it.isNotBlank() }.joinToString("\n\n")
                        if (text.isNotBlank() && setText(edits[0], text)) return true
                    } else {
                        var ok = true
                        if (title.isNotBlank()) ok = setText(edits[0], title)
                        if (ok && body.isNotBlank()) ok = setText(edits[1], body)
                        if (ok) return true
                    }
                }
            }
            delay(900)
        }
        return false
    }

    private fun collectEditable(root: AccessibilityNodeInfo): List<AccessibilityNodeInfo> {
        val out = mutableListOf<AccessibilityNodeInfo>()
        fun walk(n: AccessibilityNodeInfo, depth: Int) {
            if (depth > 40 || out.size >= 6) return
            val cls = n.className?.toString().orEmpty()
            if (n.isVisibleToUser && (n.isEditable || cls.contains("EditText"))) out += n
            for (i in 0 until runCatching { n.childCount }.getOrDefault(0)) {
                runCatching { n.getChild(i) }.getOrNull()?.let { walk(it, depth + 1) }
            }
        }
        walk(root, 0)
        return out
    }

    private fun setText(node: AccessibilityNodeInfo, text: String): Boolean {
        val args = Bundle().apply {
            putCharSequence(AccessibilityNodeInfo.ACTION_ARGUMENT_SET_TEXT_CHARSEQUENCE, text)
        }
        return runCatching { node.performAction(AccessibilityNodeInfo.ACTION_SET_TEXT, args) }.getOrDefault(false)
    }

    /**
     * 系统相册/文件选择器里按文件名选一个媒体。不同机型的选择器不同,所以先等它出现,
     * 再找搜索框或可直接点的文件名;找不到就返回 false,交给人工,不在发布页乱点。
     */
    private suspend fun pickInSystemPicker(fileName: String): Boolean {
        val a11y = ScreenAccessibility.instance.value ?: return false
        val deadline = System.currentTimeMillis() + 8_000
        var sawPicker = false
        while (System.currentTimeMillis() < deadline) {
            val pkg = currentPackage().orEmpty()
            val picker = pkg.contains("documentsui", true) || pkg.contains("filemanager", true) ||
                pkg.contains("fileexplorer", true) || pkg.contains("filemanager", true)
            if (picker) {
                sawPicker = true
                break
            }
            delay(500)
        }
        if (!sawPicker) return false
        val root = runCatching { a11y.rootInActiveWindow }.getOrNull() ?: return false
        if (findNode(root, fileName) != null && clickAny(a11y, listOf(fileName)) != null) {
            delay(800)
            clickAny(a11y, listOf("打开", "完成", "选取", "确定", "选择"))
            return true
        }
        // 文件多时先点搜索,把文件名输进去再选。
        if (clickAny(a11y, listOf("搜索", "Search")) != null) {
            delay(700)
            val searchRoot = runCatching { a11y.rootInActiveWindow }.getOrNull()
            val edit = searchRoot?.let { collectEditable(it).firstOrNull() }
            if (edit != null && setText(edit, fileName)) {
                delay(1400)
                if (clickAny(a11y, listOf(fileName)) != null) {
                    delay(800)
                    clickAny(a11y, listOf("打开", "完成", "选取", "确定", "选择"))
                    return true
                }
            }
        }
        return false
    }

    private suspend fun clickAny(a11y: ScreenAccessibility, texts: List<String>): String? {
        for (text in texts) {
            val root = runCatching { a11y.rootInActiveWindow }.getOrNull() ?: continue
            val node = findNode(root, text)
            if (node != null && clickNode(a11y, node)) {
                delay(600)
                return text
            }
        }
        return null
    }

    private fun findNode(node: AccessibilityNodeInfo, text: String, depth: Int = 0): AccessibilityNodeInfo? {
        if (depth > 40) return null
        val t = node.text?.toString()?.trim().orEmpty()
        val d = node.contentDescription?.toString()?.trim().orEmpty()
        if (t == text || d == text || t.contains(text) || d.contains(text)) return node
        for (i in 0 until runCatching { node.childCount }.getOrDefault(0)) {
            runCatching { node.getChild(i) }.getOrNull()?.let { findNode(it, text, depth + 1)?.let { found -> return found } }
        }
        return null
    }

    private suspend fun clickNode(a11y: ScreenAccessibility, node: AccessibilityNodeInfo): Boolean {
        var n: AccessibilityNodeInfo? = node
        repeat(5) {
            val cur = n ?: return@repeat
            if (runCatching { cur.isClickable }.getOrDefault(false)) {
                if (runCatching { cur.performAction(AccessibilityNodeInfo.ACTION_CLICK) }.getOrDefault(false)) {
                    return true
                }
            }
            n = runCatching { cur.parent }.getOrNull()
        }
        val r = Rect()
        if (!runCatching { node.getBoundsInScreen(r) }.isSuccess || r.width() <= 0) return false
        val path = Path().apply { moveTo(r.centerX().toFloat(), r.centerY().toFloat()) }
        val ok = withTimeoutOrNull(3000) { a11y.gesture(0, path, 60) } == true
        delay(400)
        return ok
    }

    private fun hasTextContaining(a11y: ScreenAccessibility, title: String): Boolean {
        val root = runCatching { a11y.rootInActiveWindow }.getOrNull() ?: return false
        val want = normalize(title).take(16)
        if (want.isEmpty()) return false
        fun walk(n: AccessibilityNodeInfo, depth: Int): Boolean {
            if (depth > 40) return false
            val t = normalize(n.text?.toString().orEmpty())
            val d = normalize(n.contentDescription?.toString().orEmpty())
            if (t.contains(want) || d.contains(want)) return true
            for (i in 0 until runCatching { n.childCount }.getOrDefault(0)) {
                runCatching { n.getChild(i) }.getOrNull()?.let { if (walk(it, depth + 1)) return true }
            }
            return false
        }
        return walk(root, 0)
    }

    private fun normalize(s: String) = s.replace(Regex("[\\s#，。,.!！?？:：;；\"'“”‘’…—]"), "")

    private suspend fun swipeUp(a11y: ScreenAccessibility) {
        val path = Path().apply { moveTo(540f, 1700f); lineTo(540f, 700f) }
        withTimeoutOrNull(2500) { a11y.gesture(0, path, 300) }
    }

    private fun installed(context: Context, pkg: String): Boolean =
        runCatching { context.packageManager.getPackageInfo(pkg, 0) != null }.getOrDefault(false)

    private suspend fun ensureForeground(context: Context, pkg: String, timeoutMs: Long = 12_000): Boolean {
        if (currentPackage() == pkg) return true
        runCatching {
            val i = context.packageManager.getLaunchIntentForPackage(pkg)
            if (i != null) {
                i.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_RESET_TASK_IF_NEEDED)
                context.startActivity(i)
            }
        }
        return waitForPackage(context, pkg, timeoutMs)
    }

    private suspend fun waitForPackage(context: Context, pkg: String, timeoutMs: Long): Boolean {
        val deadline = System.currentTimeMillis() + timeoutMs
        while (System.currentTimeMillis() < deadline) {
            if (currentPackage() == pkg) {
                delay(800)
                return true
            }
            delay(500)
        }
        return currentPackage() == pkg
    }

    private fun currentPackage(): String? =
        runCatching { ScreenAccessibility.instance.value?.rootInActiveWindow?.packageName?.toString() }.getOrNull()

    private fun fileUri(context: Context, file: File): Uri? =
        runCatching { FileProvider.getUriForFile(context, context.packageName + ".douyinfiles", file) }.getOrNull()
}
