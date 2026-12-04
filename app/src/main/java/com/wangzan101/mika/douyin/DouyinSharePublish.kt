package com.wangzan101.mika.douyin

import android.content.Context
import android.content.Intent
import android.net.Uri
import android.provider.MediaStore
import com.wangzan101.mika.task.ReminderLog
import java.io.File

/**
 * 把手机里的视频交给抖音:用系统分享(ACTION_SEND)打开抖音的发布页。
 *
 * 为什么走分享而不是调 API:抖音开放平台的投稿接口已经下线
 * (error_code 28001056,2026-12-04 实测;CLI 1.0.10 直接把 video publish/upload 删了)。
 * 而"分享视频到抖音"是抖音自己支持的入口,属于平台认可的用法 —— 不需要电脑、不需要授权、
 * 也不依赖任何已下线的接口,所以稳定。
 *
 * 边界(必须诚实):分享只能把"视频 + 文案"准备到发布页,**最后那个「发布」按钮仍然由人点**。
 * 自动点它等于脚本操作抖音,平台规则不允许,也有风控风险,所以默认不做;
 * 只有调用方显式要求(且用户自己承担风险)时才走 [autoPublish]。
 */
object DouyinSharePublish {

    private const val DOUYIN_PKG = "com.ss.android.ugc.aweme"

    /** 抖音装没装。 */
    fun installed(context: Context): Boolean =
        runCatching { context.packageManager.getPackageInfo(DOUYIN_PKG, 0) != null }.getOrDefault(false)

    /**
     * 打开发布页。[autoPublish] 为 true 时,分享后会尝试点一次「发布」(非官方,风险自负)。
     * 返回给模型看的中文结论。
     */
    suspend fun run(
        context: Context,
        videoPath: String,
        title: String,
        autoPublish: Boolean = false,
    ): String {
        val app = context.applicationContext
        fun log(line: String) = ReminderLog.append(app, "douyin share: " + line)

        if (!installed(app)) return "这台手机没装抖音,分享不了"
        val file = File(videoPath)
        if (!file.isFile || !file.canRead()) return "读不到这个视频:" + videoPath
        val uri = mediaUri(app, file) ?: fileUri(app, file)
            ?: return "拿不到这个视频的可分享地址"

        val text = title.trim()
        val intent = Intent(Intent.ACTION_SEND).apply {
            type = "video/*"
            putExtra(Intent.EXTRA_STREAM, uri)
            if (text.isNotEmpty()) putExtra(Intent.EXTRA_TEXT, text)
            addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION or Intent.FLAG_ACTIVITY_NEW_TASK)
            setPackage(DOUYIN_PKG)
        }
        // 先确认抖音能接这个分享,再启动;接不了就退回选择器,别让用户对着黑屏猜
        val handlers = app.packageManager.queryIntentActivities(intent, 0)
        if (handlers.isEmpty()) return "抖音没响应视频分享,可能版本不支持,只能用 App 里的「+」手动选视频"
        // 抖音里可能有多个接收者(分享给朋友 / 发布到抖音);优先挑发布(发布页会带上视频)
        val pick = handlers.firstOrNull { it.activityInfo.name.contains("Publish", ignoreCase = true) }
            ?: handlers.first()
        val explicit = Intent(intent).setClassName(pick.activityInfo.packageName, pick.activityInfo.name)
        DouyinPace.beforeTap()
        val ok = runCatching { app.startActivity(explicit); true }.getOrDefault(false)
        if (!ok) return "拉起抖音失败"
        log("target=" + pick.activityInfo.name + " handlers=" + handlers.map { it.activityInfo.name })
        log("shared " + file.name + " (" + file.length() + " bytes) title=" + text.take(40))
        if (!autoPublish) {
            return "已经用「分享」把视频交给抖音,发布页应已打开(视频已带上,文案填了:" +
                (if (text.isEmpty()) "空" else text) + ")。请确认后点「发布」。"
        }
        return "已分享到抖音,发布页应已打开;按你的要求会尝试自动点发布(这一步属于脚本操作,风险自负)。"
    }

    /** 拿系统相册里的 content:// 地址;分享给别的 App 只认这个,不认 /sdcard 路径。 */
    private fun mediaUri(context: Context, file: File): Uri? {
        val cols = arrayOf(MediaStore.Video.Media._ID)
        val sel = MediaStore.Video.Media.DATA + "=?"
        runCatching {
            context.contentResolver.query(
                MediaStore.Video.Media.EXTERNAL_CONTENT_URI, cols, sel, arrayOf(file.absolutePath), null,
            )?.use { c ->
                if (c.moveToFirst()) {
                    val id = c.getLong(0)
                    return Uri.withAppendedPath(MediaStore.Video.Media.EXTERNAL_CONTENT_URI, id.toString())
                }
            }
        }
        // 相册里还没索引到(刚推进来的文件):主动扫一次再查
        runCatching {
            android.media.MediaScannerConnection.scanFile(
                context, arrayOf(file.absolutePath), arrayOf("video/mp4"), null,
            )
        }
        Thread.sleep(800)
        runCatching {
            context.contentResolver.query(
                MediaStore.Video.Media.EXTERNAL_CONTENT_URI, cols, sel, arrayOf(file.absolutePath), null,
            )?.use { c ->
                if (c.moveToFirst()) {
                    val id = c.getLong(0)
                    return Uri.withAppendedPath(MediaStore.Video.Media.EXTERNAL_CONTENT_URI, id.toString())
                }
            }
        }
        return null
    }

    /** 相册查不到时的兜底:用我们自己的 FileProvider 把文件以 content:// 交出去。 */
    private fun fileUri(context: Context, file: File): Uri? = runCatching {
        androidx.core.content.FileProvider.getUriForFile(
            context, context.packageName + ".douyinfiles", file,
        )
    }.getOrNull()
}
