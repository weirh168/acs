package com.wangzan101.mika.wechat

import android.app.PendingIntent

/** 记住微信来电通知里的 contentIntent:点「让 AI 接」时用它打开通话页,再点接听。 */
object WeChatLaunch {
    @Volatile
    private var pending: PendingIntent? = null

    fun remember(intent: PendingIntent?) {
        if (intent != null) pending = intent
    }

    fun send(): Boolean {
        val pi = pending ?: return false
        return runCatching { pi.send(); true }.getOrDefault(false)
    }

    fun clear() {
        pending = null
    }
}
