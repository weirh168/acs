package com.wangzan101.mika.wechat

import android.content.Context
import com.wangzan101.mika.R

/**
 * 把「代接结果」翻译成人话。
 *
 * 以前失败就弹「原因：WX_ANSWER_UNCONFIRMED」——用户看不懂，等于「没反应」。
 * 这里每个码对应一句能照着做的解释:说清发生了什么、下一步点什么。
 */
object WeChatCallMessages {
    /** 失败/跳过时的标题。 */
    fun title(context: Context, code: String): String = when (code) {
        "WX_VIDEO_DECLINED" -> context.getString(R.string.wx_msg_video_declined_title)
        "WX_SKIPPED" -> context.getString(R.string.wx_msg_skipped_title)
        else -> context.getString(R.string.wx_msg_failed_title)
    }

    /** 失败/跳过时的解释,一定要能让用户知道下一步做什么。 */
    fun explain(context: Context, code: String, detail: String = ""): String = when (code) {
        "WX_A11Y_TREE_EMPTY" -> context.getString(R.string.wx_msg_no_a11y)
        "WX_ANSWER_UNCONFIRMED" -> context.getString(R.string.wx_msg_answer_unconfirmed)
        "WX_VIDEO_DECLINED" -> context.getString(R.string.wx_msg_video_declined)
        "WX_VIDEO_SKIPPED" -> context.getString(R.string.wx_msg_video_skipped)
        "WX_SESSION_ERROR" -> context.getString(R.string.wx_msg_session_error, detail)
        "WX_SKIPPED" -> context.getString(R.string.wx_msg_skipped)
        else -> context.getString(R.string.wx_msg_unknown, code)
    }

    /** 接起来之后,播报这一步的结果。 */
    fun spoken(context: Context, spoken: WeChatGreeting.Spoken): String = when (spoken) {
        WeChatGreeting.Spoken.DONE -> context.getString(R.string.wx_msg_spoken_done)
        WeChatGreeting.Spoken.SILENT -> context.getString(R.string.wx_msg_spoken_silent)
        WeChatGreeting.Spoken.FAILED -> context.getString(R.string.wx_msg_spoken_failed)
    }

    /** 本次记录档位(A/B/C)的说明。 */
    fun tier(context: Context, tier: String): String = when (tier) {
        "A" -> context.getString(R.string.wx_msg_tier_a)
        "B" -> context.getString(R.string.wx_msg_tier_b)
        else -> context.getString(R.string.wx_msg_tier_c)
    }
}
