package com.wangzan101.mika.voice

/**
 * 实时同传真正支持的语言表。
 *
 * ## 数据来源：实测，不是抄文档
 *
 * `tools/probe_live_translate_langs.py` 对 105 个候选语言码逐个建连、发 `session.update`，
 * 按服务端自己的回答分类（判据见脚本注释）：
 * - 回 `session.updated` → 文本 + 译文语音；
 * - `error: Target language 'x' only supports text output` → 只有文本，**没有译文语音**；
 * - `error: Invalid translation target language parameter` → 不支持。
 *
 * 结果：**29 种可出声 + 31 种仅文本**（另有 47 个常见语言码被明确拒绝，
 * 例如 `zh-CN`/`zh-TW`/`pt-BR` 这种带地域的写法、以及 ta/te/ne/bo 等本模型未覆盖的语言）。
 *
 * ## 为什么要有 voiced 这个字段
 *
 * "仅文本"的语言开了「译音播报」也是静音——用户会以为功能坏了。
 * 所以选中这类语言时必须把播报关掉并说明原因（见设置页）。
 */
data class InterpretLang(
    val code: String,
    val english: String,
    val native: String,
    val zh: String,
    /** 能不能出译文语音。false = 只有文本。 */
    val voiced: Boolean,
)

object InterpretLangs {

    /** 常用置顶：真正会遇到的几种。 */
    val COMMON = listOf("en", "zh", "ja", "ko", "es", "fr", "de", "ru")

