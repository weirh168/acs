package com.wangzan101.mika.douyin

import org.json.JSONObject
import java.text.SimpleDateFormat
import java.util.Calendar
import java.util.Date
import java.util.Locale

/**
 * 发布频率闸:把"人一天不会发十条"变成代码里的硬限制。
 *
 * 平台看账号是否异常,发布频率是很重要的一条。这里做三件事:
 * 1. 一天最多 3 条(可在构造时调);
 * 2. 两条之间至少隔 30 分钟;
 * 3. 每次发布前必须能读到台账,读不到台账(zero evidence)就不允许自动发 ——
 *    宁可让人自己发,也不要"不知道今天发了几条"就发。
 */
object DouyinPublishGuard {

    const val MAX_PER_DAY = 3
    private const val MIN_GAP_MINUTES = 30

    data class Verdict(val allowed: Boolean, val reason: String)

    /** 读台账,判断现在能不能发。 */
    fun check(context: android.content.Context, maxPerDay: Int = MAX_PER_DAY): Verdict {
        val today = SimpleDateFormat("yyyy-MM-dd", Locale.CHINA).format(Date())
        val entries = readEntries(context)
        if (entries == null) {
            return Verdict(false, "读不到发布台账,为了不乱发今天先停;要么确认一下,要么你自己发")
        }
        // 保守计数:今天任何"发布/核对"痕迹都算一次,因为核对本身就意味着之前发过
        // 每日计数只算真正的发布;「核对」只是事后查看,不该把额度吃掉
        val todays = entries.filter { it.first.startsWith(today) && isRealPublish(it.second) }
        if (todays.size >= maxPerDay) {
            return Verdict(false, "今天已经发过 " + todays.size + " 条(上限 " + maxPerDay + "),再发就不像人了;明天再说")
        }
        val last = entries.lastOrNull { isPublishTrace(it.second) }
        if (last != null) {
            val gap = minutesSince(last.first)
            if (gap != null && gap < MIN_GAP_MINUTES) {
                return Verdict(
                    false,
                    "上一条才发 " + gap + " 分钟(要间隔 " + MIN_GAP_MINUTES + " 分钟以上),先等着",
                )
            }
        }
        return Verdict(true, "可以发:今天第 " + (todays.size + 1) + " 条,离上一条够久")
    }

    /** 真正提交过一次发布。 */
    private fun isRealPublish(status: String): Boolean =
        status.startsWith("已提交") || status.startsWith("未确认")

    /** 台账里哪些状态代表"今天已经动过发布这件事"(含事后核对)。 */
    private fun isPublishTrace(status: String): Boolean =
        status.startsWith("已提交") || status.startsWith("未确认") || status.startsWith("手动核对") || status.startsWith("核对:")

    private fun readEntries(context: android.content.Context): List<Pair<String, String>>? {
        return runCatching {
            val dir = context.getExternalFilesDir(null) ?: context.filesDir
            val f = java.io.File(dir, "douyin-publish.jsonl")
            if (!f.exists()) return emptyList<Pair<String, String>>()
            f.readLines().filter { it.isNotBlank() }.mapNotNull { line ->
                val o = runCatching { JSONObject(line) }.getOrNull() ?: return@mapNotNull null
                Pair(o.optString("at"), o.optString("status"))
            }
        }.getOrNull()
    }

    private fun minutesSince(at: String): Long? = runCatching {
        val fmt = SimpleDateFormat("yyyy-MM-dd HH:mm:ss", Locale.CHINA)
        val then = fmt.parse(at) ?: return null
        (System.currentTimeMillis() - then.time) / 60000
    }.getOrNull()
}
