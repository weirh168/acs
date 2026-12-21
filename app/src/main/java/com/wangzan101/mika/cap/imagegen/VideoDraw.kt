package com.wangzan101.mika.cap.imagegen

import android.content.ContentValues
import android.content.Context
import android.os.Environment
import android.provider.MediaStore
import com.wangzan101.mika.MikaApp
import com.wangzan101.mika.core.model.ModelRole
import kotlinx.coroutines.delay
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.put
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import java.io.File
import java.net.URLEncoder
import java.util.concurrent.TimeUnit

/**
 * 生视频的落地实现:读 settings/videogen.json 取模型、地址和 mode,Key 按 providerId 解密取。
 * 平台没放行时(403 / Model is blocked)返回一句人话,由模型改走别的办法。
 */
object VideoDraw {
    private val http = OkHttpClient()
    private val pollHttp = OkHttpClient.Builder()
        .connectTimeout(8, TimeUnit.SECONDS)
        .readTimeout(8, TimeUnit.SECONDS)
        .writeTimeout(8, TimeUnit.SECONDS)
        .callTimeout(15, TimeUnit.SECONDS)
        .build()
    private const val FALLBACK_MODEL = "agnes-video-2.5-flash"
    private const val FALLBACK_BASE = "https://api.agnes-ai.cn/v1"

    private data class Cfg(
        val model: String, val baseUrl: String, val providerId: String?, val mode: String, val disabled: Boolean,
    )

    private fun cfg(app: MikaApp): Cfg {
        // 同生图:AI 引擎里选的那条配置优先,重启不用重配
        val store = app.providers
        val role = runCatching { store.configFor(ModelRole.Video) }.getOrNull()
        if (role != null) {
            val provider = role.providerId.takeIf { it.isNotBlank() }?.let { store.provider(it) }
            val key = store.apiKey(role.id) ?: role.providerId.takeIf { it.isNotBlank() }?.let { store.providerKey(it) }
            if (!key.isNullOrBlank()) {
                val base = (provider?.baseUrl ?: role.baseUrl).ifBlank { FALLBACK_BASE }
                return Cfg(role.model, base.trimEnd('/'), role.providerId.takeIf { it.isNotBlank() },
                    mode = "text", disabled = false)
            }
        }
        val f = File(app.filesDir, "settings/videogen.json")
        val o = runCatching { Json.parseToJsonElement(f.readText()).jsonObject }.getOrNull()
        val model = o?.get("model")?.jsonPrimitive?.content?.takeIf { it.isNotBlank() } ?: FALLBACK_MODEL
        val base = o?.get("baseUrl")?.jsonPrimitive?.content?.takeIf { it.isNotBlank() } ?: FALLBACK_BASE
        val pid = o?.get("providerId")?.jsonPrimitive?.content?.takeIf { it.isNotBlank() }
        val rawMode = o?.get("mode")?.jsonPrimitive?.content?.takeIf { it.isNotBlank() } ?: "text"
        val mode = if (rawMode in setOf("text-to-video", "text2video", "text_to_video")) "text" else rawMode
        val disabled = o?.get("disabled")?.jsonPrimitive?.content?.equals("true", true) == true
        return Cfg(model, base.trimEnd('/'), pid, mode, disabled)
    }

