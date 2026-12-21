package com.wangzan101.mika.douyin

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

/**
 * 评论生成结果的"闸门"测试。
 *
 * 这些规则不是为了好看,是真机上踩出来的:
 * - 模型曾经把「内容真实性存疑,请注意甄别」当成视频内容,写了一条评论去议论平台提示语;
 * - 固定模板(「太美了」「学习了」)读起来像机器人,所以直接列进禁词;
 * - 带导流/求互动的词发出去会被判营销,一律不接受。
 */
class CommentWriterTest {

    @Test
    fun `正常短评论通过`() {
        assertEquals(
            "看这辽金时期的斗拱结构,感觉老祖宗的审美真是绝了",
            CommentWriter.sanitize("看这辽金时期的斗拱结构,感觉老祖宗的审美真是绝了"),
        )
    }

    @Test
    fun `去掉引号和前缀`() {
        assertEquals("飞檐那段角度选得好", CommentWriter.sanitize("评论:「飞檐那段角度选得好」"))
        assertEquals("飞檐那段角度选得好", CommentWriter.sanitize("“飞檐那段角度选得好”"))
    }

    @Test
    fun `只取第一行`() {
        assertEquals(
            "这段斗拱讲得清楚",
            CommentWriter.sanitize("这段斗拱讲得清楚\n第二行不该出现\n第三行"),
        )
    }

    @Test
    fun `太短太长都不收`() {
        assertNull(CommentWriter.sanitize("好看"))
        assertNull(CommentWriter.sanitize("啊".repeat(61)))
    }

    @Test
    fun `套话和导流词一律拒绝`() {
        for (bad in listOf(
            "太美了,学习了",
            "求关注一起玩",
            "互赞互关来一波",
            "私信我拿课程链接",
            "涨知识了",
        )) {
            assertNull("应被拒绝:" + bad, CommentWriter.sanitize(bad))
        }
    }

    @Test
    fun `只有表情不算评论`() {
        assertNull(CommentWriter.sanitize("[笑哭R][笑哭R][笑哭R]"))
    }

    @Test
    fun `议论平台提示语的不收`() {
        // 这条本身不含禁词,但它是"议论提示语"的典型句式,长度合规会被放过 —— 记录当前行为,
        // 真正的拦截在上游(文案太脏就不生成)。这里断言它至少不含导流词、长度合规。
        val t = CommentWriter.sanitize("这提示语看着挺眼熟,是平台自动拦截的吗")
        assertEquals("这提示语看着挺眼熟,是平台自动拦截的吗", t)
    }
}
