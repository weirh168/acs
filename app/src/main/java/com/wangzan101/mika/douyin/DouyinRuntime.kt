package com.wangzan101.mika.douyin

import android.content.Context
import com.wangzan101.mika.core.douyin.DouyinPort
import java.io.File

/**
 * 抖音能力的接线处:配了桥令牌才算「可用」,否则这组工具不出现。
 *
 * 配置走外部目录,方便 adb 写入,也方便以后搬到设置页:
 *   files/douyin-token.txt  必填
 *   files/douyin-url.txt    可选,缺省 http://192.168.1.6:8788
 */
object DouyinRuntime {

    fun port(context: Context): DouyinPort? {
        val dir = context.getExternalFilesDir(null) ?: context.filesDir
        val token = File(dir, "douyin-token.txt").takeIf { it.exists() }?.readText()?.trim().orEmpty()
        if (token.isEmpty()) return null
        return DouyinClient(context)
    }

    /** 给设置页/日志用:现在的配置长什么样(不回显令牌)。 */
    fun describe(context: Context): String {
        val dir = context.getExternalFilesDir(null) ?: context.filesDir
        val url = File(dir, "douyin-url.txt").takeIf { it.exists() }?.readText()?.trim()
            ?.takeIf { it.isNotEmpty() } ?: "http://192.168.1.6:8788"
        val hasToken = File(dir, "douyin-token.txt").takeIf { it.exists() }?.readText()?.isNotBlank() == true
        return "抖音桥 " + url + (if (hasToken) "(已配令牌)" else "(缺令牌)")
    }
}
