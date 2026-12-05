package com.wangzan101.mika.douyin

import android.content.Context

/**
 * 兼容壳:小红书这里转调通用的 [CommentWriter]。
 * (原来是小红书专用,抖音也要按内容生成后抽成通用的了)
 */
object XhsCommentWriter {

    suspend fun write(
        context: Context,
        title: String,
        body: String,
        sampleComments: List<String> = emptyList(),
        author: String = "",
    ): String? = CommentWriter.write(
        context = context,
        platform = "xhs",
        title = title,
        body = body,
        sampleComments = sampleComments,
        author = author,
    )
}