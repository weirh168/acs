package com.wangzan101.mika.core.trigger

/**
 * 提醒要念出来时,先去掉「元描述」:用户常写「用语音朗读通知主人吃药了」,
 * 直念会把「用语音朗读通知主人」也念出来。这里剥掉这类前缀,只留真正要说的话。
 *
 * 只处理开头,且剥完不能为空;剥不动就原样念,绝不吞掉内容。
 */
object ReminderSpeech {
    private val META_PREFIXES = listOf(
        "用语音朗读", "用语音播报", "用语音念", "语音朗读", "语音播报", "朗读一下", "朗读", "念一下", "请念",
        "通知主人", "通知用户", "告诉主人", "提醒主人", "提醒我", "提醒用户",
    )

    fun normalize(text: String): String {
        var body = text.trim()
        var changed = true
        while (changed) {
            changed = false
            for (prefix in META_PREFIXES) {
                if (body.startsWith(prefix)) {
                    body = body.removePrefix(prefix).trimStart('，', ',', '、', '：', ':', ' ', '，')
                    changed = true
                }
            }
        }
        val trimmed = body.trim().trim('，', ',', '。', '.', '！', '!', '；', ';', ' ')
        return if (trimmed.isEmpty()) text.trim() else trimmed
    }
}