    val ALL: List<InterpretLang> = listOf(
        // ── 可出声（29） ─────────────────────────
        InterpretLang("ar", "Arabic", "العربية", "阿拉伯语", true),
        InterpretLang("cs", "Czech", "Čeština", "捷克语", true),
        InterpretLang("da", "Danish", "Dansk", "丹麦语", true),
        InterpretLang("de", "German", "Deutsch", "德语", true),
        InterpretLang("en", "English", "English", "英语", true),
        InterpretLang("es", "Spanish", "Español", "西班牙语", true),
        InterpretLang("fa", "Persian", "فارسی", "波斯语", true),
        InterpretLang("fi", "Finnish", "Suomi", "芬兰语", true),
        InterpretLang("fil", "Filipino", "Filipino", "菲律宾语", true),
        InterpretLang("fr", "French", "Français", "法语", true),
        InterpretLang("he", "Hebrew", "עברית", "希伯来语", true),
        InterpretLang("hi", "Hindi", "हिन्दी", "印地语", true),
        InterpretLang("id", "Indonesian", "Bahasa Indonesia", "印尼语", true),
        InterpretLang("is", "Icelandic", "Íslenska", "冰岛语", true),
        InterpretLang("it", "Italian", "Italiano", "意大利语", true),
        InterpretLang("ja", "Japanese", "日本語", "日语", true),
        InterpretLang("ko", "Korean", "한국어", "韩语", true),
        InterpretLang("ms", "Malay", "Bahasa Melayu", "马来语", true),
        InterpretLang("nb", "Norwegian", "Norsk Bokmål", "挪威语", true),
        InterpretLang("nl", "Dutch", "Nederlands", "荷兰语", true),
        InterpretLang("pl", "Polish", "Polski", "波兰语", true),
        InterpretLang("pt", "Portuguese", "Português", "葡萄牙语", true),
        InterpretLang("ru", "Russian", "Русский", "俄语", true),
        InterpretLang("sv", "Swedish", "Svenska", "瑞典语", true),
        InterpretLang("th", "Thai", "ไทย", "泰语", true),
        InterpretLang("tr", "Turkish", "Türkçe", "土耳其语", true),
        InterpretLang("ur", "Urdu", "اردو", "乌尔都语", true),
        InterpretLang("vi", "Vietnamese", "Tiếng Việt", "越南语", true),
        InterpretLang("zh", "Chinese", "中文", "中文", true),

        // ── 仅文本（31）：开了播报也是静音 ─────────
        InterpretLang("af", "Afrikaans", "Afrikaans", "南非荷兰语", false),
        InterpretLang("ast", "Asturian", "Asturianu", "阿斯图里亚斯语", false),
        InterpretLang("az", "Azerbaijani", "Azərbaycan", "阿塞拜疆语", false),
        InterpretLang("be", "Belarusian", "Беларуская", "白俄罗斯语", false),
        InterpretLang("bg", "Bulgarian", "Български", "保加利亚语", false),
        InterpretLang("bn", "Bengali", "বাংলা", "孟加拉语", false),
        InterpretLang("bs", "Bosnian", "Bosanski", "波斯尼亚语", false),
        InterpretLang("ca", "Catalan", "Català", "加泰罗尼亚语", false),
        InterpretLang("ceb", "Cebuano", "Cebuano", "宿务语", false),
        InterpretLang("el", "Greek", "Ελληνικά", "希腊语", false),
        InterpretLang("et", "Estonian", "Eesti", "爱沙尼亚语", false),
        InterpretLang("gl", "Galician", "Galego", "加利西亚语", false),
        InterpretLang("gu", "Gujarati", "ગુજરાતી", "古吉拉特语", false),
        InterpretLang("hr", "Croatian", "Hrvatski", "克罗地亚语", false),
        InterpretLang("hu", "Hungarian", "Magyar", "匈牙利语", false),
        InterpretLang("jv", "Javanese", "Basa Jawa", "爪哇语", false),
        InterpretLang("kk", "Kazakh", "Қазақша", "哈萨克语", false),
        InterpretLang("kn", "Kannada", "ಕನ್ನಡ", "卡纳达语", false),
        InterpretLang("ky", "Kyrgyz", "Кыргызча", "吉尔吉斯语", false),
        InterpretLang("lv", "Latvian", "Latviešu", "拉脱维亚语", false),
        InterpretLang("mk", "Macedonian", "Македонски", "马其顿语", false),
        InterpretLang("ml", "Malayalam", "മലയാളം", "马拉雅拉姆语", false),
        InterpretLang("mr", "Marathi", "मराठी", "马拉地语", false),
        InterpretLang("pa", "Punjabi", "ਪੰਜਾਬੀ", "旁遮普语", false),
        InterpretLang("ro", "Romanian", "Română", "罗马尼亚语", false),
        InterpretLang("sk", "Slovak", "Slovenčina", "斯洛伐克语", false),
        InterpretLang("sl", "Slovenian", "Slovenščina", "斯洛文尼亚语", false),
        InterpretLang("sw", "Swahili", "Kiswahili", "斯瓦希里语", false),
        InterpretLang("tg", "Tajik", "Тоҷикӣ", "塔吉克语", false),
        InterpretLang("uk", "Ukrainian", "Українська", "乌克兰语", false),
        InterpretLang("yue", "Cantonese", "粵語", "粤语", false),
    )

    private val byCode = ALL.associateBy { it.code }

    fun of(code: String): InterpretLang? = byCode[code.trim().lowercase()]

    fun voiced(code: String): Boolean = of(code)?.voiced ?: true

    /** 常用在前，其余按英文名排序。 */
    fun ordered(): List<InterpretLang> {
        val common = COMMON.mapNotNull { byCode[it] }
        val rest = ALL.filter { it.code !in COMMON }.sortedBy { it.english.lowercase() }
        return common + rest
    }

    /** 搜索：代码、英文名、本地名、中文名都认。 */
    fun search(query: String): List<InterpretLang> {
        val q = query.trim().lowercase()
        if (q.isEmpty()) return ordered()
        fun hit(l: InterpretLang) =
            l.code.contains(q) || l.english.lowercase().contains(q) ||
                l.zh.contains(q) || l.native.lowercase().contains(q)
        return ordered().filter(::hit)
    }

    /**
     * 显示名：本地写法 + 中文。
     *
     * 界面语言不是中文时不再拼中文名——英文界面里冒出「English · 英语」很怪，
     * 那种情况只给本地写法（英语用户看得懂 English）。
     */
    fun label(l: InterpretLang, withChinese: Boolean = true): String {
        if (!withChinese) return l.native
        return if (l.native.equals(l.zh, true)) l.native else "${l.native} · ${l.zh}"
    }
}
