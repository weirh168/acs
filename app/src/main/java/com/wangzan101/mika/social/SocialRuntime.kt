package com.wangzan101.mika.social

import android.content.Context
import com.wangzan101.mika.core.social.SocialPort
import com.wangzan101.mika.core.social.SocialPublishRequest

/** 把 App 侧的社媒发布实现接到 core 的能力接口上。 */
object SocialRuntime {
    fun port(context: Context): SocialPort {
        val app = context.applicationContext
        return object : SocialPort {
            override suspend fun publish(request: SocialPublishRequest): String =
                SocialPublisher.publish(app, request)
            override suspend fun verify(platform: String, title: String): String =
                SocialPublisher.verify(app, platform, title)
            override fun recent(platform: String): String = SocialPublishLog.recent(app, platform)
            override suspend fun phoneMedia(): String = SocialPublisher.phoneMedia(app)
        }
    }
}