    suspend fun make(app: MikaApp, conversationId: String, prompt: String): com.wangzan101.mika.core.cap.imagegen.ImageGenResult =
        withContext(Dispatchers.IO) {
            val c = cfg(app)
            // 平台没放行(以前试过 403)时不打网络请求,直接让模型走手机 App,省时间也省额度
            if (c.disabled) return@withContext com.wangzan101.mika.core.cap.imagegen.ImageGenResult(
                "AGNES 视频模型还没放行(之前返回 403)。直接用手机上的即梦做:" +
                    "打开即梦 → 点底部「+」→ 输入这段描述 → 点生成 → 等出片后在「我的/作品」里找,把位置告诉用户。",
                null)
            val key = c.providerId?.let { app.providers.providerKey(it) }.orEmpty()
            if (key.isBlank()) return@withContext com.wangzan101.mika.core.cap.imagegen.ImageGenResult(
                "生视频模型的 Key 取不到,请在 AI 引擎里重新选一次生视频模型。", null)
            val base = c.baseUrl.trimEnd('/')
            val apiBase = if (base.endsWith("/v1")) base else base + "/v1"
            val portrait = prompt.contains("9:16") || prompt.contains("竖屏") || prompt.contains("vertical", ignoreCase = true)
            val body = buildJsonObject {
                put("model", c.model)
                put("prompt", prompt)
                put("mode", c.mode)
                put("seconds", "8")
                put("size", "720P")
                put("aspect_ratio", if (portrait) "9:16" else "16:9")
            }.toString()
            // Agnes 2.5 的 OpenAI 兼容入口是 POST /v1/videos；保留旧入口作为代理兼容回退。
            var response = postJson(apiBase + "/videos", key, body)
            var legacy = false
            if (response.code == 404 || response.code == 405) {
                legacy = true
                response = postJson(base + "/video/generations", key, body)
            }
            if (response.code !in 200..299) {
                val blocked = response.text.contains("blocked", true) || response.text.contains("PermissionDenied", true)
                val why = if (blocked) "AGNES 视频模型还没放行(权限被拒)" else "生视频失败(HTTP " + response.code + ")"
                return@withContext com.wangzan101.mika.core.cap.imagegen.ImageGenResult(
                    why + ":" + response.text.take(200) + "\n可以改用手机上的即梦/剪映来生成。", null)
            }
            val json = jsonObject(response.text)
            var url = videoUrl(json)
            if (url == null) {
                val id = textOf(json, "video_id") ?: textOf(json, "id") ?: textOf(json, "task_id")
                if (id == null) return@withContext com.wangzan101.mika.core.cap.imagegen.ImageGenResult(
                    "接口没返回视频地址或任务 id:" + response.text.take(200), null)
                url = try {
                    pollVideo(base, apiBase, id, c.model, key, legacy)
                } catch (e: Exception) {
                    return@withContext com.wangzan101.mika.core.cap.imagegen.ImageGenResult(
                        "生视频失败:" + (e.message ?: e.javaClass.simpleName), null)
                }
            }
            if (url == null) return@withContext com.wangzan101.mika.core.cap.imagegen.ImageGenResult(
                "视频生成超时，还没拿到下载地址。", null)
            val bytes = http.newCall(Request.Builder().url(url).build()).execute().use { r -> r.body?.bytes() }
            if (bytes == null) return@withContext com.wangzan101.mika.core.cap.imagegen.ImageGenResult("视频下载失败", null)
            val name = "video_" + System.currentTimeMillis() + ".mp4"
            saveToGallery(app, bytes, name)
            saveToWorkspace(app, conversationId, bytes, name)
            com.wangzan101.mika.core.cap.imagegen.ImageGenResult(
                "视频做好了,已存到相册 Movies/ACS/" + name + "(" + bytes.size / 1024 + " KB)", null)
        }

    private data class HttpResult(val code: Int, val text: String)

    private fun postJson(url: String, key: String, body: String): HttpResult {
        val req = Request.Builder().url(url)
            .addHeader("Authorization", "Bearer " + key)
            .post(body.toRequestBody("application/json".toMediaType())).build()
        return http.newCall(req).execute().use { r -> HttpResult(r.code, r.body?.string().orEmpty()) }
    }

    private fun getJson(url: String, key: String): HttpResult {
        val req = Request.Builder().url(url).addHeader("Authorization", "Bearer " + key).get().build()
        return pollHttp.newCall(req).execute().use { r -> HttpResult(r.code, r.body?.string().orEmpty()) }
    }

