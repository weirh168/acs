package com.wangzan101.mika.core.agent

import org.junit.Assert.assertEquals
import org.junit.Test

/** 1.74:从原话里挑出图片附件路径。 */
class AttachmentImagesTest {
    @Test fun picksImageAttachmentsOnly() {
        val task = """
            描述这张图
            附件:/workspace/inbox/photo.jpg (2.1 MB)
            附件:/workspace/inbox/report.pdf (120 KB)
        """.trimIndent()
        assertEquals(listOf("/workspace/inbox/photo.jpg"), AttachmentImages.paths(task))
    }

    @Test fun dedupesAndCaps() {
        val task = (1..4).joinToString("\n") { "附件:/workspace/inbox/p$it.png" } + "\n附件:/workspace/inbox/p1.png"
        assertEquals(2, AttachmentImages.paths(task).size)
        assertEquals(listOf("/workspace/inbox/p1.png", "/workspace/inbox/p2.png"), AttachmentImages.paths(task))
    }

    /** 界面的写法:括号前没有空格。 */
    @Test fun stripsSizeSuffixWithoutSpace() {
        assertEquals(
            listOf("/workspace/inbox/draw_1.png"),
            AttachmentImages.paths("看看这张\n附件:/workspace/inbox/draw_1.png(1.6 MB)"),
        )
    }


    /** 新附件进来时,更早的图要换成占位,模型才不会拿旧图回答(1.76/1.78)。 */
    @Test fun oldImagesBecomePlaceholders() {
        val old = com.wangzan101.mika.core.model.Message(
            com.wangzan101.mika.core.model.Role.User,
            listOf(com.wangzan101.mika.core.model.Part.Text("看这个"), com.wangzan101.mika.core.model.Part.Image("AAA")),
            com.wangzan101.mika.core.model.Author.User,
        )
        val pruned = AttachmentImages.withoutImages(listOf(old)).single()
        assertEquals(2, pruned.parts.size)
        assertEquals("（更早的图片已省略）", (pruned.parts[1] as com.wangzan101.mika.core.model.Part.Text).text)
        assertEquals("看这个", (pruned.parts[0] as com.wangzan101.mika.core.model.Part.Text).text)
    }

    @Test fun noAttachmentsMeansEmpty() {
        assertEquals(emptyList<String>(), AttachmentImages.paths("open calculator"))
    }
}
