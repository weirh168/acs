package com.wangzan101.mika.wechat

/**
 * 微信私聊自动回复的判据。
 *
 * 代本人发消息风险高，所以只放行「白名单好友 + 普通消息」：
 * 来电/通话页、视频、[N条] 消息汇总、群聊、图片/语音等媒体提醒一律不回复。
 */
object WeChatReplyRules {
  private val AGGREGATE = Regex("""^\[\d+条]""")
  private val MEDIA_ONLY = Regex("""^\[[^\]]{1,16}]$""")

  fun isAggregate(text: String): Boolean = AGGREGATE.containsMatchIn(text.trim())

  fun isMediaOnly(text: String): Boolean = MEDIA_ONLY.matches(text.trim())

  fun shouldReply(
    title: String,
    text: String,
    categoryIsCall: Boolean,
    hasFullScreenIntent: Boolean,
    whitelist: Set<String>,
  ): Boolean {
    val contact = title.trim()
    val body = text.trim()
    if (contact.isEmpty() || body.isEmpty()) return false
    if (contact !in whitelist) return false
    if (isAggregate(contact) || isAggregate(body)) return false
    if (isMediaOnly(body)) return false
    val signal = WeChatCallRules.classify(
      WeChatNotificationFacts(
        title = contact,
        text = body,
        categoryIsCall = categoryIsCall,
        hasFullScreenIntent = hasFullScreenIntent,
      ),
    )
    // 普通聊天在 WeChatCallRules 里是 IGNORE，不能只允许 MESSAGE。
    // CALL 才排除；IGNORE/MESSAGE 都是可回复的私聊消息。
    return signal != WeChatCallSignal.CALL
  }
}
