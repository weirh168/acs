package com.wangzan101.mika.douyin

import android.content.Context
import android.os.Environment
import com.wangzan101.mika.R
import com.wangzan101.mika.core.douyin.DouyinPort
import com.wangzan101.mika.core.douyin.DouyinStatus
import com.wangzan101.mika.i18n.tr
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import okhttp3.OkHttpClient
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.Request
import okhttp3.RequestBody.Companion.asRequestBody
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.util.concurrent.TimeUnit

/**
 * 抖音桥的客户端:手机 → 电脑上的 douyin-bridge → 官方 douyin-open-cli。
 *
 * 配置放在 App 外部目录,方便用 adb 写进去,也方便以后做设置页:
 * - files/douyin-url.txt    桥地址,例如 http://192.168.1.6:8788(缺省就用这个)
 * - files/douyin-token.txt  桥的令牌(电脑上 ~/.dsh-douyin-bridge/token.txt)
 */
class DouyinClient(private val context: Context) : DouyinPort {

    private val http = OkHttpClient.Builder()
        .connectTimeout(6, TimeUnit.SECONDS)
        .readTimeout(60, TimeUnit.SECONDS)
        .build()

    private fun external(name: String): String? =
        runCatching { File(context.getExternalFilesDir(null), name).takeIf { it.exists() }?.readText()?.trim() }
            .getOrNull()?.takeIf { it.isNotEmpty() }

    /** 桥地址;没配置就用局域网里常见的默认值,连不上会由调用方报错。 */
    private fun baseUrl(): String =
        external("douyin-url.txt") ?: "http://192.168.1.6:8788"

    private fun token(): String? = external("douyin-token.txt")

    private fun call(path: String, body: String? = null): JSONObject {
        val t = token() ?: throw IllegalStateException("还没配抖音桥令牌(files/douyin-token.txt)")
        val builder: Request.Builder = Request.Builder()
            .url(baseUrl().trimEnd('/') + path)
            .header("X-Token", t)
            .header("Accept", "application/json")
        if (body != null) {
            val mediaType: okhttp3.MediaType = "application/json; charset=utf-8".toMediaType()
            builder.post(okhttp3.RequestBody.create(mediaType, body))
        }
        http.newCall(builder.build()).execute().use { resp: okhttp3.Response ->
            val text = resp.body?.string().orEmpty()
            if (!resp.isSuccessful) throw IllegalStateException("桥返回 HTTP " + resp.code + ":" + text.take(200))
            return JSONObject(text)
        }
    }

    // ---- 配置(设置页读写同一份文件) ----

    fun configuredUrl(): String = baseUrl()

    fun hasToken(): Boolean = token() != null

    /** 保存配置;令牌留空表示"不改令牌"(设置页不回显令牌,避免误清空)。 */
    fun saveConfig(url: String, token: String) {
        val dir = context.getExternalFilesDir(null) ?: context.filesDir
        dir.mkdirs()
        File(dir, "douyin-url.txt").writeText(url.trim().trimEnd('/').ifBlank { "http://192.168.1.6:8788" })
        if (token.isNotBlank()) File(dir, "douyin-token.txt").writeText(token.trim())
    }

    // ---- 重新扫码登录 ----

    /** 登录开始的结果:有没有二维码、是不是"授权还在所以直接复用"。 */
    data class LoginBegin(val hasQr: Boolean, val reused: Boolean, val expiresAt: String?, val verificationUrl: String? = null)

    suspend fun loginBegin(): LoginBegin = withContext(Dispatchers.IO) {
        // 桥把每个结果都包了一层 {ok, data: …},所以这几个字段在 data 里,不在最外层
        val root = call("/login/begin")
        val body = root.optJSONObject("data")
        val cli = body?.optJSONObject("data")
        LoginBegin(
            hasQr = body?.optBoolean("has_qr") == true,
            reused = body?.optBoolean("reused") == true,
            expiresAt = cli?.optString("expires_at")?.takeIf { it.isNotBlank() && it != "null" }
                ?: body?.optString("expires_at")?.takeIf { it.isNotBlank() && it != "null" },
            verificationUrl = cli?.optString("verification_url")?.takeIf { it.isNotBlank() && it != "null" },
        )
    }

    /** 退出当前授权(想换号或强制重新扫码时用)。 */
    suspend fun logout(): Boolean = withContext(Dispatchers.IO) {
        runCatching { call("/auth/logout"); true }.getOrDefault(false)
    }