    private suspend fun pollVideo(
        base: String,
        apiBase: String,
        id: String,
        model: String,
        key: String,
        legacy: Boolean,
    ): String? {
        val root = base.removeSuffix("/v1")
        val encodedId = URLEncoder.encode(id, "UTF-8")
        val encodedModel = URLEncoder.encode(model, "UTF-8")
        val urls = mutableListOf<String>()
        if (!legacy) urls += root + "/agnesapi?video_id=" + encodedId + "&model_name=" + encodedModel
        // task_id / 旧代理：OpenAI Videos 兼容的查询入口
        urls += apiBase + "/videos/" + encodedId
        val deadline = System.currentTimeMillis() + 300_000
        var lastDetail = "轮询没有响应"
        while (System.currentTimeMillis() < deadline) {
            for (url in urls) {
                val response = runCatching { getJson(url, key) }.getOrNull() ?: continue
                if (response.code == 404 || response.code == 405) continue
                if (response.code !in 200..299) continue
                lastDetail = "HTTP " + response.code + " " + response.text.take(180)
                val json = jsonObject(response.text) ?: continue
                val status = textOf(json, "status") ?: textOf(json.objectOrNull("data"), "status")
                val video = videoUrl(json)
                if (video != null && (status == null || status.equals("completed", true) || status.equals("succeeded", true))) {
                    return video
                }
                if (status.equals("failed", true) || status.equals("error", true)) {
                    throw IllegalStateException("AGNES 返回失败: " + response.text.take(200))
                }
            }
            delay(2_000)
        }
        throw IllegalStateException("视频生成超时：" + lastDetail)
    }

    private fun jsonObject(text: String): JsonObject? =
        runCatching { Json.parseToJsonElement(text).jsonObject }.getOrNull()

    private fun textOf(obj: JsonObject?, key: String): String? =
        obj?.get(key)?.let { runCatching { it.jsonPrimitive.content }.getOrNull() }

    private fun JsonObject.objectOrNull(key: String): JsonObject? = runCatching { get(key)?.jsonObject }.getOrNull()

    private fun videoUrl(obj: JsonObject?): String? {
        if (obj == null) return null
        listOf("url", "video_url", "remixed_from_video_id").forEach { key ->
            textOf(obj, key)?.takeIf { it.startsWith("http://") || it.startsWith("https://") }?.let { return it }
        }
        when (val data = obj["data"]) {
            is JsonArray -> data.forEach { item ->
                if (item is JsonObject) videoUrl(item)?.let { return it }
            }
            is JsonObject -> videoUrl(data)?.let { return it }
            else -> Unit
        }
        (obj["video"] as? JsonObject)?.let { videoUrl(it)?.let { return it } }
        (obj["result"] as? JsonObject)?.let { videoUrl(it)?.let { return it } }
        return null
    }

    private fun saveToGallery(context: Context, bytes: ByteArray, name: String) {
        runCatching {
            val values = ContentValues().apply {
                put(MediaStore.Video.Media.DISPLAY_NAME, name)
                put(MediaStore.Video.Media.MIME_TYPE, "video/mp4")
                put(MediaStore.Video.Media.RELATIVE_PATH, Environment.DIRECTORY_MOVIES + "/ACS")
                put(MediaStore.Video.Media.IS_PENDING, 1)
            }
            val uri = context.contentResolver.insert(MediaStore.Video.Media.EXTERNAL_CONTENT_URI, values) ?: return
            context.contentResolver.openOutputStream(uri)?.use { it.write(bytes) }
            values.clear()
            values.put(MediaStore.Video.Media.IS_PENDING, 0)
            context.contentResolver.update(uri, values, null, null)
        }
    }

    private fun saveToWorkspace(app: MikaApp, conversationId: String, bytes: ByteArray, name: String) {
        runCatching {
            val safe = if (Regex("^[A-Za-z0-9_-]{1,100}$").matches(conversationId)) "c-" + conversationId else "h-" + conversationId
            for (dir in listOf(File(app.filesDir, "sandbox/work/" + safe + "/inbox"), File(app.filesDir, "sandbox/inbox"))) {
                dir.mkdirs()
                File(dir, name).writeBytes(bytes)
            }
        }
    }
}
