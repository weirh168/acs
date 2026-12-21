package com.wangzan101.mika.wechat

import android.content.Context

/** 微信私聊自动回复的本地开关和白名单。默认关闭、白名单为空。 */
object WeChatReplyPrefs {
  private const val PREFS = "wechat_reply"
  private const val KEY_ENABLED = "enabled"
  private const val KEY_WHITELIST = "whitelist"
  private const val MAX_WHITELIST = 100

  fun enabled(context: Context): Boolean =
    prefs(context).getBoolean(KEY_ENABLED, false)

  fun setEnabled(context: Context, on: Boolean) {
    prefs(context).edit().putBoolean(KEY_ENABLED, on).apply()
  }

  fun whitelist(context: Context): Set<String> =
    prefs(context).getStringSet(KEY_WHITELIST, emptySet()).orEmpty()
      .mapNotNull { normalize(it) }
      .toSet()

  fun setWhitelist(context: Context, names: Collection<String>) {
    val clean = names.mapNotNull { normalize(it) }.distinct().take(MAX_WHITELIST).toSet()
    prefs(context).edit().putStringSet(KEY_WHITELIST, clean).apply()
  }

  fun normalize(raw: String?): String? =
    raw?.trim()?.takeIf { it.isNotEmpty() }

  private fun prefs(context: Context) =
    context.applicationContext.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
}