    /** 拉二维码 PNG(桥把最近一次的图发过来)。 */
    suspend fun loginQrPng(): ByteArray? = withContext(Dispatchers.IO) {
        runCatching {
            val t = token() ?: return@runCatching null
            val request: Request = Request.Builder()
                .url(baseUrl().trimEnd('/') + "/qr.png")
                .header("X-Token", t)
                .build()
            http.newCall(request).execute().use { resp: okhttp3.Response ->
                if (!resp.isSuccessful) return@runCatching null
                resp.body?.bytes()
            }
        }.getOrNull()
    }

    /** 问一次「用户扫完了吗」。成功返回 "success",还在等返回 "pending",其它是错误说明。 */
    suspend fun loginComplete(): String = withContext(Dispatchers.IO) {
        runCatching {
            val root = call("/login/complete")
            val data = root.optJSONObject("data")?.optJSONObject("data")
                ?: root.optJSONObject("data")
            when {
                data?.optBoolean("logged_in") == true || data?.optString("status") == "success" -> "success"
                data?.optString("status") == "pending" -> "pending"
                else -> data?.optString("status")?.takeIf { it.isNotBlank() } ?: "unknown"
            }
        }.getOrElse { (it.message ?: "error").take(120) }
    }

    override suspend fun status(): DouyinStatus = withContext(Dispatchers.IO) {
        try {
            val root = call("/health")
            val data = root.optJSONObject("data")
            DouyinStatus(
                reachable = true,
                loggedIn = data?.optBoolean("loggedIn") == true,
                expiresAt = data?.optString("expiresAt")?.takeIf { it.isNotBlank() && it != "null" },
                detail = baseUrl(),
            )
        } catch (e: Throwable) {
            DouyinStatus(reachable = false, loggedIn = false, detail = (e.message ?: e.javaClass.simpleName).take(160))
        }
    }

    override suspend fun profile(): String = withContext(Dispatchers.IO) {
        val root = call("/profile")
        val info = root.optJSONObject("data")
            ?.optJSONObject("data")?.optJSONObject("data")?.optJSONObject("UserInfo")
            ?: return@withContext "抖音没返回资料"
        buildString {
            append("昵称:").append(info.optString("Nickname")).append('\n')
            append("粉丝:").append(info.optInt("FollowerCount")).append(" 关注:").append(info.optInt("FollowingCount"))
            append(" 作品:").append(info.optInt("AwemeCount")).append('\n')
            val sig = info.optString("Signature")
            if (sig.isNotBlank()) append("签名:").append(sig)
        }
    }

    override suspend fun works(count: Int): String = withContext(Dispatchers.IO) {
        val root = call("/works?count=" + count)
        val list = root.optJSONObject("data")?.optJSONObject("data")?.optJSONArray("AwemeList")
            ?: return@withContext "抖音没返回作品列表"
        if (list.length() == 0) return@withContext "我还没有发布过作品(作品数 0)"
        renderWorks(list)
    }

    private fun renderWorks(list: JSONArray): String = buildString {
        append("最近 ").append(list.length()).append(" 条作品:\n")
        for (i in 0 until list.length()) {
            val w = list.optJSONObject(i) ?: continue
            val id = w.optString("AwemeId").ifBlank { w.optString("ItemId") }
            val desc = w.optString("Desc").ifBlank { "(无标题)" }.replace("\n", " ").take(60)
            val create = w.optLong("CreateTime")
            append(i + 1).append(". ").append(desc)
            if (create > 0) append("  ·  ").append(java.text.SimpleDateFormat("MM-dd HH:mm", java.util.Locale.CHINA).format(java.util.Date(create * 1000)))
            if (id.isNotBlank()) append("  ·  ID ").append(id)
            append('\n')
        }
    }

    // ---- 写操作:默认 dry-run,confirm 才真发 ----

    private fun commentBody(videoId: String, text: String, confirm: Boolean): String =
        JSONObject().put("video_id", videoId).put("text", text).put("confirm", confirm).toString()

    override suspend fun commentDraft(videoId: String, text: String): String = withContext(Dispatchers.IO) {
        val root = call("/comment/create", commentBody(videoId, text, false))
        describeComment(root, "预览")
    }

    override suspend fun commentSend(videoId: String, text: String): String = withContext(Dispatchers.IO) {
        val root = call("/comment/create", commentBody(videoId, text, true))
        describeComment(root, "已发送")
    }

