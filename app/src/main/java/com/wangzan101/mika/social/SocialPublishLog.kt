package com.wangzan101.mika.social

import android.content.Context
import org.json.JSONObject
import java.io.File
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

/** 小红书/快手/视频号/B站/公众号的发布台账，单独一个 JSONL，避免和抖音混在一起。 */
object SocialPublishLog {
    private fun file(context: Context): File {
        val dir = context.getExternalFilesDir(null) ?: context.filesDir
        dir.mkdirs()
        return File(dir, "social-publish.jsonl")
    }

    fun append(
        context: Context,
        platform: String,
        title: String,
        media: List<String>,
        status: String,
        note: String = "",
    ) {
        runCatching {
            val obj = JSONObject()
                .put("at", SimpleDateFormat("yyyy-MM-dd HH:mm:ss", Locale.CHINA).format(Date()))
                .put("platform", platform)
                .put("title", title)
                .put("media", media.joinToString("|") { File(it).name })
                .put("status", status)
                .put("note", note)
            file(context).appendText(obj.toString() + "\n")
        }
    }

    fun recent(context: Context, platform: String, limit: Int = 10): String {
        val f = file(context)
        if (!f.exists()) return "还没有发布记录"
        val lines = runCatching { f.readLines().filter { it.isNotBlank() } }.getOrDefault(emptyList())
        val picked = lines.mapNotNull { line ->
            runCatching { JSONObject(line) }.getOrNull()
        }.filter { it.optString("platform") == platform }.takeLast(limit).reversed()
        if (picked.isEmpty()) return "还没有这个平台的发布记录"
        return buildString {
            append("最近 ").append(picked.size).append(" 次发布:\n")
            picked.forEachIndexed { i, o ->
                append(i + 1).append(". ").append(o.optString("at")).append("  ").append(o.optString("status"))
                val title = o.optString("title")
                if (title.isNotBlank()) append("  「").append(title).append("」")
                val media = o.optString("media")
                if (media.isNotBlank()) append("  媒体:").append(media)
                append('\n')
            }
        }
    }
}
