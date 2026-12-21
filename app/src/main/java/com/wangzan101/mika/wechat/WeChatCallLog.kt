package com.wangzan101.mika.wechat

import android.content.Context
import java.io.File

/**
 * 代接链路的落盘日志。
 *
 * 3.25 里通知层每来一条微信事件就 append 一次、无障碍层还 dump 整棵 UI 树,
 * 而且没有任何修剪——用久了会一直长。这里统一走一个入口:超过上限就只留最后一半。
 */
object WeChatCallLog {
    private const val MAX_BYTES = 256 * 1024L

    fun append(context: Context, file: String, line: String) {
        runCatching {
            val dir = context.applicationContext.getExternalFilesDir(null) ?: context.applicationContext.filesDir
            val f = File(dir, file)
            if (f.length() > MAX_BYTES) trim(f)
            f.appendText(System.currentTimeMillis().toString() + " " + line + "\n")
        }
    }

    /** 整棵树落盘会很大,单独给大文件一个更宽的上限。 */
    fun appendDump(context: Context, file: String, text: String) {
        runCatching {
            val dir = context.applicationContext.getExternalFilesDir(null) ?: context.applicationContext.filesDir
            val f = File(dir, file)
            if (f.length() > MAX_BYTES * 4) trim(f)
            f.appendText(text)
        }
    }

    private fun trim(f: File) {
        val keep = (MAX_BYTES / 2).toInt()
        val all = f.readBytes()
        if (all.size <= keep) return
        runCatching { f.writeBytes(all.copyOfRange(all.size - keep, all.size)) }
    }
}
