package com.wangzan101.mika.task

import com.wangzan101.mika.compat.AndroidCompat

import android.content.ClipData
import android.content.Context
import android.content.Intent
import android.net.Uri
import androidx.core.content.FileProvider
import java.io.File
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream

/**
 * 把诊断用的日志和状态打成一个 zip,方便直接分享出去。
 *
 * 用户遇到「没响」「没接」时,以前只能截图或者连电脑;这个包里有:
 * 提醒链路、微信代接、自检、服务、审计(截断)五类日志,以及一份当前状态快照。
 */
object DiagnosticsExport {
    /** 分享用的 provider(复用在更新下载那一个,路径见 res/xml/update_files.xml)。 */
    private const val AUTHORITY_SUFFIX = ".updatefiles"

    private val FILES = listOf(
        "reminder.log" to 400,
        "wechat-call.log" to 500,
        "wechat-detect.log" to 200,
        "wechat-window.log" to 200,
        "selfcheck.log" to 300,
        "service.log" to 200,
        "audit.log" to 400,
    )

    private val stamp = SimpleDateFormat("yyyyMMdd-HHmmss", Locale.US)

    /** 生成诊断包;路径在 files/Download/diagnostics/ 下。 */
    fun build(context: Context): File? = runCatching {
        val base = context.getExternalFilesDir(null) ?: context.filesDir
        val dir = File(base, "Download/diagnostics").apply { mkdirs() }
        val out = File(dir, "acs-diagnostics-" + stamp.format(Date()) + ".zip")
        val src = context.getExternalFilesDir(null) ?: context.filesDir
        ZipOutputStream(out.outputStream().buffered()).use { zip ->
            for ((name, lines) in FILES) {
                val file = File(src, name)
                if (!file.exists()) continue
                val text = file.useLines { it.toList().takeLast(lines) }.joinToString("\n")
                zip.putNextEntry(ZipEntry(name))
                zip.write(text.toByteArray())
                zip.closeEntry()
            }
            zip.putNextEntry(ZipEntry("status.txt"))
            zip.write(statusLine(context).toByteArray())
            zip.closeEntry()
        }
        out
    }.getOrNull()

    /** 分享诊断包:交给系统的分享面板,用户可以发微信、邮件或存云盘。 */
    fun share(context: Context, file: File) {
        val uri: Uri = runCatching {
            FileProvider.getUriForFile(context, context.packageName + AUTHORITY_SUFFIX, file)
        }.getOrNull() ?: return
        val send = Intent(Intent.ACTION_SEND).apply {
            type = "application/zip"
            putExtra(Intent.EXTRA_STREAM, uri)
            putExtra(Intent.EXTRA_SUBJECT, "ACS 诊断包")
            clipData = ClipData.newRawUri("diagnostics", uri)
            addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION or Intent.FLAG_ACTIVITY_NEW_TASK)
        }
        runCatching { context.startActivity(Intent.createChooser(send, "分享诊断包").addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)) }
    }

    /** 一段人能看懂的现状,一起塞进 zip。 */
    private fun statusLine(context: Context): String = buildString {
        val voice = ReminderVoice
        appendLine("when=" + SimpleDateFormat("yyyy-MM-dd HH:mm:ss", Locale.US).format(Date()))
        appendLine("app=" + context.packageName)
        appendLine("sdk=" + AndroidCompat.sdkInt + " device=" + android.os.Build.MANUFACTURER + " " + android.os.Build.MODEL)
        appendLine("reminder.enabled=" + voice.enabled(context))
        appendLine("reminder.chimeSeconds=" + voice.chimeSeconds(context))
        appendLine("reminder.gapSeconds=" + voice.gapSeconds(context))
        appendLine("reminder.rounds=" + voice.rounds(context))
        appendLine("reminder.ackOnUnlock=" + voice.ackOnUnlock(context))
        appendLine("reminder.followUpMinutes=" + voice.followUpMinutes(context))
        appendLine("reminder.ringtone=" + (voice.ringtoneUri(context) ?: "follow-alarm"))
        val a11y = com.wangzan101.mika.cap.phone.a11y.ScreenAccessibility.instance.value != null
        appendLine("accessibility.live=" + a11y)
        appendLine("wifi.available=" + WifiProbe.available(context))
        val last = ReminderRun.last(context)
        appendLine("reminder.last=" + (last?.let { "${it.at}/${it.rounds}轮/acked=${it.acked}/${it.text}" } ?: "none"))
        appendLine("wechat.answerVideo=" + com.wangzan101.mika.wechat.WeChatCallPrefs.forContext(context).answerVideo)
        appendLine("wechat.autoAnswer=" + com.wangzan101.mika.wechat.WeChatCallPrefs.forContext(context).autoAnswer)
    }
}
