package com.wangzan101.mika.macro

import android.app.AlarmManager
import android.content.Context
import com.wangzan101.mika.core.macro.Criteria
import com.wangzan101.mika.core.macro.CriteriaJudge
import com.wangzan101.mika.core.macro.Observed
import com.wangzan101.mika.task.ReminderLog
import java.io.File
import java.security.MessageDigest
import java.util.Calendar

/**
 * 判据探针：**去系统里读真实状态**，不接收任何"我觉得成功了"的说法。
 *
 * 读的东西都是系统自己的账本：
 * - 闹钟：`AlarmManager.getNextAlarmClock()` —— 谁设的都得进这里
 * - 文件：磁盘上的大小与 sha256 —— 写了就是写了，没写就是没有
 * - 屏文字：无障碍树
 *
 * 读不到就把 `readOk=false` 交回去，让 [CriteriaJudge] 判"无法判定"，
 * **绝不默认成功**。
 */
internal object CriteriaProbe {

    fun check(context: Context, criteria: Criteria): CriteriaJudge.Report {
        val observed = when (criteria) {
            is Criteria.Alarm -> readAlarm(context)
            is Criteria.FileExists -> readFile(criteria)
            is Criteria.FileHash -> readFileHash(criteria)
            is Criteria.ScreenNode, is Criteria.Message -> readScreen()
        }
        val report = CriteriaJudge.judge(criteria, observed)
        ReminderLog.append(
            context,
            "criteria: ${criteria.javaClass.simpleName} → ${report.verdict} ${report.detail}",
        )
        android.util.Log.i("MIKA-CRITERIA", "verdict=${report.verdict} ${report.detail}")
        return report
    }

    /** 系统的下一个闹钟。没有闹钟不算读失败，是"事实就是没有"。 */
    private fun readAlarm(context: Context): Observed {
        return runCatching {
            val am = context.getSystemService(Context.ALARM_SERVICE) as AlarmManager
            val next = am.nextAlarmClock
                ?: return@runCatching Observed(readOk = true) // 没有下一个闹钟
            val cal = Calendar.getInstance().apply { timeInMillis = next.triggerTime }
            Observed(
                alarmHour = cal.get(Calendar.HOUR_OF_DAY),
                alarmMinute = cal.get(Calendar.MINUTE),
                readOk = true,
            )
        }.getOrElse {
            Observed(readOk = false, readError = "读不到闹钟：${it.message}")
        }
    }

    private fun readFileHash(c: Criteria.FileHash): Observed = runCatching {
        val f = File(c.path)
        if (!f.exists()) return@runCatching Observed(fileExists = false, fileBytes = 0L, readOk = true)
        Observed(fileExists = true, fileBytes = f.length(), fileSha256 = sha256(f), readOk = true)
    }.getOrElse {
        Observed(readOk = false, readError = "读不到文件指纹：${it.message}")
    }

    private fun readFile(c: Criteria.FileExists): Observed = runCatching {
        val f = File(c.path)
        if (!f.exists()) return@runCatching Observed(fileExists = false, fileBytes = 0L, readOk = true)
        Observed(fileExists = true, fileBytes = f.length(), readOk = true)
    }.getOrElse {
        Observed(readOk = false, readError = "读不到文件：${it.message}")
    }

    /** 文件指纹，给"hash 变了"这种更强判据用（暂时只打日志，供以后比对）。 */
    fun sha256(file: File): String? = runCatching {
        val md = MessageDigest.getInstance("SHA-256")
        file.inputStream().use { input ->
            val buf = ByteArray(8192)
            while (true) {
                val n = input.read(buf)
                if (n <= 0) break
                md.update(buf, 0, n)
            }
        }
        md.digest().joinToString("") { "%02x".format(it) }
    }.getOrNull()

    private fun readScreen(): Observed {
        val svc = com.wangzan101.mika.cap.phone.a11y.ScreenAccessibility.instance.value
            ?: return Observed(readOk = false, readError = "无障碍没连上，读不到屏幕")
        val root = runCatching { svc.rootInActiveWindow }.getOrNull()
            ?: return Observed(readOk = false, readError = "读不到当前界面")
        val out = LinkedHashSet<String>()
        fun walk(n: android.view.accessibility.AccessibilityNodeInfo, depth: Int) {
            if (depth > 20 || out.size >= 40) return
            n.text?.toString()?.trim()?.takeIf { it.isNotEmpty() && it.length <= 24 }?.let { out += it }
            n.contentDescription?.toString()?.trim()?.takeIf { it.isNotEmpty() && it.length <= 24 }?.let { out += it }
            for (i in 0 until n.childCount) {
                runCatching { n.getChild(i) }.getOrNull()?.let { walk(it, depth + 1) }
            }
        }
        walk(root, 0)
        return Observed(screenTexts = out.toList(), readOk = true)
    }
}
