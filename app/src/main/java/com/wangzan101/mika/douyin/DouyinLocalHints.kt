package com.wangzan101.mika.douyin

import android.content.Context

/**
 * 手机端的发布文案素材:不依赖电脑桥。
 * 账号资料/作品列表在电脑桥上才有；推荐话题可以直接从抖音发布页读到。
 */
object DouyinLocalHints {
    suspend fun hints(context: Context, videoPath: String?): String {
        if (videoPath.isNullOrBlank()) {
            return "手机端要读抖音推荐话题，请先用 douyin_phone_videos 选好视频，再把路径传给 douyin_copy_hints(path)。" +
                "账号资料和作品列表需要连接电脑桥；没有桥就直接看抖音「我」页。"
        }
        val topics = runCatching { DouyinCopyHints.topicsFor(context.applicationContext, videoPath) }
            .getOrDefault(emptyList())
        return if (topics.isNotEmpty()) {
            "【抖音给这条视频推荐的话题】\n" + topics.joinToString(" ") +
                "\n按账号定位和用户要求，从这些真实话题里选 3-5 个垂直话题，不要编造平台不存在的话题。"
        } else {
            "【话题】抖音这次没给出推荐话题（可能视频还没处理完或有弹窗挡住）；" +
                "先看当前屏幕，按账号定位和用户要求拟 3-5 个垂直话题，不要编造平台不存在的话题。"
        }
    }
}