    private fun describeComment(root: JSONObject, verb: String): String {
        val d = root.optJSONObject("data")
        val ok = d?.optBoolean("ok") ?: false
        val inner = d?.optJSONObject("data")
        if (!ok) {
            val err = d?.optString("error").orEmpty().ifBlank { "未知错误" }
            return "评论" + verb + "失败:" + err
        }
        val msg = inner?.optString("err_msg").orEmpty()
        val id = inner?.optJSONObject("data")?.optString("comment_id").orEmpty()
        return buildString {
            append("评论").append(verb)
            if (msg.isNotBlank() && msg != "success") append("(").append(msg).append(")")
            if (id.isNotBlank()) append(",评论 ID ").append(id)
            append("。内容:").append(lastCommentText.orEmpty())
        }
    }

    private var lastCommentText: String? = null

    override suspend fun localVideos(): String = withContext(Dispatchers.IO) {
        val root = call("/video/local")
        val arr = root.optJSONObject("data")?.optJSONArray("videos")
        if (arr == null || arr.length() == 0) {
            return@withContext "电脑的 视频/桌面/下载 目录里没有 mp4/mov 文件;把视频放到电脑上再投"
        }
        buildString {
            append("电脑上可用的视频(").append(arr.length()).append(" 个):\n")
            for (i in 0 until arr.length()) {
                val v = arr.optJSONObject(i) ?: continue
                append(i + 1).append(". ").append(v.optString("path"))
                append("  ").append(v.optInt("mb")).append(" MB\n")
            }
        }
    }

    override suspend fun publishPlan(file: String, title: String): String = withContext(Dispatchers.IO) {
        val body = JSONObject().put("file", file).put("title", title).put("confirm", false).toString()
        describePublish(call("/video/publish", body), "方案")
    }

    override suspend fun publishConfirm(file: String, title: String): String = withContext(Dispatchers.IO) {
        val body = JSONObject().put("file", file).put("title", title).put("confirm", true).toString()
        describePublish(call("/video/publish", body), "投稿")
    }

    private fun describePublish(root: JSONObject, verb: String): String {
        val d = root.optJSONObject("data")
        val ok = d?.optBoolean("ok") ?: false
        if (!ok) return verb + "失败:" + (d?.optString("error").orEmpty().ifBlank { "未知错误" })
        val inner = d?.optJSONObject("data")
        val msg = inner?.optString("err_msg").orEmpty()
        val itemId = inner?.optJSONObject("data")?.optString("item_id").orEmpty()
        return buildString {
            append(verb).append(if (verb == "方案") "已生成(还没发)" else "已提交")
            if (msg.isNotBlank() && msg != "success") append(":").append(msg)
            if (itemId.isNotBlank()) append(",作品 ID ").append(itemId)
        }
    }



    // ---- 发布前的文案素材 ----

    /** 账号定位 + 抖音给这条视频推荐的话题;话题读不到就只给账号信息。 */
    override suspend fun copyHints(videoPath: String?): String = withContext(Dispatchers.IO) {
        val sb = StringBuilder()
        runCatching { profile() }.getOrNull()?.let { sb.append("【账号】\n").append(it).append('\n') }
        runCatching { works(5) }.getOrNull()?.let {
            if (!it.contains("还没有发布过")) sb.append("【已有作品】\n").append(it).append('\n')
        }
        if (!videoPath.isNullOrBlank()) {
            val topics = runCatching { withContext(Dispatchers.IO) { com.wangzan101.mika.douyin.DouyinCopyHints.topicsFor(context, videoPath) } }
                .getOrDefault(emptyList())
            if (topics.isNotEmpty()) {
                sb.append("【抖音给这条视频推荐的话题】\n")
                topics.forEach { sb.append(it).append(' ') }
                sb.append('\n')
            } else {
                sb.append("【话题】抖音这次没给出推荐话题(可能视频还没处理完),按账号定位自己想\n")
            }
        }
        sb.toString().ifBlank { "拿不到账号信息" }
    }    // ---- 手机上的视频 ----

