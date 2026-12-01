package com.wangzan101.mika.voice

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class SentenceSplitterTest {
    @Test fun splitsOnChinesePunctuation() {
        val (done, rest) = SentenceSplitter.split("好的。我这就去打开设置！")
        assertEquals(listOf("好的。", "我这就去打开设置！"), done)
        assertEquals("", rest)
    }

    @Test fun keepsIncompleteTail() {
        val (done, rest) = SentenceSplitter.split("第一条已经完成。第二条还")
        assertEquals(listOf("第一条已经完成。"), done)
        assertEquals("第二条还", rest)
    }

    @Test fun mergesBackTooShortTail() {
        val (done, rest) = SentenceSplitter.split("好的。嗯。")
        assertEquals(listOf("好的。"), done)
        assertEquals("嗯。", rest)
    }

    @Test fun splitsLongRunWithoutSentenceEnd() {
        val text = "这是一个没有任何句号的超长句子它必须被切开否则一直不出声"
        val (done, rest) = SentenceSplitter.split(text + text + text)
        assertTrue(done.isNotEmpty())
        assertTrue(rest.length < text.length * 3)
    }

    @Test fun emptyInput() {
        val (done, rest) = SentenceSplitter.split("")
        assertTrue(done.isEmpty())
        assertEquals("", rest)
    }
}
