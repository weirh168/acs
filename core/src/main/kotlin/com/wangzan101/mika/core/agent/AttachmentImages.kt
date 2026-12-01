package com.wangzan101.mika.core.agent

import com.wangzan101.mika.core.model.Message
import com.wangzan101.mika.core.model.Part

/**
 * 1.74:从原话里认出「附件:…jpg」这类图片附件。
 *
 * 用户的图以前只靠一句系统提示让模型自己去 read_file,弱模型常常不看图就凭上下文编;
 * 现在开局由 [AgentLoop] 直接把这些路径读成图片 part 塞进对话,这里只管把路径挑出来。
 */
internal object AttachmentImages {
    private val EXTS = setOf("jpg", "jpeg", "png", "webp", "gif", "bmp", "heic")

    /** 原话里带的图片附件路径(去重,最多 [max] 张)。 */
    fun paths(task: String, max: Int = 2): List<String> = task.lineSequence()
        .filter { it.startsWith("附件:") }
        // 界面上附件行写成「附件:/workspace/inbox/a.png(1.6 MB)」,括号前没有空格,两种括号都要切
        .map { it.removePrefix("附件:").trim().substringBefore('(').substringBefore('（').trim() }
        .filter { it.isNotEmpty() && it.substringAfterLast('.', "").lowercase() in EXTS }
        .distinct()
        .take(max)
        .toList()

    /** 把一条消息里的图片换成占位文本（新附件来了，更早的图不该再被模型看到）。 */
    fun withoutImages(m: Message, placeholder: String = "（更早的图片已省略）"): Message =
        if (m.parts.none { it is Part.Image }) m
        else m.copy(parts = m.parts.map { p -> if (p is Part.Image) Part.Text(placeholder) else p })

    /** 整段历史逐条换掉图片。 */
    fun withoutImages(messages: List<Message>, placeholder: String = "（更早的图片已省略）"): List<Message> =
        messages.map { withoutImages(it, placeholder) }
}
