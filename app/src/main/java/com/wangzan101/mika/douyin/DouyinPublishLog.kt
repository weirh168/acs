package com.wangzan101.mika.douyin

import android.content.Context
import org.json.JSONObject
import java.io.File
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

/**
 * 发布台账:每次发布记一条,放在 App 外部目录的 douyin-publish.jsonl。
 *
 * 为什么要有:发布这种"做了就收不回"的事,事后必须能对上账 —— 什么时候发了什么、
 * 用什么视频、话题是什么、最后核对到没到。按月复盘也直接读这个文件。
 */
object DouyinPublishLog {

    private fun file(context: Context): File {
        val dir = context.getExternalFilesDir(null) ?: context.filesDir
        dir.mkdirs()
        return File(dir, "douyin-publish.jsonl")
    }

    private fun stamp(): String =
        SimpleDateFormat("yyyy-MM-dd HH:mm:ss", Locale.CHINA).format(Date())

    /** 记一条发布。 */
    fun append(
        context: Context,
        title: String,
        topics: String,
        videoPath: String,
        status: String,
        note: String = "",
    ) {
        runCatching {
            val obj = JSONObject()
                .put("at", stamp())
                .put("title", title)
                .put("topics", topics)
                .put("video", File(videoPath).name)
                .put("video_path", videoPath)
                .put("status", status)
                .put("note", note)
            file(context).appendText(obj.toString() + "\n")
        }
    }

    /** 最近几条,给模型/用户看。 */
    fun recent(context: Context, limit: Int = 10): String {
        val f = file(context)
        if (!f.exists()) return "还没有发布记录"
        val lines = runCatching { f.readLines().filter { it.isNotBlank() } }.getOrDefault(emptyList())
        if (lines.isEmpty()) return "还没有发布记录"
        val tail = lines.takeLast(limit).reversed()
        val sb = StringBuilder()
        sb.append("最近 ").append(tail.size).append(" 次发布:\n")
        tail.forEachIndexed { i, line ->
            val o = runCatching { JSONObject(line) }.getOrNull() ?: return@forEachIndexed
            sb.append(i + 1).append(". ").append(o.optString("at")).append("  ")
                .append(o.optString("status"))
            val t = o.optString("title")
            if (t.isNotBlank()) sb.append("  「").append(t).append("」")
            val tp = o.optString("topics")
            if (tp.isNotBlank()) sb.append("  话题:").append(tp)
            sb.append('\n')
        }
        return sb.toString()
    }
}