    /** 手机上的视频:直接扫常见目录(ACS 有全盘访问权,不依赖 MediaStore 权限)。 */
    override suspend fun phoneVideos(): String = withContext(Dispatchers.IO) {
        val dirs = listOf(
            File(Environment.getExternalStorageDirectory(), "DCIM/Camera").path,
            File(Environment.getExternalStorageDirectory(), "Movies").path,
            File(Environment.getExternalStorageDirectory(), "Pictures").path,
            File(Environment.getExternalStorageDirectory(), "Download").path,
            File(Environment.getExternalStorageDirectory(), "DCIM/ScreenRecorder").path,
        )
        val found = mutableListOf<Triple<String, Long, Long>>()
        for (d in dirs) {
            val dir = File(d)
            if (!dir.isDirectory) continue
            dir.listFiles()?.forEach { f ->
                val n = f.name.lowercase()
                val isVideo = n.endsWith(".mp4") || n.endsWith(".mov") || n.endsWith(".m4v") || n.endsWith(".webm")
                if (isVideo && f.isFile && f.canRead()) {
                    found.add(Triple(f.absolutePath, f.length(), f.lastModified()))
                }
            }
        }
        if (found.isEmpty()) {
            return@withContext "手机在这几个目录里没有视频:DCIM/Camera、Movies、Pictures、Download、DCIM/ScreenRecorder"
        }
        val sorted = found.sortedByDescending { it.third }.take(10)
        buildString {
            append("手机上的视频(按时间倒序,共 ").append(found.size).append(" 个):\n")
            sorted.forEachIndexed { i, (path, size, mtime) ->
                append(i + 1).append(". ").append(File(path).name)
                    .append("  ").append(size / 1048576).append("MB")
                    .append("  ").append(java.text.SimpleDateFormat("MM-dd HH:mm", java.util.Locale.CHINA).format(java.util.Date(mtime)))
                    .append("\n   ").append(path).append('\n')
            }
        }
    }
    /** 把手机上的视频传给电脑桥,返回电脑上的路径。 */
    private fun uploadToBridge(phonePath: String): String {
        val file = File(phonePath)
        if (!file.exists() || !file.canRead()) throw IllegalStateException("手机上读不到这个视频:" + phonePath)
        val t = token() ?: throw IllegalStateException("还没配抖音桥令牌")
        val media = "application/octet-stream".toMediaType()
        val request: Request = Request.Builder()
            .url(baseUrl().trimEnd('/') + "/file/put?name=" + android.net.Uri.encode(file.name))
            .header("X-Token", t)
            .post(file.asRequestBody(media))
            .build()
        http.newCall(request).execute().use { resp: okhttp3.Response ->
            val text = resp.body?.string().orEmpty()
            if (!resp.isSuccessful) throw IllegalStateException("上传失败 HTTP " + resp.code)
            val root = JSONObject(text)
            val path = root.optJSONObject("data")?.optString("path").orEmpty()
            if (path.isBlank()) throw IllegalStateException("桥没返回落盘路径:" + text.take(160))
            return path
        }
    }

    override suspend fun phonePublishPlan(phonePath: String, title: String): String = withContext(Dispatchers.IO) {
        val remote = runCatching { uploadToBridge(phonePath) }.getOrElse { return@withContext "上传失败:" + (it.message ?: "") }
        val body = JSONObject().put("file", remote).put("title", title).put("confirm", false).toString()
        describePublish(call("/video/publish", body), "方案")
    }

    override suspend fun phonePublishConfirm(phonePath: String, title: String): String = withContext(Dispatchers.IO) {
        val remote = runCatching { uploadToBridge(phonePath) }.getOrElse { return@withContext "上传失败:" + (it.message ?: "") }
        val body = JSONObject().put("file", remote).put("title", title).put("confirm", true).toString()
        describePublish(call("/video/publish", body), "投稿")
    }

    override suspend fun comments(itemId: String, count: Int): String = withContext(Dispatchers.IO) {
        val root = call("/comments?item_id=" + itemId + "&count=" + count)
        val data = root.optJSONObject("data")?.optJSONObject("data") ?: return@withContext "抖音没返回评论"
        val list = data.optJSONArray("Comments") ?: data.optJSONArray("CommentList")
        if (list == null || list.length() == 0) return@withContext "这条作品下暂时没有评论"
        buildString {
            append("共取到 ").append(list.length()).append(" 条评论:\n")
            for (i in 0 until list.length()) {
                val c = list.optJSONObject(i) ?: continue
                val user = c.optJSONObject("User")?.optString("Nickname").orEmpty()
                val text = c.optString("Text").replace("\n", " ").take(100)
                val digg = c.optInt("DiggCount")
                append(i + 1).append(". ").append(if (user.isBlank()) "某人" else user).append(':').append(text)
                if (digg > 0) append("（赞 ").append(digg).append("）")
                append('\n')
            }
        }
    }
}

/**
 * 设置页上那一行授权状态。
 *
 * [DouyinStatus.describe] 在 core 模块里、拿不到界面文字资源,它那句是给 douyin_status 工具当 summary 用的;
 * 界面上要按 App 语言显示,所以这里另给一条。
 */
fun DouyinStatus.describeUi(): String = when {
    !reachable -> tr(R.string.misc_ui_douyin_status_unreachable, detail)
    !loggedIn -> tr(R.string.misc_ui_douyin_status_logged_out)
    else -> tr(
        R.string.misc_ui_douyin_status_ok,
        expiresAt?.let { tr(R.string.misc_ui_douyin_status_valid_until, it) } ?: "",
    )
}
