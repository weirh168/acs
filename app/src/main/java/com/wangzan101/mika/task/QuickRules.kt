package com.wangzan101.mika.task

/**
 * 快路径的**纯规则**:输入一句话,输出要做的事(不碰 Android API),便于单测覆盖。
 * 只认明确的单步指令;句子里还有别的活要干(看看/发送/比较…)就返回 null,交回主循环。
 */
object QuickRules {
    /** kind 之一:link / open / settings / alarm / timer / dial / contact / nav / media / torch / volume / camera。 */
    data class Match(val kind: String, val arg: String = "")

    private val COMPLEX = Regex(
        "看看|看下|看一下|查看|检查|搜索|搜一下|搜搜|发|告诉|比较|对比|整理|总结|读一读|读一下|找一下|找找|" +
            "翻译|计算|写|然后|并且|顺便|之后|再|谁|什么|为什么|怎么|哪些|多少",
    )
    private val POLITE = Regex("""^(?:帮我|帮忙|请|麻烦|给我|你能不能|能帮我|可以帮我|我要你|我想让你)\s*""")
    private val TAIL = Regex("""(?:一下|吧|呗|谢谢|了)\s*$""")

    private val OPEN = Regex("""^(?:打开|启动|open)\s*(.+)$""", RegexOption.IGNORE_CASE)
    private val SETTINGS = Regex(
        """^(?:把|打开|进入|去|open)?\s*(wlan|无线网络|无线|wifi|蓝牙|显示|亮度|声音|音量|电池|存储|位置|定位|应用管理|通知|勿扰|免打扰|日期|时间|语言|输入法|辅助功能|开发者选项|飞行模式)\s*(?:设置|设置页|页面|打开|关掉|关闭|开关|吧)?$""",
        RegexOption.IGNORE_CASE,
    )
    private val NAV = Regex("""^(?:导航(?:去|到)|我要去|去)\s*(.+?)(?:怎么走|的路线|导航)?$""")
    // 不要收单字「继续」「播放」「暂停」：失败后用户说「继续」是让任务接着做，
    // 曾被快路径当成「继续播放」发给系统，导致华为音乐自动响起来。
    private val MEDIA = Regex("""^(播放音乐|暂停音乐|继续播放|下一首|上一首)$""")
    private val TORCH = Regex("""^(打开手电筒|开手电筒|关闭手电筒|关手电筒|手电筒)$""")
    private val VOLUME = Regex("""^(?:把)?(?:媒体)?音量\s*(?:调到|设为|设置为)?\s*(\d{1,3})\s*%?$""")
    private val VOLUME_ADJ = Regex("""^(?:把)?(?:媒体)?音量\s*(调大|调小|最大|最小|静音|恢复)$""")
    private val CALL_NAME = Regex("""^(?:打电话给|给|打给|拨打给|call)\s*([\u4e00-\u9fa5A-Za-z.]{1,20})(?:打电话|拨号|电话)?$""")
    private val CAMERA = Regex("""^(?:打开相机|拍照|拍张照|拍张照片|拍个照|照相)$""")
    private val LINK = Regex("""^(?:打开|open)\s*(https?://\S+)$""", RegexOption.IGNORE_CASE)
    private val TIME = Regex("""(\d{1,2})\s*[:：点时]\s*(\d{0,2})""")
    private val TIMER = Regex("""(\d{1,3})\s*(分钟|分|秒|小时)""")
    private val ALARM_WORDS = Regex("""闹钟|叫醒|叫我起床|叫我|提醒我起床""")
    private val PHONE = Regex("""[\d+\- ]{5,20}""")

    fun clean(raw: String): String {
        var t = raw.trim().replace(" ", "")
        t = POLITE.replace(t, "")
        t = TAIL.replace(t, "")
        return t
    }

    fun match(goal: String): Match? {
        val raw = goal.trim()
        if (raw.isEmpty() || raw.length > 48) return null
        val text = clean(raw)
        if (text.isEmpty()) return null

        // 设置子页先认:它比导航更具体(「去显示设置」不该被当成导航)
        SETTINGS.matchEntire(text)?.let { return Match("settings", it.groupValues[1].lowercase()) }
        // 导航允许带「怎么走」
        NAV.matchEntire(text)?.let { m ->
            val dest = m.groupValues[1].trim()
            if (dest.isNotEmpty() && dest.length <= 30) return Match("nav", dest)
        }
        if (COMPLEX.containsMatchIn(text)) return null

        LINK.matchEntire(text)?.let { return Match("link", it.groupValues[1]) }
        MEDIA.matchEntire(text)?.let { m ->
            val key = when (m.groupValues[1]) {
                "播放音乐", "继续播放" -> "play"
                "暂停音乐" -> "pause"
                "下一首" -> "next"
                else -> "prev"
            }
            return Match("media", key)
        }
        TORCH.matchEntire(text)?.let { m ->
            val on = m.groupValues[1].startsWith("打开") || m.groupValues[1].startsWith("开")
            return Match("torch", if (on) "on" else "off")
        }
        VOLUME.matchEntire(text)?.let { m ->
            val pct = m.groupValues[1].toIntOrNull() ?: return@let
            if (pct in 0..100) return Match("volume", pct.toString())
        }
        VOLUME_ADJ.matchEntire(text)?.let { return Match("volume", it.groupValues[1]) }
        if (CAMERA.matches(text)) return Match("camera")
        ALARM_WORDS.let {
            if (it.containsMatchIn(text)) {
                val m = TIME.find(text)
                if (m != null) {
                    val hour = m.groupValues[1].toIntOrNull()
                    val minute = m.groupValues[2].toIntOrNull() ?: 0
                    if (hour != null && hour in 0..23 && minute in 0..59) return Match("alarm", "$hour:$minute")
                }
            }
        }
        if ("计时" in text || "倒计时" in text) {
            val m = TIMER.find(text)
            if (m != null) {
                val n = m.groupValues[1].toIntOrNull()
                if (n != null) {
                    val seconds = when (m.groupValues[2]) {
                        "秒" -> n; "分", "分钟" -> n * 60; "小时" -> n * 3600; else -> -1
                    }
                    if (seconds in 1..24 * 3600) return Match("timer", seconds.toString())
                }
            }
        }
        CALL_NAME.matchEntire(text)?.let { m ->
            val name = m.groupValues[1]
            if (!PHONE.matches(name)) return Match("contact", name)
        }
        text.replace("打给", "").replace("拨打给", "").replace("拨打", "").replace("给", "").let { digits ->
            if (PHONE.matches(digits)) return Match("dial", digits.replace(" ", ""))
        }
        OPEN.matchEntire(text)?.let { return Match("open", it.groupValues[1].trim()) }
        return null
    }
}
