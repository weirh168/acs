package com.wangzan101.mika.wechat

import android.content.Context
import com.wangzan101.mika.BuildConfig

/** 自动代接入口:直接在无障碍进程里跑(不起后台 Service,绕开 Android 14 的后台启动限制)。 */
object WeChatAutoRunner {
    fun start(ctx: Context, title: String, text: String) {
        if (!BuildConfig.WECHAT_CALL) return
        Thread {
            WeChatCallSession.start(ctx, title, text)
        }.start()
    }
}
