package com.wangzan101.mika.core.macro

/**
 * 判据的**文本写法**：让定时任务/触发器在存下来的那一刻就能声明"做成什么样算成"。
 *
 * 之所以用文本而不是对象：`TriggerDefinition` 是要序列化进 json 的，
 * 加一个字符串字段对老数据零影响（null = 没声明判据，行为和以前一样）。
 *
 * 写法（都很短，用户手写也看得懂）：
 * ```
 * alarm:07:30                     系统里下一个闹钟是 7:30
 * file:/sdcard/Download/a.md      文件存在且非空
 * file:/sdcard/Download/a.md:100  文件至少 100 字节
 * screen:发布成功                  屏幕上出现这几个字
 * msg:文件传输助手:自检 1234        会话里出现这条内容
 * filehash:/sdcard/a.md:<16进制>    文件内容指纹以这个前缀开头（防"旧文件还在"）
 * ```
 *
 * 写错不抛异常，解析成 null——**判据写坏不能变成"任务永远失败"，也不能变成"永远成功"**，
 * 调用方拿到 null 就按"没声明判据"处理，并在日志里留痕。
 */
object CriteriaDsl {

    fun parse(raw: String?): Criteria? {
        val s = raw?.trim().orEmpty()
        if (s.isEmpty()) return null
        val head = s.substringBefore(':').lowercase()
        val rest = s.substringAfter(':', "")
        return when (head) {
            "alarm" -> {
                val (h, m) = parseClock(rest) ?: return null
                Criteria.Alarm(h, m)
            }
            "file" -> {
                val parts = rest.split(':')
                val path = parts.getOrNull(0)?.trim().orEmpty()
                if (path.isEmpty()) return null
                val min = parts.getOrNull(1)?.trim()?.toLongOrNull() ?: 1L
                Criteria.FileExists(path, min)
            }
            "filehash" -> {
                val idx = rest.lastIndexOf(':')
                if (idx <= 0) return null
                val path = rest.substring(0, idx).trim()
                val prefix = rest.substring(idx + 1).trim().lowercase()
                if (path.isEmpty() || prefix.length !in 8..64 || !prefix.all { it in "0123456789abcdef" }) null
                else Criteria.FileHash(path, prefix)
            }
            "screen" -> rest.trim().takeIf { it.isNotEmpty() }?.let { Criteria.ScreenNode(it) }
            "msg", "message" -> {
                val target = rest.substringBefore(':').trim()
                val text = rest.substringAfter(':', "").trim()
                if (target.isEmpty() || text.isEmpty()) null else Criteria.Message(target, text)
            }
            else -> null
        }
    }

    /** "7:30" / "07:30" → (7, 30)。 */
    private fun parseClock(s: String): Pair<Int, Int>? {
        val t = s.trim()
        if (t.isEmpty()) return null
        val parts = t.split(':')
        val h = parts.getOrNull(0)?.trim()?.toIntOrNull() ?: return null
        val m = parts.getOrNull(1)?.trim()?.toIntOrNull() ?: 0
        if (h !in 0..23 || m !in 0..59) return null
        return h to m
    }

    /**
     * 给界面按钮用：拿到"文件路径 + 它的 sha256"就生成一条文件指纹判据。
     *
     * 前缀默认取前 16 位：够区分（2^64），又短到能塞进表单。
     * 指纹不合法就返回 null，界面据此提示"算不出来"，不要生成一条坏判据。
     */
    fun fileHashFor(path: String, sha256Hex: String, prefixLen: Int = 16): String? {
        val p = path.trim()
        val h = sha256Hex.trim().lowercase()
        if (p.isEmpty() || h.length < prefixLen || prefixLen !in 8..64) return null
        if (!h.all { it in "0123456789abcdef" }) return null
        return "filehash:$p:${h.take(prefixLen)}"
    }

    /** 反向：把判据写回文本（给界面显示/编辑用）。 */
    fun format(c: Criteria?): String? = when (c) {
        null -> null
        is Criteria.Alarm -> "alarm:%02d:%02d".format(c.hour, c.minute)
        is Criteria.FileExists -> if (c.minBytes > 1) "file:${c.path}:${c.minBytes}" else "file:${c.path}"
        is Criteria.ScreenNode -> "screen:${c.label}"
        is Criteria.Message -> "msg:${c.target}:${c.text}"
        is Criteria.FileHash -> "filehash:${c.path}:${c.sha256Prefix}"
    }
}
