package com.wangzan101.mika.wechat

/** 一条预设播报内容:标题给列表看,正文就是接起后念给对方的话。 */
data class GreetingPreset(val id: String, val title: String, val text: String)

/**
 * 微信来电播报内容的预设。
 *
 * 说明:正文保持中文——ACS 落地场景是微信来电、对方通常说中文,而且现有
 * [WeChatCallPrefs.DEFAULT_GREETING] 也是中文;这里不随界面语言翻译,避免出现
 * 「界面英文、电话里念中文/英文」的混搭。用户可以在「自定义」里改成任何语言。
 */
object WeChatGreetingPresets {
    val ALL: List<GreetingPreset> = listOf(
        GreetingPreset(
            id = "default",
            title = "默认",
            text = WeChatCallPrefs.DEFAULT_GREETING,
        ),
        GreetingPreset(
            id = "brief",
            title = "简短",
            text = "您好，我是机主的 AI 助手，他现在不方便接听，请简述您要办的事，我会转达。",
        ),
        GreetingPreset(
            id = "minimal",
            title = "极简",
            text = "您好，机主暂时不方便接听，我是他的 AI 助手，请说一句您要办的事。",
        ),
        GreetingPreset(
            id = "business",
            title = "商务",
            text = "您好，我是机主委托的 AI 助理，这通电话会被记录，请说明来意，我会完整转达。",
        ),
        GreetingPreset(
            id = "family",
            title = "家人朋友",
            text = "您好，我是机主的 AI 助手，他现在不方便接听，您有什么事我可以先帮他记下来。",
        ),
        GreetingPreset(
            id = "meeting",
            title = "开会中",
            text = "您好，机主正在开会，不方便接听。我是他的 AI 助手，您可以说一下要办的事，我会转达。",
        ),
    )

    /** 当前文本正好是某条预设时返回它,否则视为自定义。 */
    fun match(text: String): GreetingPreset? {
        val t = text.trim()
        return ALL.firstOrNull { it.text.trim() == t }
    }
}
