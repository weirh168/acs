package com.wangzan101.mika.douyin

import android.content.Context
import com.wangzan101.mika.core.douyin.DouyinPort
import com.wangzan101.mika.core.douyin.DouyinStatus
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import okhttp3.OkHttpClient
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.Request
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
